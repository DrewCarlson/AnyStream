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

import anystream.db.statistics.isSamePlay
import anystream.db.tables.records.PlaybackHistoryRecord
import anystream.db.tables.references.AUDIOBOOK_LISTEN
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.IMPORTED_STATE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.OFFLINE_PLAYBACK
import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.db.tables.references.USER
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackState
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.HistoryEntry
import anystream.models.api.HistoryResponse
import anystream.models.api.PlaybackStats
import anystream.models.api.TitlePlaybackStats
import anystream.models.api.UserPlaybackStats
import anystream.models.isComplete
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.countDistinct
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.max
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.row
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.sum
import org.jooq.impl.DSL.`val`
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

private const val STATS_TITLE_LIMIT = 10

/** Where the next page of the history starts, which still works when the entry was deleted. */
data class HistoryCursor(
    val startedAt: Instant,
    val id: Int,
) {
    override fun toString(): String = "$id@$startedAt"

    companion object {
        fun parse(value: String): HistoryCursor? {
            val id = value.substringBefore('@').toIntOrNull()
            val startedAt = Instant.parseOrNull(value.substringAfter('@'))
            return if (id == null || startedAt == null) null else HistoryCursor(startedAt, id)
        }
    }
}

/** How something was played, null is unknown. */
data class PlaybackDetails(
    val device: String? = null,
    /** Like Android TV or Web. */
    val client: String? = null,
    val isRemote: Boolean? = null,
    val method: PlaybackMethod? = null,
    val reasons: Set<PlaybackReason> = emptySet(),
    /** Of the picture that is sent. */
    val height: Int? = null,
)

