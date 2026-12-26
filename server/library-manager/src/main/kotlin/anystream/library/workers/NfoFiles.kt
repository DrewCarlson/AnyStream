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
package anystream.library.workers

import anystream.commands.JobId
import anystream.commands.LibraryCommand
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.ShowOrderDao
import anystream.di.ServerScope
import anystream.library.CommandCoordinator
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.library.observability.NotificationBus
import anystream.media.file.foldersBelow
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.nfo.Nfo
import anystream.metadata.nfo.NfoChange
import anystream.metadata.nfo.NfoKind
import anystream.metadata.nfo.NfoMetadata
import anystream.metadata.nfo.NfoTitle
import anystream.metadata.nfo.StoredNfo
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.Stage
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.name
import kotlin.io.path.notExists

/** Gives titles what the NFO files next to their media say, and writes such files for the libraries that want them. */
@SingleIn(ServerScope::class)
@Inject
class NfoFiles(
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: MediaLinkDao,
    private val metadataDao: MetadataDao,
    private val showOrderDao: ShowOrderDao,
    private val nfoMetadata: NfoMetadata,
    private val exporter: NfoExporter,
    private val localArtwork: LocalArtwork,
    private val coordinator: CommandCoordinator,
    private val queue: JobQueue,
    private val notificationBus: NotificationBus,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Files are scanned and linked at the same time. */
    private val mutex = Mutex()

    /**
     * Reads the NFO files next to [links]. Files that have no title yet, or another one than their NFO file says, are looked
     * up. A failure only means that titles keep what they have.
     *
     * @param isLinked whether they just got their title, so that a file written for another one is replaced.
     */
    suspend fun update(
        links: Collection<MediaLink>,
        rootJobId: JobId,
        trigger: JobTrigger,
        isLinked: Boolean = false,
    ) {
        logFailure {
            val update = Update(rootJobId, trigger)
            mutex.withLock {
                update.read(links.filter { it.isTitleFile })
                update.finish()
            }
        }
        exporter.write(links, onlyMissing = !isLinked)
    }

    /** Forgets the NFO files that were in [folder] or below it and are gone. */
    suspend fun removeMissing(
        folder: String,
        rootJobId: JobId,
        trigger: JobTrigger,
    ) = logFailure {
        val update = Update(rootJobId, trigger)
        mutex.withLock {
            nfoMetadata.findBelow(folder).filter { it.isGone() }.forEach { update.forget(it) }
            update.finish()
        }
    }

    private suspend fun logFailure(block: suspend () -> Unit) {
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to read the NFO files next to media files", e)
        }
    }

    /** Like for pictures, the files on a missing disk still belong to their titles. */
    private suspend fun StoredNfo.isGone(): Boolean {
        val file = fs.getPath(filePath)
        val folder = file.parent ?: return true
        return (file.notExists() && folder.exists()) || !mediaLinkDao.hasMedia(folder.toString(), metadataId)
    }

    /** Collects what has to be done after the files of a scan are read. */
    private inner class Update(
        private val rootJobId: JobId,
        private val trigger: JobTrigger,
    ) {
        private val files = mutableMapOf<Path, Map<String, Path>>()
        private val changedTitles = mutableSetOf<MetadataId>()
        private val titlesToRefresh = mutableSetOf<MetadataId>()
        private val linksToFollow = mutableSetOf<MediaLink>()
        private val linksToFind = mutableSetOf<MediaLink>()

        /** Shows whose NFO file is about another one. */
        private val otherShows = mutableSetOf<MetadataId>()
        private lateinit var roots: Map<Path, LibraryId>

        private fun filesIn(folder: Path): Map<String, Path> = files.getOrPut(folder) { nfoFilesIn(folder) }

        private fun rootOf(file: Path): Path? = roots.keys.filter(file::startsWith).maxByOrNull(Path::getNameCount)

        suspend fun read(links: List<MediaLink>) {
            roots = libraryDao.fetchLibraryRootDirectories().associate { fs.getPath(it.filePath) to it.libraryId }
            val linksByFile = links.associateBy { fs.getPath(it.filePath!!) }.filterKeys { rootOf(it) != null }
            val (linked, unlinked) = linksByFile.entries.partition { it.value.metadataId != null }
            val stored = nfoMetadata.findAll(linked.map { it.value.metadataId!! })

            linked
                .filter { it.value.mediaKind == MediaKind.TV }
                .flatMap { (file) -> file.foldersBelow(rootOf(file)!!) }
                .distinct()
                .forEach { folder -> readShow(folder) { linked.filter { it.key.startsWith(folder) }.map { it.value } } }
            for ((file, link) in linked) {
                val current = stored[link.metadataId]
                if (link.mediaKind == MediaKind.MOVIE) readMovie(file, link, current) else readEpisodes(file, link, current)
            }
            val idle = mediaLinkDao.findIdsNotLookedUp(unlinked.map { it.value.id })
            for ((file, link) in unlinked) {
                if (link.id in idle && hasTitle(file, link.mediaKind)) linksToFind += link
            }
        }

        private suspend fun readShow(
            folder: Path,
            findLinks: () -> List<MediaLink>,
        ) {
            val showFile = filesIn(folder)[SHOW_NFO]
            val seasonFile = filesIn(folder)[SEASON_NFO]
            if (showFile == null && seasonFile == null) return
            val owner = localArtwork.findOwner(folder)?.let { metadataDao.find(it) } ?: return
            val isShow = owner.mediaType == MediaType.TV_SHOW
            val file = (if (isShow) showFile else seasonFile) ?: return
            // The file is about a season of the default order.
            if (!isShow && showOrderDao.find(owner.rootId ?: return).applied != null) return
            val current = nfoMetadata.findAll(listOf(owner.id))[owner.id]
            readTitle(file, current) { nfo, version ->
                if (isShow && nfo.idsOf(NfoKind.SHOW).contradict(owner)) {
                    otherShows += owner.id
                    linksToFollow += findLinks()
                    return@readTitle
                }
                val entry = nfo.find(if (isShow) NfoKind.SHOW else NfoKind.SEASON)
                val isOtherSeason = !isShow && entry?.seasonNumber != null && entry.seasonNumber != owner.index
                if (!isOtherSeason) save(owner, version, entry?.title ?: NfoTitle())
            }
        }

        private suspend fun readMovie(
            file: Path,
            link: MediaLink,
            current: StoredNfo?,
        ) {
            val folder = file.parent
            val nfoFile = filesIn(folder)[file.nfoName] ?: filesIn(folder)[MOVIE_NFO]?.takeIf {
                folder != rootOf(file) && localArtwork.findOwner(folder) == link.metadataId
            } ?: return
            readTitle(nfoFile, current) { nfo, version ->
                val movie = metadataDao.find(link.metadataId!!) ?: return@readTitle
                if (nfo.idsOf(NfoKind.MOVIE).contradict(movie)) {
                    linksToFollow += link
                } else {
                    save(movie, version, nfo.find(NfoKind.MOVIE)?.title ?: NfoTitle())
                }
            }
        }

        private suspend fun readEpisodes(
            file: Path,
            link: MediaLink,
            current: StoredNfo?,
        ) {
            if (link.rootMetadataId in otherShows) return
            val nfoFile = filesIn(file.parent)[file.nfoName] ?: return
            readTitle(nfoFile, current) { nfo, version ->
                val entries = nfo.entries.filter { it.kind == NfoKind.EPISODE }
                if (entries.isEmpty()) return@readTitle
                val ids = listOf(link.metadataId!!) + mediaLinkDao.findAdditionalEpisodeIds(link.id)
                val titles = metadataDao.findAllByIds(ids).mapNotNull { episode ->
                    val number = showOrderDao.findDefaultNumber(episode)
                    val entry = entries.firstOrNull { it.seasonNumber == number?.season && it.episodeNumber == number?.episode }
                        ?: entries.singleOrNull()?.takeIf { it.seasonNumber == null || it.episodeNumber == null }
                    entry?.let { episode to it.title }
                }
                if (titles.isEmpty()) linksToFollow += link
                titles.forEach { (episode, title) -> save(episode, version, title) }
            }
        }

        /** Calls [read] unless the [file] is the [current] one and didn't change, or can't be used. */
        private suspend fun readTitle(
            file: Path,
            current: StoredNfo?,
            read: suspend (Nfo, FileVersion) -> Unit,
        ) {
            val isCurrent = current?.filePath == file.toString()
            // Versions of a movie can have different files, the first one stays. The one of the folder is only a substitute.
            if (current != null && !isCurrent) {
                val other = fs.getPath(current.filePath)
                if (other.name.lowercase() != MOVIE_NFO && other.exists()) return
            }
            val (version, content) = try {
                // From before it is read, so that a later change is noticed.
                val version = FileVersion(file.toString(), file.fileSize(), file.getLastModifiedTime().toMillis())
                val isUnchanged = current != null && isCurrent &&
                    current.sizeBytes == version.sizeBytes && current.modifiedAt == version.modifiedAt
                if (isUnchanged) return
                version to readNfo(file)
            } catch (e: IOException) {
                logger.debug("Can't read {}", file, e)
                return
            }
            when {
                content.isOwn -> if (current != null && isCurrent) forget(current)
                content.nfo == null -> logger.debug("{} is not an NFO file that can be used", file)
                else -> read(content.nfo, version)
            }
        }

        private suspend fun save(
            title: Metadata,
            file: FileVersion,
            content: NfoTitle,
        ) {
            val nfo = StoredNfo(title.id, file.path, file.sizeBytes, file.modifiedAt, content)
            when (nfoMetadata.save(title, nfo)) {
                NfoChange.NONE -> {}

                NfoChange.APPLIED -> {
                    changedTitles += title.rootId ?: title.id
                }

                NfoChange.NEEDS_REFRESH -> {
                    titlesToRefresh += title.rootId ?: title.id
                }
            }
        }

        suspend fun forget(nfo: StoredNfo) {
            nfoMetadata.remove(nfo.metadataId)
            if (nfo.title == NfoTitle()) return
            val rootId = metadataDao.findRootIdOrSelf(nfo.metadataId) ?: return
            if (mediaLinkDao.findByRootMetadataIds(listOf(rootId), ContentAccess.All).isNotEmpty()) titlesToRefresh += rootId
        }

        private fun hasTitle(
            file: Path,
            mediaKind: MediaKind,
        ): Boolean {
            val folder = file.parent
            val root = rootOf(file)
            val (kind, candidates) = if (mediaKind == MediaKind.MOVIE) {
                NfoKind.MOVIE to listOfNotNull(filesIn(folder)[file.nfoName], filesIn(folder)[MOVIE_NFO].takeIf { folder != root })
            } else {
                NfoKind.SHOW to file.foldersBelow(root!!).mapNotNull { filesIn(it)[SHOW_NFO] }
            }
            return candidates.any { candidate ->
                try {
                    readNfo(candidate).nfo?.let { it.find(kind) != null || !it.idsOf(kind).isEmpty } == true
                } catch (_: IOException) {
                    false
                }
            }
        }

        suspend fun finish() {
            val payloads: Map<MediaLink, String?> = linksToFind.associateWith { null } +
                linksToFollow.filter { it.chosenAt == null }.associateWith { JobPayload.NfoMatch.encode() }
            val idle = mediaLinkDao.findIdsNotLookedUp(payloads.keys.map { it.id })
            payloads.filterKeys { it.id in idle }.forEach { (link, payload) -> identify(link, payload) }
            for (title in metadataDao.findAllByIds(titlesToRefresh)) {
                val command = if (title.mediaType == MediaType.MOVIE) {
                    LibraryCommand.RefreshMetadata(MetadataTarget.Movie(title.id), RefreshDepth.SELF_ONLY)
                } else {
                    LibraryCommand.RefreshMetadata(MetadataTarget.Show(title.id), RefreshDepth.SELF_AND_DESCENDANTS)
                }
                coordinator.submit(command, rootJobId = rootJobId, trigger = trigger)
            }
            changedTitles
                .mapNotNull { mediaLinkDao.findLibraryId(it, ContentAccess.All) }
                .distinct()
                .forEach { notificationBus.emit(Notification.MediaChanged(it)) }
        }

        private suspend fun identify(
            link: MediaLink,
            payload: String?,
        ) {
            queue.submit(
                NewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    targetPath = "/${link.directoryId.value}/${link.id.value}",
                    libraryId = roots.getValue(rootOf(fs.getPath(link.filePath!!))!!),
                    directoryId = link.directoryId,
                    trigger = trigger,
                    payload = payload,
                    rootJobId = rootJobId,
                    nextAttemptAt = System.currentTimeMillis(),
                ),
            )
        }
    }
}

/** Whether this is a file with a movie or episodes, and not one of their extras. */
internal val MediaLink.isTitleFile: Boolean
    get() = filePath != null && extraType == null && descriptor.isMediaFileLink() &&
        (mediaKind == MediaKind.MOVIE || mediaKind == MediaKind.TV)

private class FileVersion(
    val path: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
)

/** Ids that aren't known of the [title] tell nothing. */
private fun ExternalIds.contradict(title: Metadata): Boolean {
    val knownTmdbId = title.tmdbId
    if (tmdb != null && knownTmdbId != null) return tmdb != knownTmdbId
    val knownImdbId = title.imdbId
    return imdb != null && knownImdbId != null && imdb != knownImdbId
}
