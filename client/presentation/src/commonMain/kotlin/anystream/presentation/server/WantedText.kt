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
import anystream.models.MediaKind
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.StartObstacle
import anystream.models.SuggestReason
import anystream.models.WantedState
import anystream.models.api.LeftOutItem
import anystream.models.api.WantedCount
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

/** The name of the filter for them. */
val MediaKind?.wantedLabel: String
    get() = when (this) {
        null -> "All"
        MediaKind.MOVIE -> "Movies"
        else -> "Shows"
    }

/**
 * How far the server is with a movie or an episode, the most important first.
 *
 * @param managedBy the program that takes care of it.
 * @param kind [MediaKind.TV] for an episode.
 */
fun WantedStatus.details(
    managedBy: String? = null,
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
    kind: MediaKind = MediaKind.MOVIE,
): List<String> =
    when (state) {
        WantedState.NOT_MONITORED -> {
            listOf("Not monitored")
        }

        WantedState.MANAGED_ELSEWHERE -> {
            listOf(managedText(managedBy, kind))
        }

        WantedState.DOWNLOADING -> {
            listOf("Downloading")
        }

        WantedState.NEEDS_ATTENTION -> {
            listOfNotNull("The download needs attention", pausedText)
        }

        WantedState.FILE_GONE -> {
            listOf("The file was deleted")
        }

        WantedState.FILE_UNCLEAR -> {
            listOf("It isn't clear which file belongs to the ${if (kind == MediaKind.MOVIE) "movie" else "episode"}")
        }

        WantedState.SUGGESTED -> {
            listOfNotNull(
                state?.filterLabel,
                suggestionText ?: "A release was found",
                suggestion?.episodeCount?.takeIf { it > 1 }?.let { "$it episodes" },
                if (suggestsBecause == null && topReason == RefusalReason.UNCERTAIN_EPISODE) OTHER_NUMBERS else suggestsBecause?.text,
                THANKS_NEEDED.takeIf { suggestion?.needsThanks == true },
            )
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
            listOfNotNull("Better file possible", qualities) + searchText(now, zone, kind)
        }

        WantedState.NO_DATE, WantedState.NOT_RELEASED -> {
            listOfNotNull(
                availabilityText(now, zone, kind),
                "A release appeared before the expected date".takeIf { earlyReleaseAt != null },
            )
        }

        WantedState.MISSING -> {
            listOf(missingText) + searchText(now, zone, kind)
        }

        null -> {
            emptyList()
        }
    }

/** Null while the server looks for other releases, or when nothing is wrong. */
val WantedStatus.pausedText: String? get() = SEARCH_PAUSED.takeIf { isSearchPaused }

internal const val SEARCH_PAUSED = "The search is paused until it's fixed"

private val WantedStatus.missingText: String get() = if (wasSearched == false) "Not searched yet" else "Not found yet"

private const val OTHER_NUMBERS = "The seasons are numbered differently, choose the release yourself"

/** @param program null when its name isn't known. */
fun managedText(
    program: String?,
    kind: MediaKind,
): String = "${program ?: "Another program"} takes care of this ${if (kind == MediaKind.MOVIE) "movie" else "show"}"

/**
 * The one thing to say about an episode in the list of its season, null when there is nothing special.
 *
 * @param isSeasonMonitored null when it's different for its episodes.
 */
fun WantedStatus.episodeText(
    hasFile: Boolean,
    isSeasonMonitored: Boolean?,
    now: Instant = Clock.System.now(),
): String? =
    when (state) {
        // The page of the show says it.
        WantedState.MANAGED_ELSEWHERE, null -> null

        WantedState.NOT_MONITORED -> "Not monitored".takeIf { isSeasonMonitored != false }

        WantedState.COMPLETE, WantedState.UPGRADE_POSSIBLE -> null

        WantedState.NOT_RELEASED -> "Not aired yet"

        WantedState.NO_DATE -> "No air date yet".takeUnless { hasFile }

        WantedState.MISSING -> missingText

        WantedState.SUGGESTED -> "Release found"

        else -> details(now = now, kind = MediaKind.TV).firstOrNull()
    }

/**
 * Like "3 episodes missing" and "1 suggested", without what needs nothing.
 *
 * @param isLong whether nothing else tells that these are episodes.
 */
fun List<WantedCount>.episodeTexts(isLong: Boolean = true): List<String> =
    EPISODE_COUNTS
        .mapNotNull { (state, text) -> find { it.state == state && it.count > 0 }?.let { it.count to text } }
        .mapIndexed { index, (number, text) ->
            if (index == 0 && isLong) "${count(number.toLong(), "episode")} $text" else "$number $text"
        }

