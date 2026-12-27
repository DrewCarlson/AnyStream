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
package anystream.presentation.statistics

import anystream.models.api.StatsAmount
import anystream.models.api.StatsHighlights
import anystream.models.api.StatsHours
import anystream.models.api.StatsKind
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsMethod
import anystream.models.api.StatsNeverWatched
import anystream.models.api.StatsOptions
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsReason
import anystream.models.api.StatsTitle
import anystream.models.api.StatsTitleRow
import anystream.models.api.StatsTitleSort
import anystream.models.asFriendlyString
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** What more than one place says, the same on web and in the apps. */
object StatsText {
    const val STATISTICS = "Statistics"
    const val OWN = "Only you can see this page."
    const val SERVER = "Everyone on this server. Music and books stay private."
    const val PERSON = "Shows and movies. Music and books stay private."
    const val EVERYONE = "Everyone"
    const val ALL_MEDIA = "All media"
    const val ALL_DEVICES = "All devices"
    const val COMPARE = "Compare"
    const val COMPARE_WITH_BEFORE = "Compare with the time before"
    const val CLEAR_ALL = "Clear all"
    const val RESET_FILTERS = "Reset filters"
    const val SHOW_ALL_TIME = "Show all time"
    const val HIGHLIGHTS = "Highlights"
    const val MOST_PLAYED = "Most played"
    const val GENRES = "Genres"
    const val PLAYED_ON_THIS_DAY = "Played on this day"
    const val AT_THE_SAME_TIME = "At the same time"
    const val HOW_IT_WAS_PLAYED = "How it was played"
    const val WHY_TRANSCODED = "Why it was transcoded"
    const val DEVICES = "Devices"
    const val HOME_NETWORK = "Home network"
    const val REMOTE_NETWORK = "Outside the home network"
    const val LIBRARIES = "Libraries"
    const val NEVER_WATCHED = "Never watched"
    const val ALL_WATCHED = "Every title was watched at least once."
    const val EPISODES = "Episodes"
    const val WHO_WATCHED = "Who watched it"
    const val OPEN_TITLE = "Open title"
    const val ALL_PLAYS = "All plays of this title"
    const val REMOVE = "Remove from history"
    const val IMPORTED = "Imported from another server"
    const val SHOW_AS_TABLE = "Show as table"
    const val SHOW_AS_CHART = "Show as chart"
    const val NO_HISTORY = "No history yet"
    const val NO_OWN_HISTORY = "Your statistics start with the first movie or episode you watch for a minute."
    const val NO_SERVER_HISTORY = "Statistics start with the first movie or episode somebody watches."
    const val NOTHING_FITS = "Nothing in this time fits"
    const val TRY_FEWER_FILTERS = "Try fewer filters or another time."
    const val NOT_RECORDED = "Not recorded for this time"
    const val SHOW_SINCE_THEN = "Show since then"
    const val LOADING_FAILED = "Couldn't load the statistics."
    const val SERVER_OUTDATED = "Update your server to see these statistics."
    const val REMOVING_FAILED = "Couldn't remove it from your history. Try again."
    const val TRY_AGAIN = "Try again"
    const val SHOW_MORE = "Show more"
}

val StatsKind.label: String
    get() = when (this) {
        StatsKind.SHOWS -> "Shows"
        StatsKind.MOVIES -> "Movies"
        StatsKind.MUSIC -> "Music"
        StatsKind.AUDIOBOOKS -> "Audiobooks"
    }

val StatsMeasure.label: String
    get() = when (this) {
        StatsMeasure.TIME -> "Time"
        StatsMeasure.PLAYS -> "Plays"
        StatsMeasure.TITLES -> "Titles"
    }

val StatsMethod.label: String
    get() = when (this) {
        StatsMethod.DIRECT -> "Direct play"
        StatsMethod.STREAM -> "Direct stream"
        StatsMethod.TRANSCODE -> "Transcoding"
    }

