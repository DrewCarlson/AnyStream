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
package anystream.service.calendar

import anystream.models.api.UpcomingEpisode
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.format
import kotlinx.datetime.format.char
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** In bytes without the line break, see RFC 5545. */
private const val MAX_LINE_BYTES = 75

private val DATE = LocalDate.Format {
    year()
    monthNumber()
    day()
}

private val TIME = LocalDateTime.Format {
    date(DATE)
    char('T')
    hour()
    minute()
    second()
    char('Z')
}

/** An iCalendar file with an event of a whole day for each episode. */
fun List<UpcomingEpisode>.toCalendar(now: Instant): String {
    val createdAt = now.toLocalDateTime(TimeZone.UTC).format(TIME)
    val lines = buildList {
        add("BEGIN:VCALENDAR")
        add("VERSION:2.0")
        add("PRODID:-//AnyStream//Upcoming episodes//EN")
        add("METHOD:PUBLISH")
        add("X-WR-CALNAME:Upcoming episodes")
        add("REFRESH-INTERVAL;VALUE=DURATION:PT12H")
        add("X-PUBLISHED-TTL:PT12H")
        this@toCalendar.forEach { addAll(it.toEvent(createdAt)) }
        add("END:VCALENDAR")
    }
    return lines.joinToString("") { it.fold() + "\r\n" }
}

private fun UpcomingEpisode.toEvent(createdAt: String): List<String> {
    val number = listOfNotNull(season?.let { "S$it" }, episode?.let { "E$it" }).joinToString(" ")
    val note = when {
        isSeasonStart -> "First episode of the season"
        isSeasonEnd -> "Last episode of the season"
        else -> null
    }
    return listOf(
        "BEGIN:VEVENT",
        "UID:${metadataId.value}@anystream",
        "DTSTAMP:$createdAt",
        "DTSTART;VALUE=DATE:${airDate.format(DATE)}",
        "DTEND;VALUE=DATE:${airDate.plus(DatePeriod(days = 1)).format(DATE)}",
        "SUMMARY:${"$showTitle $number".trim().escape()}",
        "DESCRIPTION:${listOfNotNull(title.ifEmpty { null }, note).joinToString("\n").escape()}",
        "TRANSP:TRANSPARENT",
        "END:VEVENT",
    )
}

private fun String.escape(): String =
    replace("\\", "\\\\")
        .replace(";", "\\;")
        .replace(",", "\\,")
        .replace("\r\n", "\n")
        .replace("\n", "\\n")
        .filterNot(Char::isISOControl)

/** Continues long lines with a space on the next one, without dividing a character. */
private fun String.fold(): String {
    val folded = StringBuilder()
    var bytes = 0
    codePoints().forEach { codePoint ->
        val character = Character.toString(codePoint)
        val size = character.toByteArray().size
        if (bytes + size > MAX_LINE_BYTES) {
            folded.append("\r\n ")
            bytes = 1
        }
        folded.append(character)
        bytes += size
    }
    return folded.toString()
}