private val EPISODE_COUNTS = listOf(
    WantedState.MISSING to "missing",
    WantedState.SUGGESTED to "suggested",
    WantedState.WAITING to "waiting",
    WantedState.DOWNLOADING to "downloading",
    WantedState.NEEDS_ATTENTION to "with a problem",
    WantedState.FILE_UNCLEAR to "with an unclear file",
    WantedState.FILE_GONE to "deleted",
    WantedState.UPGRADE_POSSIBLE to "with a better file possible",
    WantedState.NO_DATE to "without a date",
    WantedState.NOT_RELEASED to "not aired yet",
)

/** Like "1080p WEB-DL, 6.2 GB". */
val WantedStatus.suggestionText: String?
    get() = suggestion?.let { found ->
        listOfNotNull(found.quality, found.sizeBytes?.let(::formatBytes)).joinToString().ifEmpty { null }
    }

/** Like "Expected March 12", or "Airs March 12" for an episode. */
fun WantedStatus.availabilityText(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
    kind: MediaKind = MediaKind.MOVIE,
): String {
    if (basis == AvailabilityBasis.AIR_DATE || kind == MediaKind.TV) {
        // It's the start of the day in UTC, so in the west it would be the day before.
        val day = availableAt?.toLocalDateTime(TimeZone.UTC)?.date ?: return "No air date yet"
        return "Airs ${day.toMonthDay(now.toLocalDateTime(zone).date)}"
    }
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
    kind: MediaKind,
): List<String> {
    val next = nextSearchAt?.takeUnless { obstacle in STOPS_SEARCHES }
    return listOfNotNull(
        next?.let { if (it <= now) "Next search soon" else "Next search ${it.toNextText(now, zone)}" },
        if (isUnanswered) {
            "The sites couldn't be reached"
        } else if (seenCount > 0) {
            listOfNotNull("${count(seenCount.toLong(), "release")} seen", topReason?.mostText(kind).takeIf { seenCount > 1 }).joinToString()
        } else {
            "No releases seen".takeIf { lastSearchAt != null }
        },
    )
}

/** Then a time would be wrong. The page says what it is. */
private val STOPS_SEARCHES = setOf(StartObstacle.OFF, StartObstacle.PAUSED, StartObstacle.STOPPED, StartObstacle.CLOCK_WRONG)

private val SuggestReason.text: String
    get() = when (this) {
        SuggestReason.EXISTING -> "Was already missing, so it isn't downloaded automatically"
        SuggestReason.CANCELLED -> "Its automatic download was removed"
        SuggestReason.TOO_MANY_ATTEMPTS -> "Several downloads couldn't be used"
        SuggestReason.ADDED_LATER -> "Was added to the show later"
        SuggestReason.RENUMBERED -> "The episodes of this season were numbered again"
        SuggestReason.DELETED -> "Was deleted, so it isn't downloaded automatically"
    }

/** What most of the releases have in common, null for what doesn't fit into this sentence. */
internal fun RefusalReason.mostText(kind: MediaKind): String? {
    val title = if (kind == MediaKind.MOVIE) "movie" else "show"
    return when (this) {
        RefusalReason.TOO_SMALL -> "most are too small"
        RefusalReason.TOO_LARGE -> "most are too large"
        RefusalReason.QUALITY_NOT_WANTED -> "most have another quality"
        RefusalReason.QUALITY_UNKNOWN -> "most don't name their quality"
        RefusalReason.OTHER_LANGUAGE -> "most have another language"
        RefusalReason.OTHER_TITLE, RefusalReason.OTHER_YEAR, RefusalReason.UNCERTAIN_TITLE -> "most are for another $title"
        RefusalReason.OTHER_EPISODE -> "most have other episodes"
        RefusalReason.UNCERTAIN_EPISODE -> "most have unclear episode numbers"
        RefusalReason.SEASON_NOT_OVER -> "the season isn't over yet"
        RefusalReason.TOO_FEW_SEEDERS -> "most have too few seeders"
        RefusalReason.BLOCKED -> "most are blocked"
        RefusalReason.FILE_AS_GOOD -> "most aren't better than the file"
        RefusalReason.BURNED_IN_SUBTITLES -> "most have burned-in subtitles"
        RefusalReason.PUBLISHED_TOO_EARLY -> "most appeared too early"
        else -> null
    }
}

/** Why a movie or an episode isn't searched. */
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

internal fun LocalDate.toMonthDay(today: LocalDate): String =
    "${MONTH_NAMES[month.number - 1]} $day" + if (year != today.year) ", $year" else ""
