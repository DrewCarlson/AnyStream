/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.db.tables.references.HIDDEN_NEXT_UP
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.UserId
import anystream.models.WatchedMedia
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.`val`
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** Who only returns for the credits hasn't watched it again. */
private val REPEAT_TIME = 1.hours

/** The titles that users watched to the end. */
@SingleIn(ServerScope::class)
@Inject
class WatchedMediaDao(
    private val db: DSLContext,
) {
    suspend fun markWatched(
        userId: UserId,
        metadataId: MetadataId,
        watchedAt: Instant = Clock.System.now(),
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.queueWatched(userId, listOf(metadataId), watchedAt, ignoredSince = watchedAt - REPEAT_TIME)
            tx
                .insertInto(WATCHED_MEDIA)
                .set(WATCHED_MEDIA.USER_ID, userId)
                .set(WATCHED_MEDIA.METADATA_ID, metadataId)
                .set(WATCHED_MEDIA.WATCHED_AT, watchedAt)
                .onConflict(WATCHED_MEDIA.USER_ID, WATCHED_MEDIA.METADATA_ID)
                .doUpdate()
                .set(WATCHED_MEDIA.WATCHED_AT, watchedAt)
                .where(WATCHED_MEDIA.WATCHED_AT.lt(watchedAt))
                .awaitFirstOrNull()
        }
    }

    suspend fun findWatchedAt(
        userId: UserId,
        metadataIds: List<MetadataId>,
    ): Map<MetadataId, Instant> {
        if (metadataIds.isEmpty()) return emptyMap()
        return db
            .selectFrom(WATCHED_MEDIA)
            .where(
                WATCHED_MEDIA.USER_ID.eq(userId),
                WATCHED_MEDIA.METADATA_ID.`in`(metadataIds),
            ).awaitInto<WatchedMedia>()
            .associate { it.metadataId to it.watchedAt }
    }

    /** When the user last decided about one of these titles or watched it to the end, null if never. */
    suspend fun findLastDecision(
        userId: UserId,
        metadataIds: List<MetadataId>,
    ): Instant? {
        val forgottenAt = db
            .select(FORGOTTEN_POSITION.FORGOTTEN_AT)
            .from(FORGOTTEN_POSITION)
            .where(FORGOTTEN_POSITION.USER_ID.eq(userId), FORGOTTEN_POSITION.METADATA_ID.`in`(metadataIds))
            .fetchAsync()
            .await()
            .mapNotNull { it.value1() }
        return (findWatchedAt(userId, metadataIds).values + forgottenAt).maxOrNull()
    }

    /** Mark movies and episodes, or remove their marks. Either way their positions are forgotten. */
    suspend fun setWatched(
        userId: UserId,
        metadataIds: List<MetadataId>,
        isWatched: Boolean,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (isWatched) {
                val now = Clock.System.now()
                tx.queueWatched(userId, metadataIds, now, ignoredSince = null)
                tx
                    .insertInto(WATCHED_MEDIA, WATCHED_MEDIA.USER_ID, WATCHED_MEDIA.METADATA_ID, WATCHED_MEDIA.WATCHED_AT)
                    .select(
                        tx
                            .select(
                                `val`(userId, WATCHED_MEDIA.USER_ID),
                                METADATA.ID,
                                `val`(now, WATCHED_MEDIA.WATCHED_AT),
                            ).from(METADATA)
                            .where(METADATA.ID.`in`(metadataIds)),
                    ).onConflict(WATCHED_MEDIA.USER_ID, WATCHED_MEDIA.METADATA_ID)
                    .doUpdate()
                    .set(WATCHED_MEDIA.WATCHED_AT, now)
                    .awaitFirstOrNull()
            } else {
                tx
                    .deleteFrom(WATCHED_MEDIA)
                    .where(WATCHED_MEDIA.USER_ID.eq(userId), WATCHED_MEDIA.METADATA_ID.`in`(metadataIds))
                    .awaitFirstOrNull()
                tx.removeQueued(userId, metadataIds)
                tx.rememberForgotten(userId, metadataIds)
            }
            tx.deletePositions(userId, metadataIds)
        }
    }

    /**
     * Forget the positions of movies and episodes.
     *
     * @param showId a show that isn't next up until something of it is watched again.
     * @return the positions, for [restorePositions].
     */
    suspend fun removePositions(
        userId: UserId,
        metadataIds: List<MetadataId>,
        showId: MetadataId? = null,
    ): List<PlaybackState> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val removed = tx.selectFrom(PLAYBACK_STATE).where(tx.isPositionOf(userId, metadataIds)).awaitInto<PlaybackState>()
            tx.deletePositions(userId, metadataIds)
            tx.rememberForgotten(userId, metadataIds)
            if (showId != null) {
                val now = Clock.System.now()
                tx
                    .insertInto(HIDDEN_NEXT_UP)
                    .set(HIDDEN_NEXT_UP.USER_ID, userId)
                    .set(HIDDEN_NEXT_UP.METADATA_ID, showId)
                    .set(HIDDEN_NEXT_UP.HIDDEN_AT, now)
                    .onConflict(HIDDEN_NEXT_UP.USER_ID, HIDDEN_NEXT_UP.METADATA_ID)
                    .doUpdate()
                    .set(HIDDEN_NEXT_UP.HIDDEN_AT, now)
                    .awaitFirstOrNull()
            }
            removed
        }

    /**
     * Take [removePositions] back. Files that were played again since then keep their new position.
     *
     * @param titleId what was removed, a movie or show.
     */
    suspend fun restorePositions(
        userId: UserId,
        titleId: MetadataId,
        positions: List<PlaybackState>,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .deleteFrom(HIDDEN_NEXT_UP)
                .where(HIDDEN_NEXT_UP.USER_ID.eq(userId), HIDDEN_NEXT_UP.METADATA_ID.eq(titleId))
                .awaitFirstOrNull()
            val files = positions.map(PlaybackState::mediaLinkId)
            val existing = tx
                .select(MEDIA_LINK.ID)
                .from(MEDIA_LINK)
                .where(MEDIA_LINK.ID.`in`(files))
                .awaitInto<MediaLinkId>()
            val played = tx
                .select(PLAYBACK_STATE.MEDIA_LINK_ID)
                .from(PLAYBACK_STATE)
                .where(PLAYBACK_STATE.USER_ID.eq(userId), PLAYBACK_STATE.MEDIA_LINK_ID.`in`(files))
                .awaitInto<MediaLinkId>()
            positions.filter { it.mediaLinkId in existing && it.mediaLinkId !in played }.forEach { position ->
                tx.insertInto(PLAYBACK_STATE).set(PlaybackStateRecord(position)).awaitFirstOrNull()
            }
        }
    }

    private suspend fun DSLContext.rememberForgotten(
        userId: UserId,
        metadataIds: List<MetadataId>,
    ) {
        val now = Clock.System.now()
        insertInto(FORGOTTEN_POSITION, FORGOTTEN_POSITION.USER_ID, FORGOTTEN_POSITION.METADATA_ID, FORGOTTEN_POSITION.FORGOTTEN_AT)
            .select(
                select(
                    `val`(userId, FORGOTTEN_POSITION.USER_ID),
                    METADATA.ID,
                    `val`(now, FORGOTTEN_POSITION.FORGOTTEN_AT),
                ).from(METADATA).where(METADATA.ID.`in`(metadataIds)),
            ).onConflict(FORGOTTEN_POSITION.USER_ID, FORGOTTEN_POSITION.METADATA_ID)
            .doUpdate()
            .set(FORGOTTEN_POSITION.FORGOTTEN_AT, now)
            .awaitFirstOrNull()
    }

    private suspend fun DSLContext.deletePositions(
        userId: UserId,
        metadataIds: List<MetadataId>,
    ) {
        deleteFrom(PLAYBACK_STATE).where(isPositionOf(userId, metadataIds)).awaitFirstOrNull()
    }

    private fun DSLContext.isPositionOf(
        userId: UserId,
        metadataIds: List<MetadataId>,
    ): Condition {
        val files = select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.METADATA_ID.`in`(metadataIds))
        return PLAYBACK_STATE.USER_ID
            .eq(userId)
            .and(PLAYBACK_STATE.METADATA_ID.`in`(metadataIds).or(PLAYBACK_STATE.MEDIA_LINK_ID.`in`(files)))
    }
}

