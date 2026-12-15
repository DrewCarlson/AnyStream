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
import anystream.db.tables.references.SHOW_FOLLOW
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.UpcomingEpisode
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.max
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import kotlin.time.Clock
import kotlin.time.Instant

private const val MAX_UPCOMING_EPISODES = 500

/** Episodes that are known before there is a file of them. Specials are left out. */
@SingleIn(ServerScope::class)
@Inject
class UpcomingEpisodesDao(
    private val db: DSLContext,
) {
    /** Of the shows that [userId] follows, from yesterday until [days] ahead. The next one is first. */
    suspend fun find(
        userId: UserId,
        access: ContentAccess,
        days: Int,
        now: Instant = Clock.System.now(),
    ): List<UpcomingEpisode> {
        val (followsWatched) = db.fetchFollowState(userId)
        val show = METADATA.`as`("show")
        val other = METADATA.`as`("season_episode")
        val lastOfSeason = field(
            select(max(other.INDEX))
                .from(other)
                .where(other.PARENT_ID.eq(METADATA.PARENT_ID), other.MEDIA_TYPE.eq(MediaType.TV_EPISODE)),
        )
        val today = now.toUtcDate()
        val end = today.plus(DatePeriod(days = days + 1))
        return db
            .select(
                METADATA.ID,
                METADATA.TITLE,
                show.ID,
                show.TITLE,
                METADATA.PARENT_INDEX,
                METADATA.INDEX,
                METADATA.FIRST_AVAILABLE_AT,
                lastOfSeason,
            ).from(SHOW_FOLLOW)
            .join(show)
            .on(show.ID.eq(SHOW_FOLLOW.SHOW_ID))
            .join(METADATA)
            .on(METADATA.ROOT_ID.eq(SHOW_FOLLOW.SHOW_ID))
            .where(
                SHOW_FOLLOW.USER_ID.eq(userId),
                isFollowed(followsWatched),
                // It can still be yesterday where the user is.
                isUpcoming(access, from = today.minus(DatePeriod(days = 1))),
                METADATA.FIRST_AVAILABLE_AT.lt(end.atStartOfDayIn(TimeZone.UTC)),
            ).orderBy(METADATA.FIRST_AVAILABLE_AT, show.TITLE, METADATA.PARENT_INDEX, METADATA.INDEX, METADATA.ID)
            .limit(MAX_UPCOMING_EPISODES)
            .fetchAsync()
            .await()
            .map { record ->
                val number = record.value6()
                UpcomingEpisode(
                    metadataId = record.value1()!!,
                    title = record.value2().orEmpty(),
                    showId = record.value3()!!,
                    showTitle = record.value4().orEmpty(),
                    season = record.value5(),
                    episode = number,
                    airDate = record.value7()!!.toUtcDate(),
                    isSeasonStart = number == 1,
                    isSeasonEnd = number != null && number > 1 && number == record.value8(),
                )
            }
    }

    /** When the next episode of [showId] airs, whether it is followed or not. */
    suspend fun findNextAirDate(
        showId: MetadataId,
        access: ContentAccess,
        now: Instant = Clock.System.now(),
    ): LocalDate? =
        db
            .select(METADATA.FIRST_AVAILABLE_AT)
            .from(METADATA)
            .where(METADATA.ROOT_ID.eq(showId), isUpcoming(access, from = now.toUtcDate()))
            .orderBy(METADATA.FIRST_AVAILABLE_AT)
            .limit(1)
            .awaitFirstOrNull()
            ?.value1()
            ?.toUtcDate()

    private fun isUpcoming(
        access: ContentAccess,
        from: LocalDate,
    ): Condition {
        val filesWithMore = select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.METADATA_ID.eq(METADATA.ID))
        val file = selectOne()
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.METADATA_ID.eq(METADATA.ID).or(MEDIA_LINK.ID.`in`(filesWithMore)),
                isPlayable(access, libraryId = null),
            )
        return METADATA.MEDIA_TYPE
            .eq(MediaType.TV_EPISODE)
            .and(METADATA.PARENT_INDEX.gt(0))
            .and(METADATA.FIRST_AVAILABLE_AT.ge(from.atStartOfDayIn(TimeZone.UTC)))
            .and(access.allowsTitle())
            .and(notExists(file))
    }
}

/** Dates are stored as the start of the day in UTC. */
private fun Instant.toUtcDate(): LocalDate = toLocalDateTime(TimeZone.UTC).date
