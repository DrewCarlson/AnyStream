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
package anystream.presentation.server

import anystream.models.AvailabilityBasis
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.StartObstacle
import anystream.models.SuggestReason
import anystream.models.WantedState
import anystream.models.api.LeftOutItem
import anystream.models.api.WantedStatus
import anystream.presentation.account.count
import anystream.presentation.downloads.formatBytes
import anystream.presentation.settings.things.currentZone
import anystream.presentation.statistics.MONTH_NAMES
import anystream.presentation.statistics.toClock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

/** The filter for all titles with this state, null for those that need nothing. */
val WantedState.filterLabel: String?
    get() = when (this) {
        WantedState.MISSING -> "Missing"

        WantedState.SUGGESTED -> "Suggested"

        WantedState.WAITING -> "Waiting"

        WantedState.NOT_RELEASED -> "Not released"

        WantedState.NO_DATE -> "No date"

        WantedState.UPGRADE_POSSIBLE -> "Better file possible"

        WantedState.FILE_GONE -> "File deleted"

        WantedState.FILE_UNCLEAR -> "File unclear"

        WantedState.MANAGED_ELSEWHERE -> "Managed elsewhere"

        WantedState.NOT_MONITORED,
        WantedState.DOWNLOADING,
        WantedState.NEEDS_ATTENTION,
        WantedState.COMPLETE,
        -> null
    }

/**
 * How far the server is with a movie, the most important first.
 *
 * @param managedBy the program that takes care of it.
 */
fun WantedStatus.details(
    managedBy: String? = null,
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): List<String> =
    when (state) {
        WantedState.NOT_MONITORED -> {
            listOf("Not monitored")
        }

        WantedState.MANAGED_ELSEWHERE -> {
            listOf("${managedBy ?: "Another program"} takes care of this movie")
        }

        WantedState.DOWNLOADING -> {
            listOf("Downloading")
        }

        WantedState.NEEDS_ATTENTION -> {
            listOf("The download needs attention")
        }

        WantedState.FILE_GONE -> {
            listOf("The file was deleted")
        }

        WantedState.FILE_UNCLEAR -> {
            listOf("It isn't clear which file belongs to the movie")
        }

        WantedState.SUGGESTED -> {
            listOfNotNull(state?.filterLabel, suggestionText ?: "A release was found", suggestsBecause?.text)
        }

        WantedState.WAITING if topReason == RefusalReason.UNKNOWN_FILE -> {
            listOf("Its folder has a video that isn't in your library yet", "Scan the library")
        }

        WantedState.WAITING -> {
            val quality = suggestion?.quality?.substringBefore(' ')
            listOfNotNull(
                if (quality == null) "A release was found" else "$quality found",
                when (val end = waitsUntil?.takeIf { it > now }) {
                    null -> "Waiting to be downloaded"
                    else -> "Waiting for a better release until ${end.toUntilText(now, zone)}"
                },
            )
        }

        WantedState.COMPLETE -> {
            listOfNotNull(
                "In your library",
                when {
                    keepsFile -> "This file is kept"
                    isSourceUnknown -> "Isn't replaced, as its quality isn't known"
                    else -> null
                },
            )
        }

        WantedState.UPGRADE_POSSIBLE -> {
            val qualities = presentQuality?.let { now ->
                listOfNotNull("$now at the moment", targetQuality?.takeIf { it != now }?.let { "wanted is $it" }).joinToString()
            }
            listOfNotNull("Better file possible", qualities) + searchText(now, zone)
        }

        WantedState.NO_DATE, WantedState.NOT_RELEASED -> {
            listOfNotNull(
                availabilityText(now, zone),
                "A release appeared before the expected date".takeIf { earlyReleaseAt != null },
            )
        }

        WantedState.MISSING -> {
            listOf("Not found yet") + searchText(now, zone)
        }

        null -> {
            emptyList()
        }
    }

/** Like "1080p WEB-DL, 6.2 GB". */
val WantedStatus.suggestionText: String?
    get() = suggestion?.let { found ->
        listOfNotNull(found.quality, found.sizeBytes?.let(::formatBytes)).joinToString().ifEmpty { null }
    }

