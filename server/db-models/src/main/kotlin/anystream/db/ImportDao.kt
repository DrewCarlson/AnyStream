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
package anystream.db

import anystream.db.tables.records.PlaybackStateRecord
import anystream.db.tables.references.FORGOTTEN_POSITION
import anystream.db.tables.references.IMPORTED_PLAYLIST
import anystream.db.tables.references.IMPORTED_STATE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.SHOW_ORDER
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.tables.references.USER_RATING
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.excluded
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

internal const val WATCHED = "WATCHED"
private const val POSITION = "POSITION"
private const val WATCHLIST = "WATCHLIST"
private const val RATING = "RATING"

/** When something happened that another server doesn't tell the time of. Everything in AnyStream is newer. */
val UNKNOWN_IMPORT_TIME: Instant = Instant.fromEpochMilliseconds(0)

/** A movie or show with the ids other servers know it by. */
class ImportableTitle(
    val id: MetadataId,
    val isShow: Boolean,
    val tmdbId: Int?,
    val imdbId: String?,
)

/** A file of the movie or show [titleId]. */
class ImportableFile(
    val path: String,
    val titleId: MetadataId,
    val isShow: Boolean,
)

class ImportedPosition(
    val position: Duration,
    val runtime: Duration,
    /** On the other server, to find the same version of the title. */
    val fileName: String?,
    val updatedAt: Instant,
)

/**
 * Takes over what users did on another server, whose `serverId` tells it apart from others.
 *
 * What is newer in AnyStream stays, and what was imported before isn't imported again. All of them return how much is
 * new, and change nothing for a preview.
 */
