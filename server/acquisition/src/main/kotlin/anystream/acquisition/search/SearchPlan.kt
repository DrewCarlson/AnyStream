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
package anystream.acquisition.search

import anystream.acquisition.decision.ImprovingTime
import anystream.acquisition.wanted.Availability
import anystream.acquisition.wanted.NEW_FOR
import anystream.models.AvailabilityBasis
import anystream.models.WantedFileState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private const val BETTER_FILE_SEARCHES = 6

/** @property others from the last one of the [first] on. */
private class SearchTimes(
    val first: List<Duration>,
    val others: Duration = 30.days,
) {
    fun findNext(
        start: Instant,
        last: Instant?,
    ): Instant {
        if (last == null) return start + first.first()
        first.firstOrNull { start + it > last }?.let { return start + it }
        val end = start + first.last()
        return end + others * ((last - end).inWholeSeconds / others.inWholeSeconds + 1).toInt()
    }
}

private val NEW = SearchTimes(listOf(0.hours, 6.hours, 1.days, 3.days, 7.days, 14.days))
private val OLD = SearchTimes(listOf(0.days, 7.days))

/** It can take hours until an episode has aired everywhere and is released. After two months it isn't new anymore. */
private val NEW_EPISODE = SearchTimes(listOf(6.hours, 30.hours, 2.days, 4.days, 7.days) + (14..56 step 7).map { it.days })

/** After the first search of a show that was added between two of these times. */
private val EPISODE_SEARCH_DISTANCE = 6.hours

/** A show that is turned off and on again isn't searched again at once. */
private val PAUSE_OF_NEW = 1.days
private val PAUSE_OF_OLD = 7.days

/** Nobody knows the day, so it's searched regularly for half a year. */
private val ESTIMATED = SearchTimes((0..180 step 7).map { it.days })
private val WEEKLY = SearchTimes(listOf(0.days), others = 7.days)

/** The newest releases of the sites are read all the time, so these are only for what isn't among them. */
private val BETTER_FILE = SearchTimes(listOf(1.hours, 6.hours, 1.days, 3.days, 7.days, 14.days, 21.days))

/** When a movie or episode is searched by itself. The newest releases of the sites find it between these times. */
object SearchPlan {
    /**
     * The first time after [lastSearchAt], also when that is over. So there is only one search after the server was off.
     *
     * @param importedAt when the server imported the present file, null for one from elsewhere.
     * @param improvingTime of the present file, null for a profile without a policy.
     * @return null when it isn't searched.
     */
    fun findNext(
        availability: Availability,
        monitoredAt: Instant,
        fileState: WantedFileState,
        importedAt: Instant?,
        lastSearchAt: Instant?,
        improvingTime: ImprovingTime? = null,
    ): Instant? =
        when (fileState) {
            WantedFileState.NONE -> findNextOfMissing(availability, monitoredAt, lastSearchAt)

            WantedFileState.BELOW_TARGET -> importedAt?.let {
                if (improvingTime == null) {
                    findNextForBetterFile(it, monitoredAt, lastSearchAt)
                } else {
                    improvingTime.findNext(monitoredAt, lastSearchAt)
                }
            }

            else -> null
        }

    private fun findNextOfMissing(
        availability: Availability,
        monitoredAt: Instant,
        last: Instant?,
    ): Instant? {
        val availableAt = availability.at ?: return null
        val start = maxOf(availableAt, monitoredAt)
        if (availability.basis == AvailabilityBasis.AIR_DATE) return findNextOfEpisode(availableAt, start, last)
        val release = availability.release
        if (release != null) {
            val releasedAt = release.at ?: return WEEKLY.findNext(start, last)
            if (releasedAt > start) {
                val early = WEEKLY.findNext(start, last)
                return if (early < releasedAt) early else findNextOfMissing(release, monitoredAt, last)
            }
            return findNextOfMissing(release, monitoredAt, last)
        }
        return when {
            start - availableAt > NEW_FOR -> OLD
            availability.basis == AvailabilityBasis.ESTIMATED -> ESTIMATED
            else -> NEW
        }.findNext(start, last)
    }

    private fun findNextOfEpisode(
        airsAt: Instant,
        start: Instant,
        last: Instant?,
    ): Instant {
        val isOld = start - airsAt > NEW_FOR
        if (isOld) return if (last == null || last >= start) OLD.findNext(start, last) else maxOf(start, last + PAUSE_OF_OLD)
        return when {
            // One that has aired days before is there already.
            last == null -> maxOf(NEW_EPISODE.findNext(airsAt, null), start)

            last >= start -> NEW_EPISODE.findNext(airsAt, last + EPISODE_SEARCH_DISTANCE)

            else -> maxOf(NEW_EPISODE.findNext(airsAt, null), start, last + PAUSE_OF_NEW)
        }
    }

    /** For a policy, which looks for what the file lacks only for some time. */
    private fun ImprovingTime.findNext(
        monitoredAt: Instant,
        last: Instant?,
    ): Instant? {
        val next = BETTER_FILE.findNext(start, if (last == null) monitoredAt else maxOf(last, monitoredAt))
        val earliest = maxOf(start, last ?: start) + distance
        return maxOf(next, earliest).takeIf { it < end }
    }

    /** Not for times before it was monitored, so that turning it on doesn't search for every movie of the library. */
    private fun findNextForBetterFile(
        importedAt: Instant,
        monitoredAt: Instant,
        last: Instant?,
    ): Instant? {
        val after = if (last == null) monitoredAt else maxOf(last, monitoredAt)
        return (1..BETTER_FILE_SEARCHES).map { importedAt + 30.days * it }.firstOrNull { it > after }
    }
}
