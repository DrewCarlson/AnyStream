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
package anystream.util

import kotlin.js.Date

/** Like "just now", "3 minutes ago" or "2 hours ago". */
fun relativeTimeAgo(epochMs: Long): String {
    val now = Date.now().toLong()
    val seconds = (now - epochMs) / 1_000
    return if (seconds < 60) "just now" else "${roughDuration(seconds)} ago"
}

/** Like "in 3 minutes", for a time that is still to come. */
fun relativeTimeUntil(epochMs: Long): String {
    val seconds = (epochMs - Date.now().toLong()) / 1_000
    return if (seconds < 60) "in a moment" else "in ${roughDuration(seconds)}"
}

private fun roughDuration(seconds: Long): String {
    val (value, unit) = when {
        seconds < 3_600 -> seconds / 60 to "minute"
        seconds < 86_400 -> seconds / 3_600 to "hour"
        else -> seconds / 86_400 to "day"
    }
    return if (value == 1L) "1 $unit" else "$value ${unit}s"
}

/** Friendly duration for "2h 5m" / "3m 47s" / "12s" displays. */
fun friendlyDuration(seconds: Long): String {
    if (seconds < 60) return "${seconds}s"
    val h = seconds / 3_600
    val m = seconds / 60 % 60
    val s = seconds % 60
    return when {
        h > 0 -> if (m == 0L) "${h}h" else "${h}h ${m}m"
        s == 0L -> "${m}m"
        else -> "${m}m ${s}s"
    }
}

/** The time zone of the system has no name in browsers. */
internal fun browserZoneId(): String = js("Intl.DateTimeFormat().resolvedOptions().timeZone").unsafeCast<String?>() ?: "UTC"
