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
package anystream.service.stream.viewing

import anystream.db.ViewedDay
import anystream.db.ViewingTimeDao
import anystream.di.ServerScope
import anystream.models.UserId
import anystream.models.api.ViewingLimits
import anystream.models.api.ViewingTime
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.toLocalDateTime
import kotlin.math.ceil
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** What a user can watch now. */
class ViewingState(
    val limits: ViewingLimits,
    val timeZone: String,
    val watched: Duration,
    /** Zero when they can't watch, null for no limit. */
    val left: Duration?,
    /** Tells the user why they can't watch, null when they can. */
    val message: String?,
) {
    /** A begun minute counts as a whole one, so that zero is only told at the end. */
    val minutesLeft: Int? get() = left?.let { ceil(it / 1.minutes).toInt() }

    fun toViewingTime() = ViewingTime(limits, timeZone, watched.inWholeMinutes.toInt(), minutesLeft)
}

/** How long and when managed profiles watch movies and episodes. */
@SingleIn(ServerScope::class)
class ViewingTimes(
    private val dao: ViewingTimeDao,
    private val clock: Clock,
) {
    @Inject
    constructor(dao: ViewingTimeDao) : this(dao, Clock.System)

    /** What is added for today depends on what was added before. */
    private val extensions = Mutex()

    private inner class Today(
        val userId: UserId,
        val limits: ViewingLimits,
    ) {
        val zone: TimeZone = limits.timeZone?.let { TimeZoneContext.System.getOrNull(it) } ?: TimeZoneContext.System.currentTimeZone()
        val now = clock.now()
        val date = now.toLocalDateTime(zone).date

        suspend fun findViewed(): ViewedDay = dao.findDay(userId, date, date.atStartOfDayIn(zone))

        fun allow(viewed: ViewedDay) = ViewingAllowance(limits.days[date.dayOfWeek.isoDayNumber - 1], date, zone, viewed, now)

        suspend fun findState(): ViewingState {
            val viewed = findViewed()
            val allowance = allow(viewed)
            return ViewingState(limits, zone.id, viewed.watched, allowance.left, allowance.message)
        }
    }

    private suspend fun findToday(userId: UserId): Today? = dao.findLimits(userId)?.let { Today(userId, it) }

    /** Null for users who aren't managed by another one, as they have no limits. */
    suspend fun find(userId: UserId): ViewingState? = findToday(userId)?.findState()

    /** Like [find], after the user has watched for some more time. */
    suspend fun addWatched(
        userId: UserId,
        watched: Duration,
    ): ViewingState? {
        val today = findToday(userId) ?: return null
        dao.addWatched(userId, today.date, watched)
        return today.findState()
    }

    /** Let a profile watch [extra] longer today than it could now, also outside of its hours. */
    suspend fun extend(
        userId: UserId,
        extra: Duration,
    ): ViewingState? =
        extensions.withLock {
            val today = findToday(userId) ?: return@withLock null
            val viewed = today.findViewed()
            val extended = today.allow(viewed).extend(extra)
            if (extended != viewed) dao.saveExtra(userId, today.date, extended.extra, extended.openUntil)
            today.findState()
        }

    suspend fun saveLimits(
        userId: UserId,
        limits: ViewingLimits,
    ) = dao.saveLimits(userId, limits)
}
