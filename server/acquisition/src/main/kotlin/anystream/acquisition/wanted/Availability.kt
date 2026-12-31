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
package anystream.acquisition.wanted

import anystream.models.AvailabilityBasis
import anystream.models.ReleaseDateType
import anystream.models.TitleAvailability
import anystream.models.TitleReleaseDateRow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val FIRST_YEAR = 1888
private const val YEARS_AHEAD = 10

private val HOME_TYPES = setOf(ReleaseDateType.DIGITAL, ReleaseDateType.DISC, ReleaseDateType.TV)
private val PUBLIC_TYPES = setOf(ReleaseDateType.PREMIERE, ReleaseDateType.CINEMA)

/** A home release that is even earlier than that is wrong, or belongs to another movie. */
private val HOME_BEFORE_PUBLIC = 14.days
private val HOME_AFTER_CINEMA = 90.days
private val HOME_AFTER_FIRST_DATE = 365.days

/** From when on releases of a movie or episode are looked for. */
data class Availability(
    /** Null without any date. */
    val at: Instant?,
    val basis: AvailabilityBasis,
    /** With [AvailabilityBasis.ANY_TIME], when it's expected to be out. */
    val release: Availability? = null,
) {
    companion object {
        /**
         * @param rule null for the usual one.
         * @param year only used without [dates], then its last day counts.
         * @param addedAt from when on a movie counts as available that is searched at any time.
         */
        fun find(
            rule: TitleAvailability?,
            dates: Collection<TitleReleaseDateRow>,
            year: Int?,
            addedAt: Instant,
            now: Instant,
        ): Availability {
            val possibleYears = findPossibleYears(now)
            val valid = dates.filterPossible(now)
            val cinema = valid.findFirst(setOf(ReleaseDateType.CINEMA))
            if (rule == TitleAvailability.CINEMA && cinema != null) return Availability(cinema, AvailabilityBasis.CINEMA)

            val release = findRelease(valid, year?.takeIf { it in possibleYears })
            if (rule != TitleAvailability.ANY_TIME) return release
            // Old movies stay old ones.
            return Availability(minOf(release.at ?: addedAt, addedAt), AvailabilityBasis.ANY_TIME, release)
        }

        /**
         * From when on uploads of a movie aren't only copies from a cinema anymore, null without any date. Of an old movie, often only
         * the date of a later edition is known, which says nothing about the ones before.
         */
        fun findHomeStart(
            dates: Collection<TitleReleaseDateRow>,
            year: Int?,
            now: Instant,
        ): Instant? {
            val home = find(rule = null, dates, year, now, now).at ?: return null
            val possible = dates.filterPossible(now)
            val lastDayOfYear = year?.takeIf { it in findPossibleYears(now) }?.let { LocalDate(it, 12, 31).toInstant() }
            // One that was only at a festival first isn't at home a year later.
            val first = possible.findFirst(setOf(ReleaseDateType.CINEMA))
                ?: listOfNotNull(possible.findFirst(ReleaseDateType.entries.toSet()), lastDayOfYear).minOrNull()
            // The day begins earlier in some countries.
            return minOf(home, first?.plus(HOME_AFTER_FIRST_DATE) ?: home) - 1.days
        }

        private fun findPossibleYears(now: Instant): IntRange = FIRST_YEAR..now.toLocalDateTime(TimeZone.UTC).year + YEARS_AHEAD

        private fun Collection<TitleReleaseDateRow>.filterPossible(now: Instant): List<TitleReleaseDateRow> {
            val years = findPossibleYears(now)
            val lastDay = now + (YEARS_AHEAD * 365).days
            return filter { it.date.year in years && it.date.toInstant() <= lastDay }
        }

        /** An episode counts from the start of the day on which it airs, in UTC. */
        fun ofEpisode(airsAt: Instant?): Availability =
            if (airsAt == null) {
                Availability(null, AvailabilityBasis.NO_DATE)
            } else {
                Availability(airsAt.toStartOfDay(), AvailabilityBasis.AIR_DATE)
            }

        private fun findRelease(
            dates: List<TitleReleaseDateRow>,
            year: Int?,
        ): Availability {
            val public = dates.findFirst(PUBLIC_TYPES)
            val home = dates
                .filter { public == null || it.date.toInstant() >= public - HOME_BEFORE_PUBLIC }
                .findFirst(HOME_TYPES)
            if (home != null) return Availability(home, AvailabilityBasis.HOME_RELEASE)
            val estimated = dates.findFirst(setOf(ReleaseDateType.CINEMA))?.let { it + HOME_AFTER_CINEMA }
                ?: findFirstDate(dates, year)?.let { it + HOME_AFTER_FIRST_DATE }
                ?: return Availability(null, AvailabilityBasis.NO_DATE)
            return Availability(estimated, AvailabilityBasis.ESTIMATED)
        }

        private fun findFirstDate(
            dates: List<TitleReleaseDateRow>,
            year: Int?,
        ): Instant? = dates.findFirst(ReleaseDateType.entries.toSet()) ?: year?.let { LocalDate(it, 12, 31).toInstant() }

        private fun List<TitleReleaseDateRow>.findFirst(types: Set<ReleaseDateType>): Instant? =
            filter { it.type in types }.minOfOrNull { it.date.toInstant() }

        private fun LocalDate.toInstant(): Instant = atStartOfDayIn(TimeZone.UTC)
    }
}