val StatsReason.label: String
    get() = when (this) {
        StatsReason.VIDEO -> "Video not supported"
        StatsReason.AUDIO -> "Audio not supported"
        StatsReason.SUBTITLES -> "Image-based subtitles"
        StatsReason.BANDWIDTH -> "Bandwidth limit"
        StatsReason.QUALITY -> "Lower quality chosen"
        StatsReason.FORMAT -> "File format"
        StatsReason.PLAYER -> "Couldn't play the original"
    }

val StatsTitleSort.label: String
    get() = when (this) {
        StatsTitleSort.MOST -> "Most played"
        StatsTitleSort.LATEST -> "Latest"
        StatsTitleSort.AGAIN -> "Watched again"
        StatsTitleSort.UNFINISHED -> "Not finished"
    }

/** Like "2,867". */
fun Long.toNumber(): String {
    val digits = abs(this)
        .toString()
        .reversed()
        .chunked(3)
        .joinToString(",")
        .reversed()
    return if (this < 0) "-$digits" else digits
}

fun Int.toNumber(): String = toLong().toNumber()

/** Like "1 play" or "2,300 plays". */
fun Int.counted(
    one: String,
    many: String = one + "s",
): String = "${toNumber()} ${if (this == 1) one else many}"

/** Like "3 hr 20 min", or only hours from a hundred on. */
fun Duration.toAmount(): String =
    when {
        this <= Duration.ZERO -> "0 min"
        this < 1.minutes -> "Less than a minute"
        this < 100.hours -> asFriendlyString()
        else -> "${(this / 1.hours).roundToLong().toNumber()} hr"
    }

/** Like "119 days", null when that is easy to see from the hours. */
fun Duration.toDays(): String? = if (this < 48.hours) null else (this / 24.hours).roundToInt().counted("day")

/** Like "3 hours 20 minutes", for screen readers. */
internal fun Duration.toSpokenAmount(): String {
    if (this < 1.minutes) return if (this <= Duration.ZERO) "nothing" else "less than a minute"
    val hours = inWholeHours.toInt()
    val minutes = (inWholeMinutes % 60).toInt()
    return listOfNotNull(
        hours.takeIf { it > 0 }?.counted("hour"),
        minutes.takeIf { it > 0 && hours < 100 }?.counted("minute"),
    ).joinToString(" ")
}

/** Like "57%". */
fun Double.toPercent(): String =
    when {
        this <= 0 -> "0%"
        this < 0.01 -> "Less than 1%"
        else -> "${(this * 100).roundToInt()}%"
    }

/** Like "1,625 GB". */
fun Long.toStorage(): String =
    if (this >= 1_000_000_000) {
        "${(this / 1_000_000_000.0).roundToLong().toNumber()} GB"
    } else {
        "${(this / 1_000_000.0).roundToLong().coerceAtLeast(1).toNumber()} MB"
    }

/** Times are in minutes. */
fun StatsAmount.value(measure: StatsMeasure): Double =
    when (measure) {
        StatsMeasure.TIME -> time / 1.minutes
        StatsMeasure.PLAYS -> plays.toDouble()
        StatsMeasure.TITLES -> titles.toDouble()
    }

fun StatsAmount.text(measure: StatsMeasure): String =
    when (measure) {
        StatsMeasure.TIME -> time.toAmount()
        StatsMeasure.PLAYS -> plays.counted("play")
        StatsMeasure.TITLES -> titles.counted("title")
    }

internal fun StatsAmount.spoken(measure: StatsMeasure): String = if (measure == StatsMeasure.TIME) time.toSpokenAmount() else text(measure)

internal val MONTH_NAMES = listOf(
    "January",
    "February",
    "March",
    "April",
    "May",
    "June",
    "July",
    "August",
    "September",
    "October",
    "November",
    "December",
)

internal fun shortMonth(month: Int): String = MONTH_NAMES[month - 1].take(3)

/** From 1 for Monday. */
internal fun weekdayName(weekday: Int): String = DayOfWeek(weekday).name.lowercase().replaceFirstChar(Char::uppercase)

internal val LocalDate.weekday: Int get() = dayOfWeek.ordinal + 1

internal fun LocalDate.daysTo(other: LocalDate): Int = daysUntil(other)