/** What users played, also after its title or file is gone. */
@SingleIn(ServerScope::class)
@Inject
class PlaybackHistoryDao(
    private val db: DSLContext,
) {
    /**
     * @param isLive whether it was watched on a channel.
     * @return the id of the new entry, null when the title of [state] doesn't exist anymore.
     */
    suspend fun insert(
        state: PlaybackState,
        startedAt: Instant,
        watched: Duration,
        isComplete: Boolean = state.isComplete,
        endedAt: Instant? = null,
        details: PlaybackDetails = PlaybackDetails(),
        isLive: Boolean = false,
    ): Int? = db.insertEntry(state, startedAt, watched, isComplete, endedAt, details, isLive)

    private suspend fun DSLContext.insertEntry(
        state: PlaybackState,
        startedAt: Instant,
        watched: Duration,
        isComplete: Boolean,
        endedAt: Instant?,
        details: PlaybackDetails,
        isLive: Boolean = false,
    ): Int? {
        // The file can be matched to another title while it is played.
        val currentId = field(select(MEDIA_LINK.METADATA_ID).from(MEDIA_LINK).where(MEDIA_LINK.ID.eq(state.mediaLinkId)))
        val title = Title(state.mediaLinkId)
        val libraryId = field(
            select(DIRECTORY.LIBRARY_ID)
                .from(MEDIA_LINK)
                .join(DIRECTORY)
                .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
                .where(MEDIA_LINK.ID.eq(state.mediaLinkId)),
        )
        return this
            .insertInto(
                PLAYBACK_HISTORY,
                PLAYBACK_HISTORY.USER_ID,
                PLAYBACK_HISTORY.MEDIA_LINK_ID,
                PLAYBACK_HISTORY.STARTED_AT,
                PLAYBACK_HISTORY.WATCHED_MS,
                PLAYBACK_HISTORY.IS_COMPLETE,
                PLAYBACK_HISTORY.METADATA_ID,
                PLAYBACK_HISTORY.SHOW_ID,
                PLAYBACK_HISTORY.TITLE,
                PLAYBACK_HISTORY.SHOW_TITLE,
                PLAYBACK_HISTORY.SEASON,
                PLAYBACK_HISTORY.EPISODE,
                PLAYBACK_HISTORY.LAST_EPISODE,
                PLAYBACK_HISTORY.LIBRARY_ID,
                PLAYBACK_HISTORY.ENDED_AT,
                PLAYBACK_HISTORY.DEVICE,
                PLAYBACK_HISTORY.CLIENT,
                PLAYBACK_HISTORY.IS_REMOTE,
                PLAYBACK_HISTORY.METHOD,
                PLAYBACK_HISTORY.REASONS,
                PLAYBACK_HISTORY.HEIGHT,
                PLAYBACK_HISTORY.IS_LIVE,
            ).select(
                select(
                    `val`(state.userId, PLAYBACK_HISTORY.USER_ID),
                    `val`(state.mediaLinkId, PLAYBACK_HISTORY.MEDIA_LINK_ID),
                    `val`(startedAt, PLAYBACK_HISTORY.STARTED_AT),
                    `val`(watched.inWholeMilliseconds, PLAYBACK_HISTORY.WATCHED_MS),
                    `val`(isComplete, PLAYBACK_HISTORY.IS_COMPLETE),
                    METADATA.ID,
                    METADATA.ROOT_ID,
                    title.name,
                    title.showName,
                    METADATA.PARENT_INDEX,
                    METADATA.INDEX,
                    title.lastEpisode,
                    libraryId,
                    `val`(endedAt, PLAYBACK_HISTORY.ENDED_AT),
                    `val`(details.device, PLAYBACK_HISTORY.DEVICE),
                    `val`(details.client, PLAYBACK_HISTORY.CLIENT),
                    `val`(details.isRemote, PLAYBACK_HISTORY.IS_REMOTE),
                    `val`(details.method, PLAYBACK_HISTORY.METHOD),
                    `val`(details.reasonNames, PLAYBACK_HISTORY.REASONS),
                    `val`(details.height, PLAYBACK_HISTORY.HEIGHT),
                    `val`(isLive, PLAYBACK_HISTORY.IS_LIVE),
                ).from(METADATA)
                    .where(METADATA.ID.eq(coalesce(currentId, `val`(state.metadataId, METADATA.ID)))),
            ).returningResult(PLAYBACK_HISTORY.ID)
            .awaitFirstOrNull()
            ?.value1()
    }

    suspend fun exists(id: Int): Boolean = db.fetchCountAsync(PLAYBACK_HISTORY, PLAYBACK_HISTORY.ID.eq(id)) > 0

    /** @return false when the user has deleted the entry. */
    suspend fun update(
        id: Int,
        watched: Duration,
        isComplete: Boolean,
        endedAt: Instant? = null,
        details: PlaybackDetails = PlaybackDetails(),
    ): Boolean = db.updateEntry(id, watched, isComplete, endedAt, details)

    private suspend fun DSLContext.updateEntry(
        id: Int,
        watched: Duration,
        isComplete: Boolean,
        endedAt: Instant?,
        details: PlaybackDetails,
    ): Boolean {
        return this
            .update(PLAYBACK_HISTORY)
            .set(PLAYBACK_HISTORY.WATCHED_MS, watched.inWholeMilliseconds)
            .set(PLAYBACK_HISTORY.IS_COMPLETE, isComplete)
            .set(PLAYBACK_HISTORY.ENDED_AT, endedAt)
            .set(PLAYBACK_HISTORY.DEVICE, details.device)
            .set(PLAYBACK_HISTORY.CLIENT, details.client)
            .set(PLAYBACK_HISTORY.IS_REMOTE, details.isRemote)
            .set(PLAYBACK_HISTORY.METHOD, details.method)
            .set(PLAYBACK_HISTORY.REASONS, details.reasonNames)
            .set(PLAYBACK_HISTORY.HEIGHT, details.height)
            .where(PLAYBACK_HISTORY.ID.eq(id))
            .awaitFirstOrNull() == 1
    }

    /** @return the latest time that a device sent for what the user played offline from [startedAt] on, null when it is new. */
    suspend fun findOfflineUpdate(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        startedAt: Instant,
    ): Instant? =
        db
            .select(OFFLINE_PLAYBACK.UPDATED_AT)
            .from(OFFLINE_PLAYBACK)
            .where(isOfflinePlayback(userId, mediaLinkId, startedAt))
            .awaitFirstOrNull()
            ?.value1()

    /**
     * Remember what was played offline, and add it to the history unless [watched] is null. An entry that the user has
     * deleted doesn't come back when there is more of it.
     *
     * @param sentStartedAt together with [sentUpdatedAt] what the device sent.
     */
    suspend fun saveOffline(
        state: PlaybackState,
        startedAt: Instant,
        watched: Duration?,
        sentStartedAt: Instant,
        sentUpdatedAt: Instant,
        details: PlaybackDetails = PlaybackDetails(),
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isSame = isOfflinePlayback(state.userId, state.mediaLinkId, sentStartedAt)
            val knownId = tx
                .select(OFFLINE_PLAYBACK.HISTORY_ID)
                .from(OFFLINE_PLAYBACK)
                .where(isSame)
                .awaitFirstOrNull()
                ?.value1()
            val historyId = when {
                watched == null -> knownId
                knownId == null -> tx.insertEntry(state, startedAt, watched, state.isComplete, state.updatedAt, details)
                else -> knownId.also { tx.updateEntry(it, watched, state.isComplete, state.updatedAt, details) }
            }
            tx
                .insertInto(OFFLINE_PLAYBACK)
                .set(OFFLINE_PLAYBACK.USER_ID, state.userId)
                .set(OFFLINE_PLAYBACK.MEDIA_LINK_ID, state.mediaLinkId)
                .set(OFFLINE_PLAYBACK.STARTED_AT, sentStartedAt)
                .set(OFFLINE_PLAYBACK.UPDATED_AT, sentUpdatedAt)
                .set(OFFLINE_PLAYBACK.HISTORY_ID, historyId)
                .onConflict(OFFLINE_PLAYBACK.USER_ID, OFFLINE_PLAYBACK.MEDIA_LINK_ID, OFFLINE_PLAYBACK.STARTED_AT)
                .doUpdate()
                .set(OFFLINE_PLAYBACK.UPDATED_AT, sentUpdatedAt)
                .set(OFFLINE_PLAYBACK.HISTORY_ID, historyId)
                .awaitFirstOrNull()
        }
    }

    private fun isOfflinePlayback(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        startedAt: Instant,
    ): Condition =
        OFFLINE_PLAYBACK.USER_ID
            .eq(userId)
            .and(OFFLINE_PLAYBACK.MEDIA_LINK_ID.eq(mediaLinkId))
            .and(OFFLINE_PLAYBACK.STARTED_AT.eq(startedAt))

    /**
     * The history of a user. With limits it doesn't contain titles that are gone, as nobody knows whether they would be visible.
     *
     * @param before the last entry of the previous page, see [HistoryResponse.nextCursor].
     */
    suspend fun find(
        userId: UserId,
        access: ContentAccess,
        limit: Int,
        before: HistoryCursor? = null,
    ): HistoryResponse {
        val entries = db
            .select(PLAYBACK_HISTORY, METADATA.ID)
            .from(PLAYBACK_HISTORY)
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(PLAYBACK_HISTORY.METADATA_ID))
            .where(
                PLAYBACK_HISTORY.USER_ID.eq(userId),
                before?.run { row(PLAYBACK_HISTORY.STARTED_AT, PLAYBACK_HISTORY.ID).lt(startedAt, id) } ?: noCondition(),
                access.allowsTitle(),
            ).orderBy(PLAYBACK_HISTORY.STARTED_AT.desc(), PLAYBACK_HISTORY.ID.desc())
            .limit(limit + 1)
            .fetchAsync()
            .await()
            .map { (entry, metadataId) -> entry.toEntry(metadataId) }
        val page = entries.take(limit)
        return HistoryResponse(
            page,
            nextCursor = page
                .lastOrNull()
                ?.takeIf { entries.size > limit }
                ?.run { HistoryCursor(startedAt, id).toString() },
        )
    }

    /** @return false when the user has no such entry. */
    suspend fun delete(
        userId: UserId,
        id: Int,
    ): Boolean = db.transactionCoroutine { it.dsl().deleteHistory(userId, listOf(id)) }

    /** Also what was imported and the audiobooks, but not the music, which has its own [MusicListenDao.deleteAll]. */
    suspend fun deleteAll(userId: UserId) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.deleteFrom(PLAYBACK_HISTORY).where(PLAYBACK_HISTORY.USER_ID.eq(userId)).awaitFirstOrNull()
            tx.deleteFrom(AUDIOBOOK_LISTEN).where(AUDIOBOOK_LISTEN.USER_ID.eq(userId)).awaitFirstOrNull()
            tx
                .update(IMPORTED_STATE)
                .set(IMPORTED_STATE.IS_IN_HISTORY, false)
                .where(IMPORTED_STATE.USER_ID.eq(userId))
                .awaitFirstOrNull()
        }
    }

    /** What all users started after [since], only for administrators. */
    suspend fun fetchStats(since: Instant): PlaybackStats {
        val isRecent = PLAYBACK_HISTORY.STARTED_AT.ge(since)
        val plays = count()
        val watched = sum(PLAYBACK_HISTORY.WATCHED_MS)
        val lastPlayedAt = max(PLAYBACK_HISTORY.STARTED_AT)
        val users = db
            .select(USER.ID, USER.USERNAME, USER.DISPLAY_NAME, plays, watched, lastPlayedAt)
            .from(PLAYBACK_HISTORY)
            .join(USER)
            .on(USER.ID.eq(PLAYBACK_HISTORY.USER_ID))
            .where(isRecent)
            .groupBy(USER.ID)
            .orderBy(watched.desc(), USER.ID)
            .fetchAsync()
            .await()
            .map { record ->
                UserPlaybackStats(
                    user = UserPublic(record[USER.ID]!!, record[USER.USERNAME]!!, record[USER.DISPLAY_NAME]!!),
                    plays = record[plays],
                    watched = record[watched].toDuration(),
                    lastPlayedAt = record[lastPlayedAt]!!,
                )
            }
        val titleId = coalesce(PLAYBACK_HISTORY.SHOW_ID, PLAYBACK_HISTORY.METADATA_ID)
        val title = max(coalesce(PLAYBACK_HISTORY.SHOW_TITLE, PLAYBACK_HISTORY.TITLE))
        val showId = max(PLAYBACK_HISTORY.SHOW_ID)
        val viewers = countDistinct(PLAYBACK_HISTORY.USER_ID)
        val titles = db
            .select(title, showId, plays, viewers, watched)
            .from(PLAYBACK_HISTORY)
            .where(isRecent)
            .groupBy(titleId)
            .orderBy(watched.desc(), titleId)
            .limit(STATS_TITLE_LIMIT)
            .fetchAsync()
            .await()
            .map { record ->
                TitlePlaybackStats(
                    title = record[title].orEmpty(),
                    isShow = record[showId] != null,
                    plays = record[plays],
                    users = record[viewers],
                    watched = record[watched].toDuration(),
                )
            }
        return PlaybackStats(
            plays = users.sumOf(UserPlaybackStats::plays),
            watched = users.fold(Duration.ZERO) { sum, user -> sum + user.watched },
            users = users,
            titles = titles,
        )
    }
}

