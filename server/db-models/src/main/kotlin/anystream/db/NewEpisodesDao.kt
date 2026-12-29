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

import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.NEW_EPISODES_STATE
import anystream.db.tables.references.SHOW_FOLLOW
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.NewEpisode
import anystream.models.api.NewEpisodesResponse
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.reactive.awaitSingle
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.countDistinct
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.min
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Older ones aren't news anymore. */
private val NEW_EPISODE_AGE = 30.days
private const val MAX_NEW_EPISODES = 100

/**
 * The shows that users follow, and their episodes that arrived since then. A trigger on [WATCHED_MEDIA] adds the shows
 * of which an episode was watched.
 */
@SingleIn(ServerScope::class)
@Inject
class NewEpisodesDao(
    private val db: DSLContext,
) {
    /** What [userId] hasn't watched yet, the last ones only. */
    suspend fun find(
        userId: UserId,
        access: ContentAccess,
        now: Instant = Clock.System.now(),
    ): NewEpisodesResponse {
        val (followsWatched, seenAt) = db.fetchFollowState(userId)
        val show = METADATA.`as`("show")
        val arrivedAt = arrivedAt()
        val episodes = db
            .select(METADATA.ID, METADATA.TITLE, show.ID, show.TITLE, METADATA.PARENT_INDEX, METADATA.INDEX, arrivedAt)
            .from(SHOW_FOLLOW)
            .join(show)
            .on(show.ID.eq(SHOW_FOLLOW.SHOW_ID))
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ROOT_METADATA_ID.eq(SHOW_FOLLOW.SHOW_ID))
            .join(METADATA)
            .on(isInFile())
            .where(isNewFor(userId, access, now, followsWatched))
            .groupBy(METADATA.ID)
            .orderBy(arrivedAt.desc(), METADATA.PARENT_INDEX.desc(), METADATA.INDEX.desc(), METADATA.ID)
            .limit(MAX_NEW_EPISODES)
            .fetchAsync()
            .await()
            .map { record ->
                NewEpisode(
                    metadataId = record.value1()!!,
                    title = record.value2().orEmpty(),
                    showId = record.value3()!!,
                    showTitle = record.value4().orEmpty(),
                    season = record.value5(),
                    episode = record.value6(),
                    arrivedAt = Instant.fromEpochMilliseconds(record.value7()!!),
                    isNew = record.value7()!! > seenAt,
                )
            }
        return NewEpisodesResponse(episodes, followsWatched)
    }

    /** How many of [find] the user hasn't seen, also when these are more than it returns. */
    suspend fun countUnseen(
        userId: UserId,
        access: ContentAccess,
        now: Instant = Clock.System.now(),
    ): Int {
        val (followsWatched, seenAt) = db.fetchFollowState(userId)
        return db
            .select(countDistinct(METADATA.ID))
            .from(SHOW_FOLLOW)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ROOT_METADATA_ID.eq(SHOW_FOLLOW.SHOW_ID))
            .join(METADATA)
            .on(isInFile())
            .where(isNewFor(userId, access, now, followsWatched), MEDIA_LINK.FIRST_READY_AT.gt(seenAt), arrivedAt().gt(seenAt))
            .awaitSingle()
            .value1()
    }

    private fun isInFile(): Condition =
        METADATA.ID.`in`(
            select(MEDIA_LINK.METADATA_ID).unionAll(
                select(MEDIA_LINK_EPISODE.METADATA_ID).from(MEDIA_LINK_EPISODE).where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(MEDIA_LINK.ID)),
            ),
        )

    private fun isNewFor(
        userId: UserId,
        access: ContentAccess,
        now: Instant,
        followsWatched: Boolean,
    ): Condition =
        SHOW_FOLLOW.USER_ID
            .eq(userId)
            .and(isFollowed(followsWatched))
            // The same as for the first file of the episode below, but it leaves few files to look at.
            .and(MEDIA_LINK.FIRST_READY_AT.gt((now - NEW_EPISODE_AGE).toEpochMilliseconds()))
            .and(MEDIA_LINK.FIRST_READY_AT.gt(SHOW_FOLLOW.SINCE_AT))
            .and(MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS))
            .and(MEDIA_LINK.EXTRA_TYPE.isNull)
            .and(isPresent())
            .and(access.allowsFile())
            .and(typeWithoutIndex().eq(MediaType.TV_EPISODE))
            .and(arrivedAt().gt(SHOW_FOLLOW.SINCE_AT))
            .and(arrivedAt().gt((now - NEW_EPISODE_AGE).toEpochMilliseconds()))
            .and(
                notExists(
                    selectOne()
                        .from(WATCHED_MEDIA)
                        .where(WATCHED_MEDIA.USER_ID.eq(userId), WATCHED_MEDIA.METADATA_ID.eq(METADATA.ID)),
                ),
            )

    /** With its index, SQLite would read all episodes for each new file instead of looking up those in the file. */
    private fun typeWithoutIndex(): Field<MediaType?> = field("+{0}", METADATA.MEDIA_TYPE.dataType, METADATA.MEDIA_TYPE)

    /** When the first file of an episode could be played, as another version of it isn't news. */
    private fun arrivedAt(): Field<Long?> {
        val file = MEDIA_LINK.`as`("episode_file")
        val filesWithMore = select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.METADATA_ID.eq(METADATA.ID))
        return field(
            select(min(file.FIRST_READY_AT))
                .from(file)
                .where(
                    file.METADATA_ID.eq(METADATA.ID).or(file.ID.`in`(filesWithMore)),
                    file.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                    file.EXTRA_TYPE.isNull,
                ),
        )
    }

    /** Until when the user has seen what arrived. Looking at an older list on another device changes nothing. */
    suspend fun markSeen(
        userId: UserId,
        until: Instant,
    ) {
        val seenAt = minOf(until, Clock.System.now()).toEpochMilliseconds()
        db
            .insertInto(NEW_EPISODES_STATE)
            .set(NEW_EPISODES_STATE.USER_ID, userId)
            .set(NEW_EPISODES_STATE.FOLLOWS_WATCHED, true)
            .set(NEW_EPISODES_STATE.SEEN_AT, seenAt)
            .onConflict(NEW_EPISODES_STATE.USER_ID)
            .doUpdate()
            .set(NEW_EPISODES_STATE.SEEN_AT, seenAt)
            .where(NEW_EPISODES_STATE.SEEN_AT.lt(seenAt))
            .awaitFirstOrNull()
    }

    /** Whether shows are followed because an episode was watched. */
    suspend fun setFollowsWatched(
        userId: UserId,
        followsWatched: Boolean,
    ) {
        db
            .insertInto(NEW_EPISODES_STATE)
            .set(NEW_EPISODES_STATE.USER_ID, userId)
            .set(NEW_EPISODES_STATE.FOLLOWS_WATCHED, followsWatched)
            .set(NEW_EPISODES_STATE.SEEN_AT, 0L)
            .onConflict(NEW_EPISODES_STATE.USER_ID)
            .doUpdate()
            .set(NEW_EPISODES_STATE.FOLLOWS_WATCHED, followsWatched)
            .awaitFirstOrNull()
    }

    suspend fun isFollowing(
        userId: UserId,
        showId: MetadataId,
    ): Boolean = db.isFollowing(userId, showId)

    /** @return whether [showId] is a show that the user can see. */
    suspend fun setFollowing(
        userId: UserId,
        showId: MetadataId,
        isFollowing: Boolean,
        access: ContentAccess,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isShow = METADATA.MEDIA_TYPE.eq(MediaType.TV_SHOW)
            if (tx.fetchCountAsync(METADATA, METADATA.ID.eq(showId), isShow, access.allowsTitle()) == 0) {
                return@transactionCoroutine false
            }
            // What arrived while the user didn't follow it isn't new.
            val keepsStart = tx.isFollowing(userId, showId)
            val now = Clock.System.now().toEpochMilliseconds()
            val change = tx
                .insertInto(SHOW_FOLLOW)
                .set(SHOW_FOLLOW.USER_ID, userId)
                .set(SHOW_FOLLOW.SHOW_ID, showId)
                .set(SHOW_FOLLOW.IS_FOLLOWING, isFollowing)
                .set(SHOW_FOLLOW.SINCE_AT, now)
                .onConflict(SHOW_FOLLOW.USER_ID, SHOW_FOLLOW.SHOW_ID)
                .doUpdate()
                .set(SHOW_FOLLOW.IS_FOLLOWING, isFollowing)
            (if (keepsStart) change else change.set(SHOW_FOLLOW.SINCE_AT, now)).awaitFirstOrNull()
            true
        }

    private suspend fun DSLContext.isFollowing(
        userId: UserId,
        showId: MetadataId,
    ): Boolean =
        fetchCountAsync(
            SHOW_FOLLOW,
            SHOW_FOLLOW.USER_ID.eq(userId),
            SHOW_FOLLOW.SHOW_ID.eq(showId),
            isFollowed(fetchFollowState(userId).first),
        ) > 0
}

/** Restricts a query of [SHOW_FOLLOW] to the shows that are followed. */
internal fun isFollowed(followsWatched: Boolean): Condition {
    val isChosen = SHOW_FOLLOW.IS_FOLLOWING.isTrue
    return if (followsWatched) isChosen.or(SHOW_FOLLOW.IS_FOLLOWING.isNull) else isChosen
}

/** Whether watched shows are followed, and until when the user has seen what arrived. */
internal suspend fun DSLContext.fetchFollowState(userId: UserId): Pair<Boolean, Long> =
    selectFrom(NEW_EPISODES_STATE)
        .where(NEW_EPISODES_STATE.USER_ID.eq(userId))
        .awaitFirstOrNull()
        ?.let { it.followsWatched to it.seenAt }
        ?: (true to 0L)
