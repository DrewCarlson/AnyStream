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
        deltaSec < 5 -> "just now"
        deltaSec < 60 -> "${deltaSec}s ago"
        deltaSec < 3_600 -> "${deltaSec / 60}m ago"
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