/**
 * A file belongs to other episodes than before, so the marks that come from playing it do too. All files of a show can change
 * one after another, in any order. A mark stays when another file of the old episode was watched as well.
 */
internal suspend fun DSLContext.moveWatchedMarks(
    mediaLinkId: MediaLinkId,
    before: List<MetadataId>,
    now: List<MetadataId>,
) {
    if (before.isEmpty() || before.toSet() == now.toSet()) return
    for ((userId, play) in findLastPlays(PLAYBACK_HISTORY.MEDIA_LINK_ID.eq(mediaLinkId))) {
        val marked = select(WATCHED_MEDIA.METADATA_ID)
            .from(WATCHED_MEDIA)
            .where(
                WATCHED_MEDIA.USER_ID.eq(userId),
                WATCHED_MEDIA.METADATA_ID.`in`(before),
                WATCHED_MEDIA.WATCHED_AT.ge(play.start),
            ).awaitInto<MetadataId>()
        if (marked.isEmpty()) continue
        for (id in now - before.toSet()) {
            insertInto(WATCHED_MEDIA)
                .set(WATCHED_MEDIA.USER_ID, userId)
                .set(WATCHED_MEDIA.METADATA_ID, id)
                .set(WATCHED_MEDIA.WATCHED_AT, play.endInclusive)
                .onConflict(WATCHED_MEDIA.USER_ID, WATCHED_MEDIA.METADATA_ID)
                .doUpdate()
                .set(WATCHED_MEDIA.WATCHED_AT, play.endInclusive)
                .where(WATCHED_MEDIA.WATCHED_AT.lt(play.endInclusive))
                .awaitFirstOrNull()
        }
        for (id in marked - now.toSet()) {
            val isMark = WATCHED_MEDIA.USER_ID.eq(userId).and(WATCHED_MEDIA.METADATA_ID.eq(id))
            val others = select(MEDIA_LINK.ID)
                .from(MEDIA_LINK)
                .where(MEDIA_LINK.METADATA_ID.eq(id))
                .union(select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID).from(MEDIA_LINK_EPISODE).where(MEDIA_LINK_EPISODE.METADATA_ID.eq(id)))
            val other = findLastPlays(PLAYBACK_HISTORY.USER_ID.eq(userId).and(PLAYBACK_HISTORY.MEDIA_LINK_ID.`in`(others)))[userId]
            if (other == null) {
                deleteFrom(WATCHED_MEDIA).where(isMark).awaitFirstOrNull()
            } else {
                update(WATCHED_MEDIA).set(WATCHED_MEDIA.WATCHED_AT, other.endInclusive).where(isMark).awaitFirstOrNull()
            }
        }
    }
}

/** When each user watched something to the end the last time. Channels mark nothing as watched. */
private suspend fun DSLContext.findLastPlays(condition: Condition): Map<UserId, ClosedRange<Instant>> =
    select(PLAYBACK_HISTORY.USER_ID, PLAYBACK_HISTORY.STARTED_AT, PLAYBACK_HISTORY.WATCHED_MS)
        .from(PLAYBACK_HISTORY)
        .where(condition, PLAYBACK_HISTORY.IS_COMPLETE.isTrue, PLAYBACK_HISTORY.IS_LIVE.isFalse)
        .orderBy(PLAYBACK_HISTORY.STARTED_AT)
        .fetchAsync()
        .await()
        .associate { (userId, startedAt, watched) -> userId!! to startedAt!!..startedAt + watched!!.milliseconds }