private val PlaybackDetails.reasonNames: String?
    get() = reasons.sorted().joinToString(",") { it.name }.ifEmpty { null }

/** What was imported only stands for a play that nobody has recorded here, so it goes together with the entry. */
internal suspend fun DSLContext.deleteHistory(
    userId: UserId,
    ids: List<Int>,
): Boolean {
    val isWanted = PLAYBACK_HISTORY.USER_ID.eq(userId).and(PLAYBACK_HISTORY.ID.`in`(ids))
    val entries = select(PLAYBACK_HISTORY.METADATA_ID, PLAYBACK_HISTORY.STARTED_AT, PLAYBACK_HISTORY.ENDED_AT, PLAYBACK_HISTORY.WATCHED_MS)
        .from(PLAYBACK_HISTORY)
        .where(isWanted)
        .fetchAsync()
        .await()
    entries.forEach { (titleId, startedAt, endedAt, watched) ->
        val start = startedAt!!.toEpochMilliseconds()
        val end = maxOf(endedAt?.toEpochMilliseconds() ?: 0, start + (watched ?: 0))
        findImported(userId, titleId!!).filter { isSamePlay(it.time, start..end) }.forEach { hide(userId, titleId, it.serverId) }
    }
    return deleteFrom(PLAYBACK_HISTORY).where(isWanted).awaitFirstOrNull() != 0
}