@SingleIn(ServerScope::class)
@Inject
class ImportDao(
    private val db: DSLContext,
) {
    suspend fun findTitles(): List<ImportableTitle> =
        db
            .select(METADATA.ID, METADATA.MEDIA_TYPE, METADATA.TMDB_ID, METADATA.IMDB_ID)
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW))
            .fetchAsync()
            .await()
            .map { (id, type, tmdbId, imdbId) -> ImportableTitle(id!!, type == MediaType.TV_SHOW, tmdbId, imdbId) }

    /** By season and number of the default order, which other servers use. */
    suspend fun findEpisodes(showId: MetadataId): Map<Pair<Int, Int>, MetadataId> =
        db
            .select(METADATA.REMOTE_ID, METADATA.PARENT_INDEX, METADATA.INDEX, METADATA.ID, SHOW_ORDER.APPLIED_ORDER)
            .from(METADATA)
            .leftJoin(SHOW_ORDER)
            .on(SHOW_ORDER.METADATA_ID.eq(METADATA.ROOT_ID))
            .where(
                METADATA.ROOT_ID.eq(showId),
                METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE),
                METADATA.PARENT_INDEX.isNotNull,
                METADATA.INDEX.isNotNull,
            )
            // The last one stays, which shouldn't be an episode that only a file tells.
            .orderBy(METADATA.REMOTE_ID.isNotNull)
            .fetchAsync()
            .await()
            .mapNotNull { (remoteId, season, number, id, order) ->
                findDefaultNumber(remoteId, season, number, order)?.let { (it.season to it.episode) to id!! }
            }.toMap()

    suspend fun findFiles(): List<ImportableFile> =
        db
            .select(MEDIA_LINK.FILE_PATH, METADATA.ID, METADATA.MEDIA_TYPE)
            .from(MEDIA_LINK)
            .join(METADATA)
            .on(METADATA.ID.eq(coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID)))
            .where(isVideoOfTitle(), MEDIA_LINK.FILE_PATH.isNotNull)
            .fetchAsync()
            .await()
            .map { (path, titleId, type) -> ImportableFile(path!!, titleId!!, type == MediaType.TV_SHOW) }

    /** @param watched movies and episodes with the time they were watched last. */
    suspend fun saveWatched(
        userId: UserId,
        serverId: String,
        watched: Map<MetadataId, Instant>,
        isPreview: Boolean,
    ): Int =
        change(isPreview) {
            val changes = findChanges(userId, serverId, WATCHED, watched)
            val current = findDecidedAt(userId, changes.keys)
            val new = changes.filter { (id, watchedAt) -> current[id].let { it == null || it < watchedAt } }
            if (!isPreview) {
                if (new.isNotEmpty()) {
                    val insert = insertInto(WATCHED_MEDIA, WATCHED_MEDIA.USER_ID, WATCHED_MEDIA.METADATA_ID, WATCHED_MEDIA.WATCHED_AT)
                    new.entries
                        .fold(insert) { step, (id, watchedAt) -> step.values(userId, id, watchedAt) }
                        .onConflict(WATCHED_MEDIA.USER_ID, WATCHED_MEDIA.METADATA_ID)
                        .doUpdate()
                        .set(WATCHED_MEDIA.WATCHED_AT, excluded(WATCHED_MEDIA.WATCHED_AT))
                        .awaitFirstOrNull()
                    val obsolete = findPositions(userId, PLAYBACK_STATE.METADATA_ID.`in`(new.keys))
                        .filter { it.updatedAt < new.getValue(it.metadataId) }
                    deletePositions(obsolete)
                }
                remember(userId, serverId, WATCHED, changes)
            }
            new.size
        }

    /** Positions of titles without a file can't be stored, they are imported once there is one. */
    suspend fun savePositions(
        userId: UserId,
        serverId: String,
        positions: Map<MetadataId, ImportedPosition>,
        isPreview: Boolean,
    ): Int =
        change(isPreview) {
            val times = positions.mapValues { (_, position) -> position.updatedAt }
            val changes = findChanges(userId, serverId, POSITION, times)
            val files = findVideos(changes.keys)
            val decidedAt = findDecidedAt(userId, changes.keys)
            val current = findPositions(
                userId,
                PLAYBACK_STATE.METADATA_ID
                    .`in`(changes.keys)
                    .or(PLAYBACK_STATE.MEDIA_LINK_ID.`in`(files.values.flatten().map(Video::id))),
            )
            val new = mutableMapOf<MediaLinkId, PlaybackState>()
            val outdated = mutableSetOf<PlaybackState>()
            val storable = changes.filterKeys(files::containsKey)
            for ((id, updatedAt) in storable) {
                val position = positions.getValue(id)
                val videos = files.getValue(id)
                val video = videos.firstOrNull { it.name.equals(position.fileName, ignoreCase = true) } ?: videos.first()
                val previous = current.filter { it.metadataId == id || it.mediaLinkId == video.id }
                val isOutdated = decidedAt[id].let { it != null && it > updatedAt } ||
                    previous.any { it.updatedAt >= updatedAt } ||
                    new[video.id].let { it != null && it.updatedAt >= updatedAt }
                if (isOutdated) continue
                outdated += previous
                new[video.id] = PlaybackState(
                    id = PlaybackStateId(ObjectId.next()),
                    mediaLinkId = video.id,
                    metadataId = video.titleId,
                    userId = userId,
                    position = position.position,
                    runtime = position.runtime,
                    createdAt = updatedAt,
                    updatedAt = updatedAt,
                )
            }
            if (!isPreview) {
                deletePositions(outdated)
                if (new.isNotEmpty()) batchInsert(new.values.map { PlaybackStateRecord(it) }).executeAsync().await()
                remember(userId, serverId, POSITION, storable)
            }
            new.size
        }

    /** @param titles movies and shows, those that are added last come first in the watchlist. */
    suspend fun saveWatchlist(
        userId: UserId,
        serverId: String,
        titles: Collection<MetadataId>,
        isPreview: Boolean,
    ): Int =
        change(isPreview) {
            val changes = findChanges(userId, serverId, WATCHLIST, titles.associateWith { UNKNOWN_IMPORT_TIME })
            val current = select(USER_LIST_ITEM.METADATA_ID)
                .from(USER_LIST_ITEM)
                .join(USER_LIST)
                .on(USER_LIST.ID.eq(USER_LIST_ITEM.LIST_ID))
                .where(USER_LIST.USER_ID.eq(userId), USER_LIST.NAME.isNull)
                .awaitInto<MetadataId>()
                .toSet()
            val new = changes.keys - current
            if (!isPreview) {
                if (new.isNotEmpty()) appendToList(findOrCreateWatchlist(userId), new.toList())
                remember(userId, serverId, WATCHLIST, changes)
            }
            new.size
        }

    /**
     * Creates the playlist, or adds what is new in it since the last import. One that the user has deleted doesn't
     * come back.
     */
    suspend fun savePlaylist(
        userId: UserId,
        serverId: String,
        remoteId: String,
        name: String,
        titles: Collection<MetadataId>,
        isPreview: Boolean,
    ): Int =
        change(isPreview) {
            val imported = select(IMPORTED_PLAYLIST.LIST_ID)
                .from(IMPORTED_PLAYLIST)
                .where(
                    IMPORTED_PLAYLIST.USER_ID.eq(userId),
                    IMPORTED_PLAYLIST.SERVER_ID.eq(serverId),
                    IMPORTED_PLAYLIST.REMOTE_ID.eq(remoteId),
                ).awaitFirstOrNull()
            val currentId = imported?.value1()
            if (titles.isEmpty() || (imported != null && currentId == null)) return@change 0
            val kind = "PLAYLIST:$remoteId"
            val changes = findChanges(userId, serverId, kind, titles.associateWith { UNKNOWN_IMPORT_TIME })
            val current = if (currentId == null) {
                emptySet()
            } else {
                select(USER_LIST_ITEM.METADATA_ID)
                    .from(USER_LIST_ITEM)
                    .where(USER_LIST_ITEM.LIST_ID.eq(currentId))
                    .awaitInto<MetadataId>()
                    .toSet()
            }
            val new = changes.keys - current
            if (!isPreview) {
                if (new.isNotEmpty()) appendToList(currentId ?: insertPlaylist(userId, serverId, remoteId, name), new.toList())
                remember(userId, serverId, kind, changes)
            }
            new.size
        }

    /**
     * Those that the user already gave in AnyStream stay.
     *
     * @param ratings from 1 to 10, of movies and shows.
     */
    suspend fun saveRatings(
        userId: UserId,
        serverId: String,
        ratings: Map<MetadataId, Int>,
        isPreview: Boolean,
    ): Int =
        change(isPreview) {
            val changes = findChanges(userId, serverId, RATING, ratings.mapValues { UNKNOWN_IMPORT_TIME })
            val current = select(USER_RATING.METADATA_ID)
                .from(USER_RATING)
                .where(USER_RATING.USER_ID.eq(userId), USER_RATING.METADATA_ID.`in`(changes.keys))
                .awaitInto<MetadataId>()
                .toSet()
            val new = changes.keys - current
            if (!isPreview) {
                if (new.isNotEmpty()) {
                    val insert =
                        insertInto(USER_RATING, USER_RATING.USER_ID, USER_RATING.METADATA_ID, USER_RATING.RATING, USER_RATING.RATED_AT)
                    new
                        .fold(insert) { step, id -> step.values(userId, id, ratings.getValue(id), UNKNOWN_IMPORT_TIME) }
                        .awaitFirstOrNull()
                }
                remember(userId, serverId, RATING, changes)
            }
            new.size
        }

    private suspend fun DSLContext.insertPlaylist(
        userId: UserId,
        serverId: String,
        remoteId: String,
        name: String,
    ): UserListId {
        val id = UserListId(ObjectId.next())
        insertInto(USER_LIST)
            .set(USER_LIST.ID, id)
            .set(USER_LIST.USER_ID, userId)
            .set(USER_LIST.NAME, name)
            .set(USER_LIST.CREATED_AT, Clock.System.now())
            .awaitFirstOrNull()
        insertInto(IMPORTED_PLAYLIST)
            .set(IMPORTED_PLAYLIST.USER_ID, userId)
            .set(IMPORTED_PLAYLIST.SERVER_ID, serverId)
            .set(IMPORTED_PLAYLIST.REMOTE_ID, remoteId)
            .set(IMPORTED_PLAYLIST.LIST_ID, id)
            .awaitFirstOrNull()
        return id
    }

    /** A preview only reads, and must not keep others from writing. */
    private suspend fun change(
        isPreview: Boolean,
        block: suspend DSLContext.() -> Int,
    ): Int = if (isPreview) db.block() else db.transactionCoroutine { configuration -> configuration.dsl().block() }

    /** What wasn't imported before, or changed on the other server since. Leaves out titles that were removed meanwhile. */
    private suspend fun DSLContext.findChanges(
        userId: UserId,
        serverId: String,
        kind: String,
        times: Map<MetadataId, Instant>,
    ): Map<MetadataId, Instant> {
        val imported = select(IMPORTED_STATE.METADATA_ID, IMPORTED_STATE.CHANGED_AT)
            .from(IMPORTED_STATE)
            .where(
                IMPORTED_STATE.USER_ID.eq(userId),
                IMPORTED_STATE.SERVER_ID.eq(serverId),
                IMPORTED_STATE.KIND.eq(kind),
                IMPORTED_STATE.METADATA_ID.`in`(times.keys),
            ).fetchAsync()
            .await()
            .associate { (id, changedAt) -> id!! to changedAt!! }
        val existing = select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.ID.`in`(times.keys))
            .awaitInto<MetadataId>()
            .toSet()
        return times.filter { (id, changedAt) -> id in existing && imported[id].let { it == null || it < changedAt } }
    }

    private suspend fun DSLContext.remember(
        userId: UserId,
        serverId: String,
        kind: String,
        changes: Map<MetadataId, Instant>,
    ) {
        if (changes.isEmpty()) return
        val insert = insertInto(
            IMPORTED_STATE,
            IMPORTED_STATE.USER_ID,
            IMPORTED_STATE.SERVER_ID,
            IMPORTED_STATE.KIND,
            IMPORTED_STATE.METADATA_ID,
            IMPORTED_STATE.CHANGED_AT,
        )
        changes.entries
            .fold(insert) { step, (id, changedAt) -> step.values(userId, serverId, kind, id, changedAt) }
            .onConflict(IMPORTED_STATE.USER_ID, IMPORTED_STATE.SERVER_ID, IMPORTED_STATE.KIND, IMPORTED_STATE.METADATA_ID)
            .doUpdate()
            .set(IMPORTED_STATE.CHANGED_AT, excluded(IMPORTED_STATE.CHANGED_AT))
            .awaitFirstOrNull()
    }

    /** When titles were watched, or marked as unwatched, or their positions were removed. The latest of it counts. */
    private suspend fun DSLContext.findDecidedAt(
        userId: UserId,
        ids: Set<MetadataId>,
    ): Map<MetadataId, Instant> =
        select(WATCHED_MEDIA.METADATA_ID, WATCHED_MEDIA.WATCHED_AT)
            .from(WATCHED_MEDIA)
            .where(WATCHED_MEDIA.USER_ID.eq(userId), WATCHED_MEDIA.METADATA_ID.`in`(ids))
            .unionAll(
                select(FORGOTTEN_POSITION.METADATA_ID, FORGOTTEN_POSITION.FORGOTTEN_AT)
                    .from(FORGOTTEN_POSITION)
                    .where(FORGOTTEN_POSITION.USER_ID.eq(userId), FORGOTTEN_POSITION.METADATA_ID.`in`(ids)),
            ).fetchAsync()
            .await()
            .groupBy({ (id) -> id!! }) { (_, decidedAt) -> decidedAt!! }
            .mapValues { (_, times) -> times.max() }

    private suspend fun DSLContext.findPositions(
        userId: UserId,
        condition: Condition,
    ): List<PlaybackState> =
        selectFrom(PLAYBACK_STATE)
            .where(PLAYBACK_STATE.USER_ID.eq(userId), condition)
            .awaitInto()

    private suspend fun DSLContext.deletePositions(states: Collection<PlaybackState>) {
        if (states.isEmpty()) return
        deleteFrom(PLAYBACK_STATE).where(PLAYBACK_STATE.ID.`in`(states.map { it.id })).awaitFirstOrNull()
    }

    /** @param titleId the first episode of a file with several. */
    private class Video(
        val id: MediaLinkId,
        val titleId: MetadataId,
        path: String?,
    ) {
        val name = path?.substringAfterLast('/')?.substringAfterLast('\\')
    }

    /** The files of movies and episodes. */
    private suspend fun DSLContext.findVideos(ids: Set<MetadataId>): Map<MetadataId, List<Video>> {
        val videos = select(MEDIA_LINK.METADATA_ID, MEDIA_LINK.ID, MEDIA_LINK.METADATA_ID, MEDIA_LINK.FILE_PATH)
            .from(MEDIA_LINK)
            .where(isVideoOfTitle(), MEDIA_LINK.METADATA_ID.`in`(ids))
            .unionAll(
                select(MEDIA_LINK_EPISODE.METADATA_ID, MEDIA_LINK.ID, MEDIA_LINK.METADATA_ID, MEDIA_LINK.FILE_PATH)
                    .from(MEDIA_LINK_EPISODE)
                    .join(MEDIA_LINK)
                    .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
                    .where(isVideoOfTitle(), MEDIA_LINK_EPISODE.METADATA_ID.`in`(ids)),
            ).fetchAsync()
            .await()
        return videos
            .map { (id, fileId, titleId, path) -> id!! to Video(fileId!!, titleId!!, path) }
            .groupBy({ (id) -> id }) { (_, video) -> video }
    }

    private fun isVideoOfTitle(): Condition =
        MEDIA_LINK.METADATA_ID.isNotNull
            .and(MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO))
            .and(MEDIA_LINK.EXTRA_TYPE.isNull)
            .and(isPresent())
}