/** Like "Expected March 12". */
fun WantedStatus.availabilityText(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): String {
    val date = availableAt?.toLocalDateTime(zone)?.date ?: return "No release date yet"
    val today = now.toLocalDateTime(zone).date
    // Not everybody gets to know how sure it is.
    if (basis != null && basis != AvailabilityBasis.ESTIMATED) return "Expected ${date.toMonthDay(today)}"
    val year = " ${date.year}".takeIf { date.year != today.year }.orEmpty()
    return "Expected around ${MONTH_NAMES[date.month.number - 1]}$year"
}

private fun WantedStatus.searchText(
    now: Instant,
    zone: TimeZone,
): List<String> {
    val next = nextSearchAt?.takeUnless { obstacle in STOPS_SEARCHES }
    return listOfNotNull(
        next?.let { if (it <= now) "Next search soon" else "Next search ${it.toNextText(now, zone)}" },
        if (isUnanswered) {
            "The sites couldn't be reached"
        } else if (seenCount > 0) {
            listOfNotNull("${count(seenCount.toLong(), "release")} seen", topReason?.mostText.takeIf { seenCount > 1 }).joinToString()
        } else {
            "No releases seen".takeIf { lastSearchAt != null }
        },
    )
}

/** Then a time would be wrong. The page says what it is. */
private val STOPS_SEARCHES = setOf(StartObstacle.OFF, StartObstacle.PAUSED, StartObstacle.STOPPED, StartObstacle.CLOCK_WRONG)

private val SuggestReason.text: String
    get() = when (this) {
        SuggestReason.EXISTING -> "Was missing when \u201cOnly from now on\u201d was chosen"
        SuggestReason.CANCELLED -> "Its automatic download was removed"
        SuggestReason.TOO_MANY_ATTEMPTS -> "Several downloads couldn't be used"
    }

/** What most of the releases have in common, null for what doesn't fit into this sentence. */
private val RefusalReason.mostText: String?
    get() = when (this) {
        RefusalReason.TOO_SMALL -> "most are too small"
        RefusalReason.TOO_LARGE -> "most are too large"
        RefusalReason.QUALITY_NOT_WANTED -> "most have another quality"
        RefusalReason.QUALITY_UNKNOWN -> "most don't name their quality"
        RefusalReason.OTHER_LANGUAGE -> "most have another language"
        RefusalReason.OTHER_TITLE, RefusalReason.OTHER_YEAR, RefusalReason.UNCERTAIN_TITLE -> "most are for another movie"
        RefusalReason.TOO_FEW_SEEDERS -> "most have too few seeders"
        RefusalReason.BLOCKED -> "most are blocked"
        RefusalReason.FILE_AS_GOOD -> "most aren't better than the file"
        RefusalReason.BURNED_IN_SUBTITLES -> "most have burned-in subtitles"
        RefusalReason.PUBLISHED_TOO_EARLY -> "most appeared too early"
        else -> null
    }

/** Why a movie isn't searched. */
val LeftOutItem.text: String
    get() = when (val date = availableAt.takeIf { reason == RefusalReason.NOT_AVAILABLE_YET }) {
        null -> Refusal(reason).text
        else -> WantedStatus(state = null, availableAt = date, basis = basis).availabilityText()
    }

/** Like "at 18:00", "tomorrow at 6:00" or "March 12". */
internal fun Instant.toNextText(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): String {
    val today = now.toLocalDateTime(zone).date
    return when (val date = toLocalDateTime(zone).date) {
        today -> "at ${toShortClock(zone)}"
        today.plus(1, DateTimeUnit.DAY) -> "tomorrow at ${toShortClock(zone)}"
        else -> date.toMonthDay(today)
    }
}

/** Like [toNextText], after "until". */
internal fun Instant.toUntilText(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): String = toNextText(now, zone).removePrefix("at ")

private fun Instant.toShortClock(zone: TimeZone): String = toClock(zone).removePrefix("0")

private fun LocalDate.toMonthDay(today: LocalDate): String =
    "${MONTH_NAMES[month.number - 1]} $day" + if (year != today.year) ", $year" else ""