/** Like "13 Dec 2026", or "Saturday, 13 Dec" with a weekday and without the year. */
fun LocalDate.toText(
    hasYear: Boolean = true,
    hasWeekday: Boolean = false,
): String =
    listOfNotNull(
        weekdayName(weekday).takeIf { hasWeekday }?.plus(","),
        "$day",
        shortMonth(month.number),
        "$year".takeIf { hasYear },
    ).joinToString(" ")

/** Like "3 Jan – 5 Feb 2026". */
fun datesText(
    from: LocalDate,
    to: LocalDate,
): String = if (from == to) from.toText() else "${from.toText(hasYear = from.year != to.year)} – ${to.toText()}"

/** Like "Today" or "Saturday, 13 Dec", with the year when it is another one. */
fun LocalDate.toDayText(today: LocalDate): String =
    when (this) {
        today -> "Today"
        today.minus(1, DateTimeUnit.DAY) -> "Yesterday"
        else -> toText(hasYear = year != today.year, hasWeekday = true)
    }

/** The whole name, like "December 2026" or "Last 30 days". */
val StatsRange.label: String
    get() = when (this) {
        StatsRange.AllTime -> "All time"
        is StatsRange.Last -> "Last $days days"
        is StatsRange.Year -> "$year"
        is StatsRange.Month -> "${MONTH_NAMES[month - 1]} $year"
        is StatsRange.Day -> date.toText()
        is StatsRange.Custom -> datesText(from, to)
    }

/** As a part of [StatsRange.path], where the year is in front of it. */
val StatsRange.pathLabel: String
    get() = when (this) {
        is StatsRange.Month -> MONTH_NAMES[month - 1]
        is StatsRange.Day -> date.toText(hasYear = false, hasWeekday = true)
        else -> label
    }

/** Like "2024", "the same part of 2025" or "the 30 days before", null when there is nothing to compare with. */
fun StatsRange.beforeText(today: LocalDate): String? {
    val before = before(today) ?: return null
    val text =
        if (before is StatsRange.Custom) "the ${(before.from.daysTo(before.to) + 1).counted("day")} before" else before.label
    // Only as much as there is of this one counts.
    val isRunning = days(today)?.run { endInclusive > today } == true
    return if (isRunning) "the same part of $text" else text
}

/** Like "15% more than 2024", null without anything to compare. */
fun differenceText(
    now: Double,
    before: Double,
    beforeText: String,
): String? {
    if (before <= 0) return null
    val percent = ((now - before) / before * 100).roundToInt()
    return when {
        percent > 0 -> "${percent.toNumber()}% more than $beforeText"
        percent < 0 -> "${-percent}% less than $beforeText"
        else -> "About as much as $beforeText"
    }
}

/** Like "21:00". */
internal fun clockText(hour: Int): String = "${(hour % 24).toString().padStart(2, '0')}:00"

/** Like "Saturdays, 21:00–22:00". */
val StatsHours.label: String get() = "${weekdayName(weekday)}s, ${clockText(hour)}–${clockText(hour + length)}"

/** Like "Saturday, 21:00 to 22:00". */
internal val StatsHours.spoken: String get() = "${weekdayName(weekday)}, ${clockText(hour)} to ${clockText(hour + length)}"

internal fun StatsFilter.chips(options: StatsOptions?): List<StatsChip> =
    chipKinds.map { kind ->
        val label = when (kind) {
            StatsChipKind.GENRE -> genre.orEmpty()
            StatsChipKind.HOURS -> hours?.label.orEmpty()
            StatsChipKind.METHOD -> method?.label.orEmpty()
            StatsChipKind.REASON -> reason?.label.orEmpty()
            StatsChipKind.NETWORK -> if (isRemote == true) StatsText.REMOTE_NETWORK else StatsText.HOME_NETWORK
            StatsChipKind.LIBRARY -> libraryId?.let { options.libraryName(it) }.orEmpty()
        }
        StatsChip(kind, label)
    }

/** One number with what it means, and the one of the time before. */
data class StatsFigure(
    val label: String,
    val value: String,
    val before: String? = null,
)