/** Also what other servers know about the same play, which would take its place otherwise. */
internal suspend fun DSLContext.hideImported(
    userId: UserId,
    titleId: MetadataId,
    serverId: String,
): Boolean {
    val imported = findImported(userId, titleId)
    val entry = imported.find { it.serverId == serverId } ?: return false
    imported.filter { it == entry || isSamePlay(it.time, entry.time) }.forEach { hide(userId, titleId, it.serverId) }
    return true
}

private data class ImportedPlay(
    val serverId: String,
    val time: LongRange,
)

private suspend fun DSLContext.findImported(
    userId: UserId,
    titleId: MetadataId,
): List<ImportedPlay> =
    select(IMPORTED_STATE.SERVER_ID, IMPORTED_STATE.CHANGED_AT, METADATA.RUNTIME)
        .from(IMPORTED_STATE)
        .join(METADATA)
        .on(METADATA.ID.eq(IMPORTED_STATE.METADATA_ID))
        .where(
            IMPORTED_STATE.USER_ID.eq(userId),
            IMPORTED_STATE.METADATA_ID.eq(titleId),
            IMPORTED_STATE.KIND.eq(WATCHED),
            IMPORTED_STATE.IS_IN_HISTORY.isTrue,
        ).fetchAsync()
        .await()
        .map { (serverId, changedAt, runtime) ->
            val end = changedAt!!.toEpochMilliseconds()
            ImportedPlay(serverId!!, end - (runtime?.inWholeMilliseconds ?: 0)..end)
        }

