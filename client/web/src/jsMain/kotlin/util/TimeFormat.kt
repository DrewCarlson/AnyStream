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

/**
 * "12s ago" / "3m ago" / "2 hours ago" — the friendly format used across
 * the activity surface. Identical output to the design's `formatRelative`.
 */
fun relativeTimeAgo(epochMs: Long): String {
    val now = Date.now().toLong()
    val deltaSec = ((now - epochMs).coerceAtLeast(0)) / 1_000
    return when {
        deltaSec < 5 -> {
            "just now"
        }

        deltaSec < 60 -> {
            "${deltaSec}s ago"
        }

        deltaSec < 3_600 -> {
            "${deltaSec / 60}m ago"
        }

        deltaSec < 86_400 -> {
            val hours = deltaSec / 3_600
            if (hours == 1L) "1 hour ago" else "$hours hours ago"
        }

        else -> {
            val days = deltaSec / 86_400
            if (days == 1L) "1 day ago" else "$days days ago"
        }
    }
}

/** Friendly duration for "3m 47s" / "12s" displays. */
fun friendlyDuration(seconds: Long): String {
    if (seconds < 60) return "${seconds}s"
    val m = seconds / 60
    val s = seconds % 60
    return if (s == 0L) "${m}m" else "${m}m ${s}s"
}