/** The title of the large number. */
fun StatsOverview.headline(measure: StatsMeasure): String =
    when (measure) {
        StatsMeasure.TIME -> usedKinds().let { kinds ->
            when {
                kinds.all { it == StatsKind.SHOWS || it == StatsKind.MOVIES } -> "Time watched"
                kinds.none { it == StatsKind.SHOWS || it == StatsKind.MOVIES } -> "Time listened"
                else -> "Time played"
            }
        }

        StatsMeasure.PLAYS -> "Plays"

        StatsMeasure.TITLES -> "Different titles"
    }

/** The title of the hours of a week. */
fun StatsOverview.hoursTitle(isServer: Boolean): String {
    val kinds = usedKinds()
    return when {
        isServer -> "Busiest hours"
        kinds.none { it == StatsKind.MUSIC || it == StatsKind.AUDIOBOOKS } -> "When you watch"
        kinds.none { it == StatsKind.SHOWS || it == StatsKind.MOVIES } -> "When you listen"
        else -> "When you watch and listen"
    }
}

/** What stands beside the large number. */
fun StatsOverview.figures(zone: TimeZone = TimeZoneContext.System.currentTimeZone()): List<StatsFigure> {
    val isDay = from == to
    return listOfNotNull(
        StatsFigure("Plays", total.plays.toNumber(), before?.total?.plays?.toNumber()),
        StatsFigure("Titles", total.titles.toNumber(), before?.total?.titles?.toNumber()),
        if (isDay) {
            null
        } else {
            val average = total.time / days.coerceAtLeast(1)
            val averageBefore = before?.run { total.time / days.coerceAtLeast(1) }
            StatsFigure("On average", "${average.toAmount()} a day", averageBefore?.toAmount())
        },
        if (isDay) {
            val timed = plays.filterNot { it.isImported }
            if (timed.isEmpty()) {
                null
            } else {
                val first = timed.minOf { it.startedAt }.toClock(zone)
                val last = timed.maxOf { it.endedAt }.toClock(zone)
                StatsFigure("First and last", "$first – $last")
            }
        } else {
            StatsFigure("Days with playback", "${activeDays.toNumber()} of ${days.toNumber()}")
        },
    )
}

/** Like "15% more than 2024". */
fun StatsOverview.difference(
    measure: StatsMeasure,
    range: StatsRange,
    today: LocalDate,
): String? {
    val before = before ?: return null
    return differenceText(total.value(measure), before.total.value(measure), range.beforeText(today) ?: return null)
}

/** Like "21:05". */
fun Instant.toClock(zone: TimeZone = TimeZoneContext.System.currentTimeZone()): String =
    toLocalDateTime(zone).run { "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}" }

/** The movie, show, album or audiobook. */
val StatsPlay.heading: String
    get() = (if (kind == StatsKind.SHOWS) subtitle ?: title else title).ifEmpty { "Unknown title" }

/** Like "S2 E4 · A Quiet Room" or "Artist · 12 tracks", null for movies. */
val StatsPlay.detail: String?
    get() = when (kind) {
        StatsKind.SHOWS -> listOfNotNull(episodeText, title.takeIf { subtitle != null })
        StatsKind.MUSIC -> listOfNotNull(subtitle, tracks.counted("track"))
        else -> listOfNotNull(subtitle)
    }.filter(String::isNotEmpty).joinToString(" · ").ifEmpty { null }

/** Like "S2 E4" or "S2 E4–E5". */
val StatsPlay.episodeText: String?
    get() {
        val episodes = listOfNotNull(episode, lastEpisode).distinct().joinToString("–") { "E$it" }
        return listOfNotNull(season?.let { "S$it" }, episodes.ifEmpty { null }).joinToString(" ").ifEmpty { null }
    }

/** One line below the [heading]. */
fun StatsPlay.line(isServer: Boolean): String =
    listOfNotNull(
        user?.displayName?.takeIf { isServer },
        detail,
        device ?: "Imported".takeIf { isImported },
    ).joinToString(" · ")

