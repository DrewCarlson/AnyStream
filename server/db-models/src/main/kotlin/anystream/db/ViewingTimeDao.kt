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

import anystream.db.tables.references.OFFLINE_PLAYBACK
import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.db.tables.references.USER
import anystream.db.tables.references.VIEWING_LIMIT
import anystream.db.tables.references.VIEWING_TIME
import anystream.di.ServerScope
import anystream.models.UserId
import anystream.models.api.ViewingLimits
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.LocalDate
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/** How much a user watched on one day, and what was added to their limits for it. */
data class ViewedDay(
    val watched: Duration = ZERO,
    val extra: Duration = ZERO,
    /** Watching is allowed until then, also outside of the usual hours. */
    val openUntil: Instant? = null,
)

@SingleIn(ServerScope::class)
@Inject
class ViewingTimeDao(
    private val db: DSLContext,
) {
    /** Null for users who aren't managed by another one, as they have no limits. */
    suspend fun findLimits(userId: UserId): ViewingLimits? {
        val record = db
            .select(USER.ID, VIEWING_LIMIT.LIMITS)
            .from(USER)
            .leftJoin(VIEWING_LIMIT)
            .on(VIEWING_LIMIT.USER_ID.eq(USER.ID))
            .where(USER.ID.eq(userId), USER.HOUSEHOLD_ID.isNotNull)
            .awaitFirstOrNull() ?: return null
        return record.value2() ?: ViewingLimits()
    }

    suspend fun saveLimits(
        userId: UserId,
        limits: ViewingLimits,
    ) {
        db
            .insertInto(VIEWING_LIMIT)
            .set(VIEWING_LIMIT.USER_ID, userId)
            .set(VIEWING_LIMIT.LIMITS, limits)
            .onConflict(VIEWING_LIMIT.USER_ID)
            .doUpdate()
            .set(VIEWING_LIMIT.LIMITS, limits)
            .awaitFirstOrNull()
    }

    /** @param start of the day, to add what was played offline since. */
    suspend fun findDay(
        userId: UserId,
        day: LocalDate,
        start: Instant,
    ): ViewedDay {
        val offline = findOffline(userId, start)
        val record = db
            .selectFrom(VIEWING_TIME)
            .where(VIEWING_TIME.USER_ID.eq(userId), VIEWING_TIME.DAY.eq(day.toString()))
            .awaitFirstOrNull() ?: return ViewedDay(offline)
        val watched = checkNotNull(record[VIEWING_TIME.WATCHED_MS]).milliseconds
        return ViewedDay(
            watched = watched + offline,
            extra = checkNotNull(record[VIEWING_TIME.EXTRA_MS]).milliseconds,
            openUntil = record[VIEWING_TIME.OPEN_UNTIL_AT],
        )
    }

    private suspend fun findOffline(
        userId: UserId,
        since: Instant,
    ): Duration =
        db
            .select(PLAYBACK_HISTORY.WATCHED_MS, OFFLINE_PLAYBACK.STARTED_AT, OFFLINE_PLAYBACK.UPDATED_AT)
            .from(OFFLINE_PLAYBACK)
            .leftJoin(PLAYBACK_HISTORY)
            .on(PLAYBACK_HISTORY.ID.eq(OFFLINE_PLAYBACK.HISTORY_ID))
            .where(
                OFFLINE_PLAYBACK.USER_ID.eq(userId),
                OFFLINE_PLAYBACK.HISTORY_ID.isNotNull,
                coalesce(PLAYBACK_HISTORY.STARTED_AT, OFFLINE_PLAYBACK.STARTED_AT).ge(since),
            ).fetchAsync()
            .await()
            .fold(ZERO) { total, (watched, startedAt, updatedAt) ->
                // Users can delete their history, which must not give them more time.
                total + (watched?.milliseconds ?: (updatedAt!! - startedAt!!).coerceAtLeast(ZERO))
            }

    suspend fun addWatched(
        userId: UserId,
        day: LocalDate,
        watched: Duration,
    ) {
        val time = watched.inWholeMilliseconds
        db
            .insertInto(VIEWING_TIME)
            .set(VIEWING_TIME.USER_ID, userId)
            .set(VIEWING_TIME.DAY, day.toString())
            .set(VIEWING_TIME.WATCHED_MS, time)
            .onConflict(VIEWING_TIME.USER_ID, VIEWING_TIME.DAY)
            .doUpdate()
            .set(VIEWING_TIME.WATCHED_MS, VIEWING_TIME.WATCHED_MS.plus(time))
            .awaitFirstOrNull()
    }

    suspend fun saveExtra(
        userId: UserId,
        day: LocalDate,
        extra: Duration,
        openUntil: Instant?,
    ) {
        db
            .insertInto(VIEWING_TIME)
            .set(VIEWING_TIME.USER_ID, userId)
            .set(VIEWING_TIME.DAY, day.toString())
            .set(VIEWING_TIME.EXTRA_MS, extra.inWholeMilliseconds)
            .set(VIEWING_TIME.OPEN_UNTIL_AT, openUntil)
            .onConflict(VIEWING_TIME.USER_ID, VIEWING_TIME.DAY)
            .doUpdate()
            .set(VIEWING_TIME.EXTRA_MS, extra.inWholeMilliseconds)
            .set(VIEWING_TIME.OPEN_UNTIL_AT, openUntil)
            .awaitFirstOrNull()
    }
}
