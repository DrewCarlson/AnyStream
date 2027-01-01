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

import anystream.data.hasReadingState
import anystream.data.isMarked
import anystream.data.isRegularEpisode
import anystream.data.isWatched
import anystream.data.latestByTitle
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.READING_STATE
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.isComplete
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.max
import org.jooq.impl.DSL.min
import org.jooq.impl.DSL.noCondition
import kotlin.time.Instant

/** When [userId], or anybody if it is null, last watched something of the movies and shows. */
internal suspend fun DSLContext.findLastWatched(userId: UserId?): Map<MetadataId, Instant> {
    val titleId = coalesce(METADATA.ROOT_ID, METADATA.ID)
    val positions = select(titleId, max(PLAYBACK_STATE.UPDATED_AT))
        .from(PLAYBACK_STATE)
        .join(METADATA)
        .on(METADATA.ID.eq(PLAYBACK_STATE.METADATA_ID))
        .where(if (userId == null) noCondition() else PLAYBACK_STATE.USER_ID.eq(userId))
        .groupBy(titleId)
        .fetchAsync()
        .await()
        .map { (id, time) -> id!! to time!! }
    val watched = select(titleId, max(WATCHED_MEDIA.WATCHED_AT))
        .from(WATCHED_MEDIA)
        .join(METADATA)
        .on(METADATA.ID.eq(WATCHED_MEDIA.METADATA_ID))
        .where(if (userId == null) noCondition() else WATCHED_MEDIA.USER_ID.eq(userId))
        .groupBy(titleId)
        .fetchAsync()
        .await()
        .map { (id, time) -> id!! to time!! }
    return (positions + watched).groupBy({ (id) -> id }) { (_, time) -> time }.mapValues { (_, times) -> times.max() }
}

/** When [userId] last read something of the books. */
internal suspend fun DSLContext.findLastRead(userId: UserId): Map<MetadataId, Instant> =
    select(READING_STATE.METADATA_ID, READING_STATE.UPDATED_AT)
        .from(READING_STATE)
        .where(READING_STATE.USER_ID.eq(userId))
        .fetchAsync()
        .await()
        .associate { (id, time) -> id!! to time!! }

/** When the newest episode of each show arrived in [libraryId], or in any library. Another version of an episode isn't newer. */
internal suspend fun DSLContext.findNewestEpisodes(
    libraryId: LibraryId?,
    access: ContentAccess,
): Map<MetadataId, Instant> {
    val isReady = isPlayable(access, libraryId).and(MEDIA_LINK.ROOT_METADATA_ID.isNotNull).and(MEDIA_LINK.FIRST_READY_AT.isNotNull)
    val files = select(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID, min(MEDIA_LINK.FIRST_READY_AT))
        .from(MEDIA_LINK)
        .where(isReady)
        // Files whose episode isn't known count on their own.
        .groupBy(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID, DSL.`when`(MEDIA_LINK.METADATA_ID.isNull, MEDIA_LINK.ID))
        .fetchAsync()
        .await()
        .map { (showId, episodeId, time) -> Triple(showId!!, episodeId, time!!) }
    val filesWithMore = select(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK_EPISODE.METADATA_ID, min(MEDIA_LINK.FIRST_READY_AT))
        .from(MEDIA_LINK_EPISODE)
        .join(MEDIA_LINK)
        .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
        .where(isReady)
        .groupBy(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK_EPISODE.METADATA_ID)
        .fetchAsync()
        .await()
        .map { (showId, episodeId, time) -> Triple(showId!!, episodeId, time!!) }
    val (known, unknown) = (files + filesWithMore).partition { (_, episodeId) -> episodeId != null }
    val arrived = known
        .groupBy { (showId, episodeId) -> showId to episodeId }
        .map { (_, versions) -> versions.minBy { (_, _, time) -> time } }
    return (arrived + unknown)
        .groupBy({ (showId) -> showId }) { (_, _, time) -> time }
        .mapValues { (_, times) -> Instant.fromEpochMilliseconds(times.max()) }
}

/** Restricts a query of [METADATA] to movies with a position before their end, books that are being read, and shows of which a part was watched. */
internal suspend fun DSLContext.isStarted(
    userId: UserId,
    type: MediaType,
    access: ContentAccess,
): Condition {
    if (type == MediaType.BOOK) return hasReadingState(userId, isFinished = false)
    val positions = findPositionsWithShow(userId, access)
    val showIds = positions.associate { (state, showId) -> state.metadataId to showId }
    val startedIds = positions
        .map { (state, _) -> state }
        .latestByTitle()
        .filterValues { !it.isComplete }
        .keys
        .map { showIds[it] ?: it }
    val hasPosition = METADATA.ID.`in`(startedIds)
    if (type != MediaType.TV_SHOW) return hasPosition
    val episode = METADATA.`as`("started_episode")
    val hasWatchedEpisode = exists(
        selectOne().from(episode).where(episode.ROOT_ID.eq(METADATA.ID), episode.isRegularEpisode(), isMarked(userId, episode.ID)),
    )
    return hasPosition.or(hasWatchedEpisode).and(isWatched(userId, type, isWatched = false, access))
}