/** Nobody knows when imported seasons were watched, only the day. */
fun StatsPlay.timeText(zone: TimeZone = TimeZoneContext.System.currentTimeZone()): String =
    if (isImported) startedAt.toLocalDateTime(zone).date.toText(hasYear = false) else startedAt.toClock(zone)

/** What the dialog of an entry shows, without what isn't known. */
fun StatsPlay.facts(
    isServer: Boolean,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
): List<StatsFigure> {
    val started = startedAt.toLocalDateTime(zone).date
    val ended = endedAt.toLocalDateTime(zone).date
    val isVideo = kind == StatsKind.SHOWS || kind == StatsKind.MOVIES
    val day = started.toText(hasWeekday = true)
    return listOfNotNull(
        user?.takeIf { isServer }?.let { StatsFigure("User", it.displayName) },
        StatsFigure("Started", if (isImported) day else "$day, ${startedAt.toClock(zone)}"),
        if (isImported) {
            null
        } else {
            StatsFigure("Ended", if (started == ended) endedAt.toClock(zone) else "${ended.toText()}, ${endedAt.toClock(zone)}")
        },
        StatsFigure("Played", played.toAmount() + if (isVideo && isComplete) " · to the end" else ""),
        (device ?: client)?.let { StatsFigure("Device", listOfNotNull(device, client).distinct().joinToString(" · ")) },
        isRemote?.let { StatsFigure("Network", if (it) StatsText.REMOTE_NETWORK else StatsText.HOME_NETWORK) },
        method?.takeIf { isVideo }?.let { method ->
            val reasons = reasons
                .takeIf { method == StatsMethod.TRANSCODE }
                .orEmpty()
                .sorted()
                .map { it.label }
            StatsFigure("Playback", (listOf(method.label) + reasons).joinToString(" · "))
        },
        height?.takeIf { isVideo }?.let { StatsFigure("Quality", qualityText(it)) },
        if (isImported) StatsFigure("Source", StatsText.IMPORTED) else null,
    )
}

/** Films are often less high than their format. */
private fun qualityText(height: Int): String =
    when {
        height >= 1500 -> "4K"
        height > 1080 -> "1440p"
        height > 720 -> "1080p"
        height > 576 -> "720p"
        else -> "${height}p"
    }

/** What a title is about, below its name. */
fun StatsTitleRow.about(genres: List<String> = emptyList()): String =
    listOfNotNull(
        when (kind) {
            StatsKind.SHOWS -> "Show"
            StatsKind.MOVIES -> "Movie"
            StatsKind.MUSIC -> "Album"
            StatsKind.AUDIOBOOKS -> "Audiobook"
            null -> null
        },
        subtitle,
        year?.toString(),
    ).plus(genres.take(3)).joinToString(" · ")

/** Below a poster, by the order of the list. */
fun StatsTitleRow.valueText(
    sort: StatsTitleSort,
    measure: StatsMeasure,
    today: LocalDate,
): String =
    when (sort) {
        // Different titles have the same order as the time.
        StatsTitleSort.MOST -> amount.text(if (measure == StatsMeasure.TITLES) StatsMeasure.TIME else measure)

        StatsTitleSort.AGAIN -> finished.counted("time")

        StatsTitleSort.LATEST, StatsTitleSort.UNFINISHED -> lastPlayed?.toShortDayText(today).orEmpty()
    }

/** Like "Today" or "13 Dec", with the year when it is another one. */
fun LocalDate.toShortDayText(today: LocalDate): String = if (this == today) "Today" else toText(hasYear = year != today.year)

/** Of the whole history, at the top of the page of a title. */
fun StatsTitle.facts(): List<StatsFigure> {
    val last = title.lastPlayed
    val episodes = title.episodesFinished
    return listOfNotNull(
        when {
            episodes != null -> {
                val all = title.episodeCount
                StatsFigure("Episodes watched", if (all == null) episodes.toNumber() else "${episodes.toNumber()} of ${all.toNumber()}")
            }

            title.kind == StatsKind.MUSIC -> {
                StatsFigure("Tracks played", title.amount.plays.toNumber())
            }

            title.kind == StatsKind.MOVIES -> {
                StatsFigure("Watched to the end", title.finished.counted("time"))
            }

            else -> {
                null
            }
        },
        StatsFigure("Time", title.amount.time.toAmount()),
        firstPlayed?.let { first ->
            when (last) {
                null, first -> StatsFigure("Played on", first.toText())
                else -> StatsFigure("First and last", datesText(first, last))
            }
        },
    )
}

