/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.presentation.livetv

import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvRow
import anystream.presentation.calendar.toCalendarDay
import anystream.presentation.settings.things.currentZone
import anystream.presentation.statistics.toClock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Formats the time of day like the device does, such as "20:00" or "8:00 PM". */
typealias ClockText = (Instant) -> String

/** Like "20:00", for the web client. */
fun tvTime(time: Long): String = Instant.fromEpochMilliseconds(time).toClock()

fun ClockText.at(time: Long): String = invoke(Instant.fromEpochMilliseconds(time))

/** On this day nowhere changes the clock. */
private val SAMPLE_DAY = LocalDate(2026, 1, 15)

/** The time on a wall clock, in whatever zone that is. */
internal fun ClockText.ofMinute(
    minute: Int,
    zone: TimeZone = currentZone(),
): String = invoke(SAMPLE_DAY.atTime(minute / 60 % 24, minute % 60).toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE))

/** Like "20:00 – 21:30". */
fun TvAiring.timeText(clock: ClockText): String = "${clock.at(start)} – ${clock.at(end)}"

/** Like "Fri, Jan 8, 20:00 – 21:30", without the day when it is [today]. */
fun TvAiring.dayAndTimeText(
    today: LocalDate,
    clock: ClockText,
): String {
    val day = Instant.fromEpochMilliseconds(start).toLocalDateTime(currentZone()).date
    return if (day == today) timeText(clock) else "${day.toCalendarDay(today)}, ${timeText(clock)}"
}

fun TvNotice.text(clock: ClockText): String =
    when (this) {
        is TvNotice.Message -> {
            text
        }

        is TvNotice.OffAir -> {
            "${current.title} until ${clock.at(current.end)}." + next?.let { " Next: ${it.title} at ${clock.at(it.start)}." }.orEmpty()
        }
    }

/** What a screen reader tells of a part of the guide. */
fun GuideCell.spokenText(
    row: TvRow,
    now: Long,
    clock: ClockText,
): String {
    val program = program ?: return "$text, ${clock.at(start)} to ${clock.at(end)}, ${row.channel.name}"
    return listOfNotNull(
        program.title,
        program.episode,
        "${clock.at(program.start)} to ${clock.at(program.end)}",
        "on now".takeIf { now in program },
        "reminder set".takeIf { program.id in row.preference.reminders },
        row.channel.name,
    ).joinToString()
}

/** Like "Cinema, channel 8, favorite". */
fun TvRow.spokenText(): String =
    listOfNotNull(
        channel.name,
        channel.number.takeIf(String::isNotBlank)?.let { "channel $it" },
        "favorite".takeIf { preference.favorite },
        channel.unavailable,
    ).joinToString()

internal val TvChannel.isTuner: Boolean get() = kind != "library"

private val logoFile = Regex("/[a-zA-Z0-9_-]{1,100}[.](png|jpg|webp)")

fun networkLogo(path: String?): String? = path?.takeIf { it.matches(logoFile) }?.let { "https://image.tmdb.org/t/p/w185$it" }
