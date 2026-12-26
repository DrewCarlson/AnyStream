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
import anystream.models.api.MINUTES_PER_DAY
import anystream.models.api.ViewingDay
import anystream.models.api.timeOfDayLabel
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Whether a profile can watch at a moment of one day. */
internal class ViewingAllowance(
    private val limits: ViewingDay,
    date: LocalDate,
    zone: TimeZone,
    private val viewed: ViewedDay,
    private val now: Instant,
) {
    private val nextDay = date.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone)
    private val opensAt = date.atTime(limits.fromMinute / 60, limits.fromMinute % 60).toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)

    private val usuallyClosesAt = if (limits.untilMinute == MINUTES_PER_DAY) {
        nextDay
    } else {
        date.atTime(limits.untilMinute / 60, limits.untilMinute % 60).toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
    }

    /** Null outside of the hours in which watching is allowed. */
    private val closesAt: Instant? = run {
        val extended = viewed.openUntil?.takeIf { now < it }
        val isUsuallyOpen = now < usuallyClosesAt && opensAt <= (extended ?: now)
        if (isUsuallyOpen) maxOf(usuallyClosesAt, extended ?: usuallyClosesAt) else extended
    }

    private val watchingTimeLeft: Duration? = limits.maxMinutes?.let { it.minutes + viewed.extra - viewed.watched }

    /** Zero when watching isn't allowed now, null for no limit. */
    val left: Duration? =
        if (closesAt == null) {
            ZERO
        } else {
            // The next day has its own hours.
            listOfNotNull(watchingTimeLeft, closesAt.takeIf { it < nextDay }?.minus(now)).minOrNull()?.coerceAtLeast(ZERO)
        }

    /** Why watching isn't allowed now. It has to fit into the reason of a closed socket, which has 123 bytes. */
    val message: String?
        get() = when {
            left != ZERO -> null
            closesAt == null && now < opensAt -> "It's too early to watch. Come back at ${timeOfDayLabel(limits.fromMinute)}."
            closesAt == null -> "It's too late to watch today. Come back tomorrow."
            limits.maxMinutes == 0 -> "You don't have any watch time today. Come back tomorrow."
            else -> "Your watch time for today is up. Come back tomorrow."
        }

    /** The day after which [extra] more can be watched than now, also outside of the usual hours. */
    fun extend(extra: Duration): ViewedDay {
        val newLeft = (left ?: return viewed) + extra
        val newEnd = minOf(now + newLeft, nextDay)
        return viewed.copy(
            extra = limits.maxMinutes?.let { maxOf(viewed.extra, viewed.watched + newLeft - it.minutes) } ?: viewed.extra,
            openUntil = if (closesAt == null || closesAt < newEnd) newEnd else viewed.openUntil,
        )
    }
}