/** Like "Once" for an episode. */
fun finishedText(times: Int): String =
    when (times) {
        0 -> "Not watched"
        1 -> "Watched once"
        2 -> "Watched twice"
        else -> "Watched ${times.toNumber()} times"
    }

/** When imported titles make up a part of what is shown. */
fun StatsOptions.importedText(): String? =
    importedUntil?.let { "Up to ${it.toText()}, titles were imported from another server. Each counts once, with its full length." }

/**
 * @param isPartly whether older entries are shown too.
 * @param hasPeak whether the most streams at the same time are, which aren't for a single person.
 */
fun StatsOptions.detailsSinceText(
    isPartly: Boolean,
    hasPeak: Boolean = true,
): String? =
    detailsSince?.let { since ->
        val text = "Devices and quality have been recorded since ${since.toText()}."
        when {
            !isPartly -> text
            hasPeak -> "$text Older entries only count in “${StatsText.AT_THE_SAME_TIME}”."
            else -> "$text Older entries aren't included."
        }
    }

/** Like "4 streams at the most, on 25 Dec 2026", null when nothing was played. */
fun StatsPlayback.peakText(): String? =
    if (peak == 0) null else listOfNotNull("${peak.counted("stream")} at the most", peakDate?.let { "on ${it.toText()}" }).joinToString()

/** Like "44 titles · 1,625 GB". */
fun neverWatchedText(
    count: Int,
    sizeBytes: Long,
): String = "${count.counted("title")} · ${sizeBytes.toStorage()}"

fun StatsNeverWatched.summary(): String = neverWatchedText(count, sizeBytes)

enum class HighlightIcon { STREAK, LONGEST_DAY, BINGE, AGAIN, FIRST }

data class Highlight(
    val icon: HighlightIcon,
    val label: String,
    val value: String,
    val detail: String,
    /** Where it leads. */
    val action: StatsAction,
)

fun StatsHighlights.items(
    range: StatsRange,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
): List<Highlight> =
    listOfNotNull(
        streak?.let {
            Highlight(
                HighlightIcon.STREAK,
                "Longest streak",
                "${it.days.counted("day")} in a row",
                datesText(it.from, it.to),
                StatsAction.OpenRange(StatsRange.of(it.from, it.to)),
            )
        },
        longestDay?.let {
            Highlight(
                HighlightIcon.LONGEST_DAY,
                "Longest day",
                it.amount.time.toAmount(),
                it.date.toText(hasWeekday = true),
                StatsAction.OpenRange(StatsRange.Day(it.date)),
            )
        },
        binge?.let {
            Highlight(
                HighlightIcon.BINGE,
                "Biggest binge",
                it.episodes.counted("episode"),
                "${it.title.title}, ${it.date.toText()}",
                StatsAction.OpenRange(StatsRange.Day(it.date)),
            )
        },
        again?.let {
            val episode = listOfNotNull(it.season?.let { number -> "S$number" }, it.episode?.let { number -> "E$number" }).joinToString(" ")
            Highlight(
                HighlightIcon.AGAIN,
                "Watched again",
                it.times.counted("time"),
                listOf(it.title.title, episode).filter(String::isNotEmpty).joinToString(" · "),
                StatsAction.OpenTitle(it.title.id),
            )
        },
        first?.let {
            val date = it.startedAt.toLocalDateTime(zone).date
            Highlight(
                HighlightIcon.FIRST,
                if (range == StatsRange.AllTime) "Where it began" else "First title",
                it.heading,
                date.toText(),
                StatsAction.OpenRange(StatsRange.Day(date)),
            )
        },
    )
