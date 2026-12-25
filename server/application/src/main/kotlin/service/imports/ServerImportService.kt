/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.service.imports

import anystream.db.ImportDao
import anystream.db.ImportedPosition
import anystream.db.UNKNOWN_IMPORT_TIME
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.COMPLETE_PERCENT
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.ImportCount
import anystream.models.api.ImportRequest
import anystream.models.api.ImportServer
import anystream.models.api.ImportServerType
import anystream.models.api.ImportSource
import anystream.models.api.ImportStatus
import anystream.models.api.ImportedUser
import anystream.models.api.PlaylistBody
import anystream.models.api.UnmatchedTitle
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Instant

/** How many titles are stored in one transaction. */
private const val CHUNK_SIZE = 200

private const val UNMATCHED_SHOWN = 1000

/** Takes over what users did on a Plex or Jellyfin server. The token is only in memory while that is needed. */
@SingleIn(ServerScope::class)
@Inject
class ServerImportService(
    http: HttpClient,
    private val scope: CoroutineScope,
    private val importDao: ImportDao,
    private val userDao: UserDao,
    private val ratingImporter: RatingImporter,
) {
    private class Run(
        isPreview: Boolean,
    ) {
        val status = MutableStateFlow(ImportStatus(isPreview, isRunning = true))
        var job: Job? = null
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val http = http.forImports()
    private val lock = Any()

    @Volatile
    private var run: Run? = null

    /** Of the last import or preview, null when there was none since the server started. */
    fun status(): ImportStatus? = run?.status?.value

    /** @throws ImportException */
    suspend fun connect(source: ImportSource): ImportServer = open(source).connect().view

    /**
     * Imports in the background.
     *
     * @return false while another import is running.
     * @throws ImportException
     */
    suspend fun start(request: ImportRequest): Boolean {
        val server = open(request.source)
        val userIds = request.users.values.distinct()
        if (userIds.isEmpty()) throw ImportException("Match at least one user.")
        if (userDao.fetchUsers(userIds).size != userIds.size) throw ImportException("One of the users was deleted. Match the users again.")
        return launch(server, request.users, request.isPreview)
    }

    /** What was imported already stays. */
    fun cancel() {
        run?.job?.cancel()
    }

    private fun open(source: ImportSource): MediaServer {
        val token = parseToken(source.token)
        return when (source.type) {
            ImportServerType.PLEX -> {
                val credentials = mapOf(
                    "X-Plex-Token" to token,
                    "X-Plex-Client-Identifier" to "anystream-import",
                    "X-Plex-Product" to "AnyStream",
                )
                PlexServer(MediaServerConnection(http, source.address, credentials))
            }

            ImportServerType.JELLYFIN -> {
                val credentials = mapOf(HttpHeaders.Authorization to "MediaBrowser Token=\"$token\"")
                JellyfinServer(MediaServerConnection(http, source.address, credentials))
            }
        }
    }

    private fun launch(
        server: MediaServer,
        users: Map<String, UserId>,
        isPreview: Boolean,
    ): Boolean {
        synchronized(lock) {
            if (run?.job?.isCompleted == false) return false
            val new = Run(isPreview)
            val job = scope.launch(Dispatchers.IO) { importAll(server, users, isPreview, new.status) }
            new.job = job
            run = new
            // Also when it is cancelled before it starts.
            job.invokeOnCompletion { cause ->
                new.status.update { it.copy(isRunning = false, isCancelled = cause is CancellationException, step = null) }
            }
        }
        return true
    }

    private suspend fun importAll(
        server: MediaServer,
        users: Map<String, UserId>,
        isPreview: Boolean,
        status: MutableStateFlow<ImportStatus>,
    ) {
        try {
            status.update { it.copy(step = "Connecting") }
            val connected = server.connect()
            val matcher = TitleMatcher(importDao.findTitles(), importDao)
            val unmatched = UnmatchedTitles()
            for ((remoteId, userId) in users) {
                val name = connected.view.users
                    .firstOrNull { it.id == remoteId }
                    ?.name
                    ?: throw ImportException("One of the users no longer exists on the other server. Connect again.")
                UserImport(server, connected.id, matcher, unmatched, remoteId, userId, name, isPreview, status).run()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ImportException) {
            logger.warn("The import ended early: {}", e.message)
            status.update { it.copy(problem = e.message) }
        } catch (e: Exception) {
            logger.error("The import failed", e)
            status.update { it.copy(problem = "Something went wrong. Check the server log for details.") }
        }
    }

    /** Takes over everything of one user. */
    private inner class UserImport(
        private val server: MediaServer,
        private val serverId: String,
        private val matcher: TitleMatcher,
        private val unmatched: UnmatchedTitles,
        private val remoteId: String,
        private val userId: UserId,
        private val name: String,
        private val isPreview: Boolean,
        private val status: MutableStateFlow<ImportStatus>,
    ) {
        private var result = ImportedUser(userId, name)
        private val now = Clock.System.now()

        suspend fun run() {
            status.update { it.copy(users = it.users + result) }
            show("Reading the watch history of $name")
            val states = server.findStates(remoteId) { done, total -> show("Reading the watch history of $name", done, total) }
            states.chunked(CHUNK_SIZE).forEachIndexed { index, chunk ->
                show("Importing the watch history of $name", index * CHUNK_SIZE, states.size)
                saveStates(chunk)
                publish()
            }
            show("Importing the watchlist and playlists of $name")
            val favorites = server.findFavorites(remoteId).flatMap { find(it) }.distinct()
            val newFavorites = importDao.saveWatchlist(userId, serverId, favorites, isPreview)
            result = result.copy(watchlist = count(newFavorites, favorites.size))
            publish()
            for (playlist in server.findPlaylists(remoteId)) {
                savePlaylist(playlist)
                publish()
            }
        }

        private suspend fun saveStates(states: List<RemoteState>) {
            val watched = mutableMapOf<MetadataId, Instant>()
            val positions = mutableMapOf<MetadataId, ImportedPosition>()
            val ratings = mutableMapOf<MetadataId, Double>()
            for (state in states) {
                val ids = find(state.title)
                if (ids.isEmpty()) continue
                // A wrong clock must not make it newer than everything to come.
                val changedAt = state.changedAt?.coerceAtMost(now) ?: UNKNOWN_IMPORT_TIME
                val position = state.toPosition(changedAt)
                if (state.isWatched || (position != null && position.isComplete())) {
                    ids.forEach { id -> watched[id] = maxOf(changedAt, watched[id] ?: changedAt) }
                }
                if (position != null && !position.isComplete()) {
                    val previous = positions[ids.first()]
                    if (previous == null || previous.updatedAt < changedAt) positions[ids.first()] = position
                }
                // Only movies and shows can be rated in AnyStream, and 0 is no rating.
                val rating = state.rating?.takeIf { it > 0 && state.title is RemoteMovie }
                if (rating != null) ids.forEach { id -> ratings[id] = rating }
            }
            val newWatched = importDao.saveWatched(userId, serverId, watched, isPreview)
            val newPositions = importDao.savePositions(userId, serverId, positions, isPreview)
            val newRatings = ratingImporter.save(userId, serverId, ratings, isPreview)
            result = result.copy(
                watched = result.watched + count(newWatched, watched.size),
                positions = result.positions + count(newPositions, positions.size),
                ratings = result.ratings + count(newRatings, ratings.size),
            )
        }

        private suspend fun savePlaylist(playlist: RemotePlaylist) {
            val titles = playlist.titles.flatMap { find(it) }.distinct()
            if (titles.isEmpty()) return
            val name = playlist.name
                .trim()
                .take(PlaylistBody.MAX_NAME_LENGTH)
                .ifBlank { "Playlist" }
            val new = importDao.savePlaylist(userId, serverId, playlist.id, name, titles, isPreview)
            result = result.copy(playlists = result.playlists + count(if (new > 0) 1 else 0, 1))
        }

        private suspend fun find(title: RemoteTitle): List<MetadataId> =
            matcher.find(title).also { if (it.isEmpty()) unmatched.add(title, matcher) }

        private fun publish() {
            status.update { status ->
                status.copy(
                    users = status.users.dropLast(1) + result,
                    unmatched = unmatched.view(),
                    unmatchedCount = unmatched.size,
                )
            }
        }

        private fun show(
            step: String,
            done: Int = 0,
            total: Int? = null,
        ) = status.update { it.copy(step = step, done = done, total = total) }
    }
}

private fun count(
    new: Int,
    all: Int,
) = ImportCount(new, all - new)

private operator fun ImportCount.plus(other: ImportCount) = ImportCount(new + other.new, unchanged + other.unchanged)

private fun ImportedPosition.isComplete(): Boolean = position / runtime >= COMPLETE_PERCENT

private fun RemoteState.toPosition(updatedAt: Instant): ImportedPosition? {
    if (position == null || runtime == null) return null
    val path = when (title) {
        is RemoteMovie -> title.path
        is RemoteEpisode -> title.path
        is RemoteShow -> null
    }
    return ImportedPosition(position, runtime, path?.fileName(), updatedAt)
}

/** Titles of the other server, an unknown show is only one of them. */
private class UnmatchedTitles {
    private class Entry(
        val title: String,
        val fileName: String?,
        val episodes: MutableSet<String> = mutableSetOf(),
    )

    private val entries = LinkedHashMap<String, Entry>()

    val size: Int get() = entries.size

    fun add(
        title: RemoteTitle,
        matcher: TitleMatcher,
    ) {
        when (title) {
            is RemoteMovie -> {
                entries.getOrPut(title.id) { Entry(title.name, title.path?.fileName()) }
            }

            is RemoteShow -> {
                entries.getOrPut(title.id) { Entry(title.name, fileName = null) }
            }

            is RemoteEpisode -> {
                if (matcher.isKnown(title.show)) {
                    entries.getOrPut(title.id) { Entry(title.describe(), title.path?.fileName()) }
                } else {
                    entries.getOrPut(title.show.id) { Entry(title.show.name, fileName = null) }.episodes += title.id
                }
            }
        }
    }

    fun view(): List<UnmatchedTitle> = entries.values.take(UNMATCHED_SHOWN).map { UnmatchedTitle(it.title, it.episodes.size, it.fileName) }

    private fun RemoteEpisode.describe(): String {
        val number = numbers?.first ?: return "${show.name} · $name"
        return "${show.name} S${season.pad()}E${number.pad()}"
    }

    private fun Int?.pad(): String = this?.toString()?.padStart(2, '0') ?: "?"
}

private fun String.fileName(): String = substringAfterLast('/').substringAfterLast('\\')