private suspend fun DSLContext.hide(
    userId: UserId,
    titleId: MetadataId,
    serverId: String,
) {
    update(IMPORTED_STATE)
        .set(IMPORTED_STATE.IS_IN_HISTORY, false)
        .where(
            IMPORTED_STATE.USER_ID.eq(userId),
            IMPORTED_STATE.METADATA_ID.eq(titleId),
            IMPORTED_STATE.KIND.eq(WATCHED),
            IMPORTED_STATE.SERVER_ID.eq(serverId),
        ).awaitFirstOrNull()
}

/** @param existingId null when the title is gone. */
internal fun PlaybackHistoryRecord.toEntry(existingId: MetadataId?) =
    HistoryEntry(
        id = id!!,
        title = title,
        showTitle = showTitle,
        season = season,
        episode = episode,
        lastEpisode = lastEpisode,
        metadataId = existingId,
        showId = showId.takeIf { existingId != null },
        startedAt = startedAt,
        watched = watchedMs.milliseconds,
        isComplete = isComplete,
    )

private fun BigDecimal?.toDuration(): Duration = (this?.toLong() ?: 0).milliseconds

/** Grows with each entry that gets another title, which can't be seen from the number of entries. */
internal val changedHistoryTitles = AtomicLong()

/** The history of a file that was matched to another title belongs to that one. */
internal suspend fun DSLContext.updateHistoryTitle(mediaLinkId: MediaLinkId) {
    val title = Title(mediaLinkId)
    val currentId = select(MEDIA_LINK.METADATA_ID).from(MEDIA_LINK).where(MEDIA_LINK.ID.eq(mediaLinkId))
    update(PLAYBACK_HISTORY)
        .set(
            row(
                PLAYBACK_HISTORY.METADATA_ID,
                PLAYBACK_HISTORY.SHOW_ID,
                PLAYBACK_HISTORY.TITLE,
                PLAYBACK_HISTORY.SHOW_TITLE,
                PLAYBACK_HISTORY.SEASON,
                PLAYBACK_HISTORY.EPISODE,
                PLAYBACK_HISTORY.LAST_EPISODE,
            ),
            select(METADATA.ID, METADATA.ROOT_ID, title.name, title.showName, METADATA.PARENT_INDEX, METADATA.INDEX, title.lastEpisode)
                .from(METADATA)
                .where(METADATA.ID.eq(currentId)),
        ).where(PLAYBACK_HISTORY.MEDIA_LINK_ID.eq(mediaLinkId))
        .awaitFirstOrNull()
    changedHistoryTitles.incrementAndGet()
}

/** What the history copies in a query of [METADATA], for the title in the file [mediaLinkId]. */
private class Title(
    mediaLinkId: MediaLinkId,
) {
    private val show = METADATA.`as`("show")
    private val lastEpisodeTitle = METADATA.`as`("last_episode")

    val name: Field<String?> = coalesce(METADATA.TITLE, "")
    val showName: Field<String?> = field(select(show.TITLE).from(show).where(show.ID.eq(METADATA.ROOT_ID)))
    val lastEpisode: Field<Int?> = field(
        select(max(lastEpisodeTitle.INDEX))
            .from(MEDIA_LINK_EPISODE)
            .join(lastEpisodeTitle)
            .on(lastEpisodeTitle.ID.eq(MEDIA_LINK_EPISODE.METADATA_ID))
            .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(mediaLinkId)),
    )
}
