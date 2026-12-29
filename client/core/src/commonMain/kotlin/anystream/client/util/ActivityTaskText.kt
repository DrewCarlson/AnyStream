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
package anystream.client.util

import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import kotlin.math.roundToInt
import kotlin.time.Instant

val ActivityTask.title: String
    get() = when (kind) {
        ActivityKind.SCAN -> "Scanning ${libraryName ?: "library"}"
        ActivityKind.DOWNLOAD -> "Downloading"
        ActivityKind.IMPORT -> "Importing downloads"
        ActivityKind.METADATA -> "Refreshing metadata"
        ActivityKind.PREVIEWS -> "Creating preview thumbnails"
        ActivityKind.MARKERS -> "Detecting intros and credits"
        ActivityKind.LOUDNESS -> "Analyzing music loudness"
        ActivityKind.OPTIMIZE -> "Optimizing versions"
        ActivityKind.SERVER_TASK, null -> name ?: "Working"
    }

/** For places without much room. */
val ActivityTask.shortTitle: String
    get() = when (kind) {
        ActivityKind.DOWNLOAD -> "Downloads"
        ActivityKind.IMPORT -> "Imports"
        ActivityKind.METADATA -> "Metadata"
        ActivityKind.PREVIEWS -> "Preview thumbnails"
        ActivityKind.MARKERS -> "Intros and credits"
        ActivityKind.LOUDNESS -> "Music loudness"
        ActivityKind.OPTIMIZE -> "Optimized versions"
        ActivityKind.SCAN, ActivityKind.SERVER_TASK, null -> title
    }

/** Like "412 videos left · About 3 hours", null when nothing is known. [formatTime] shows the time of day of the server's plans. */
fun ActivityTask.statusText(formatTime: (Instant) -> String): String? =
    when (state) {
        ActivityState.DONE -> "Done"
        ActivityState.WAITING -> waitingText(formatTime)
        ActivityState.RUNNING, null -> listOfNotNull(amountText(), secondsLeft?.let(::timeLeftText)).joinToString(" · ").ifEmpty { null }
    }

private fun ActivityTask.amountText(): String? {
    val left = left
    return when {
        kind == ActivityKind.SCAN && total == null -> if (done > 0) "Finding files · ${formatCount(done)} so far" else "Finding files"
        kind == ActivityKind.SCAN -> "${formatCount(done)} of ${countOf(total ?: 0, ActivityKind.SCAN)}"
        kind == ActivityKind.METADATA && total == null -> "Updating artwork"
        left == null || left == 0 -> null
        else -> "${countOf(left, kind)} left"
    }
}

private fun ActivityTask.waitingText(formatTime: (Instant) -> String): String {
    val time = waitingUntil?.let(formatTime)
    return when (waiting) {
        ActivityWaitingReason.TRANSCODING -> "Paused while a stream is transcoding"
        ActivityWaitingReason.PROVIDER -> "The metadata provider isn't responding" + time?.let { " · Next attempt at $it" }.orEmpty()
        ActivityWaitingReason.SCHEDULE -> time?.let { "Starts at $it" } ?: "Waiting"
        ActivityWaitingReason.DISK_FULL -> "Not enough disk space"
        ActivityWaitingReason.DOWNLOAD_CLIENT -> "The download client isn't responding"
        ActivityWaitingReason.FILE_IN_USE -> "Waiting while a file is being played"
        ActivityWaitingReason.LIBRARY -> "The library is disconnected"
        ActivityWaitingReason.PAUSED -> time?.let { "Paused until $it" } ?: "Paused"
        null -> "Waiting"
    }
}

/** For the menu and the start page of the server, null when nothing is going on. */
fun ActivitySnapshot.summary(): String? {
    val running = tasks.count { it.state != ActivityState.WAITING && it.state != ActivityState.DONE }
    return when {
        running > 0 -> if (running == 1) "1 task running" else "$running tasks running"
        tasks.any { it.state == ActivityState.WAITING } -> "Waiting"
        tasks.isNotEmpty() -> "Done"
        else -> null
    }
}

/** The one that says the most about what the server does. */
fun ActivitySnapshot.mainTask(): ActivityTask? =
    tasks.minWithOrNull(
        compareBy({ (it.state ?: ActivityState.RUNNING).ordinal }, { !it.isRequested }, { it.kind?.ordinal ?: Int.MAX_VALUE }),
    )

fun attentionText(count: Int): String = if (count == 1) "1 file needs attention" else "${formatCount(count)} files need attention"

/** Like "Northbound · S1 · E2 · Pilot". */
val ActivityItem.name: String get() = listOfNotNull(title, detail).joinToString(" · ")

/** What kind of media it is and in which library, like "TV · Anime". Only once when the library is called like its kind. */
val ActivityItem.place: String? get() = listOfNotNull(mediaKind?.libraryName, libraryName).distinct().joinToString(" · ").ifEmpty { null }

/** What is wrong with it, null when nothing is known about it. */
val ActivityItem.problemText: String? get() = problem?.text()?.title ?: message

val ActivityItemState.title: String
    get() = when (this) {
        ActivityItemState.RUNNING -> "Running"
        ActivityItemState.WAITING -> "Waiting"
        ActivityItemState.FAILED -> "Failed"
        ActivityItemState.DONE -> "Finished"
    }

/** One of those that are processed right now, like "Dune · Movies". */
val ActivityTask.currentText: String?
    get() = currentItems.firstOrNull()?.let { listOfNotNull(it.name, it.place.takeIf { libraryName == null }).joinToString(" · ") }
        ?: current.firstOrNull()

val ActivityHistoryEntry.title: String
    get() {
        val isDone = result != ActivityResult.FAILED && result != ActivityResult.CANCELLED
        if (failed > 0 && done == 0 && isBackgroundKind(kind)) return failuresTitle(kind, failed)
        val (finished, unfinished) = when (kind) {
            ActivityKind.SCAN -> (libraryName ?: "library").let { "Scanned $it" to "Scan of $it" }
            ActivityKind.DOWNLOAD -> "Downloaded" to "Download"
            ActivityKind.IMPORT -> "Imported downloads" to "Import"
            ActivityKind.METADATA -> "Refreshed metadata" to "Metadata refresh"
            ActivityKind.PREVIEWS -> "Created preview thumbnails" to "Preview thumbnails"
            ActivityKind.MARKERS -> "Detected intros and credits" to "Intros and credits"
            ActivityKind.LOUDNESS -> "Analyzed music loudness" to "Music loudness"
            ActivityKind.OPTIMIZE -> "Optimized versions" to "Optimized versions"
            ActivityKind.SERVER_TASK, null -> (name ?: "Server task").let { it to it }
        }
        return when {
            isDone -> finished
            result == ActivityResult.CANCELLED -> "$unfinished canceled"
            else -> "$unfinished failed"
        }
    }

/** Like "12 added · 1 removed" or "Dune · Movies", null when there is nothing to tell. */
fun ActivityHistoryEntry.detail(): String? {
    val changes = listOf(added to "added", updated to "updated", removed to "removed")
        .filter { it.first > 0 }
        .map { (count, verb) -> "${formatCount(count)} $verb" }
    // Of a single one the name says more than the number.
    val only = item?.takeIf { done + failed <= 1 }?.let { listOfNotNull(it.name, it.place.takeIf { libraryName == null }) }.orEmpty()
    val amount = only + if (only.isEmpty() && changes.isEmpty() && done > 0) listOf(countOf(done, kind)) else changes
    val failures = if (failed > 0 && (done > 0 || !isBackgroundKind(kind))) listOf("${formatCount(failed)} failed") else emptyList()
    return (amount + failures).joinToString(" · ").ifEmpty { null }
}

/** Whether the server knows which files failed, and can try them again. */
fun isBackgroundKind(kind: ActivityKind?): Boolean =
    kind == ActivityKind.PREVIEWS || kind == ActivityKind.MARKERS || kind == ActivityKind.LOUDNESS

/**
 * The IDs of the entries whose failed files can be shown, the newest one of each kind.
 * The server only knows which files fail at the moment, not those of older entries.
 */
fun List<ActivityHistoryEntry>.withFailedFiles(): Set<Long> =
    filter { it.failed > 0 && isBackgroundKind(it.kind) }.distinctBy { it.kind }.mapTo(mutableSetOf()) { it.id }

private fun failuresTitle(
    kind: ActivityKind?,
    count: Int,
): String =
    when (kind) {
        ActivityKind.PREVIEWS -> "Couldn't create thumbnails for ${countOf(count, kind)}"
        ActivityKind.MARKERS -> "Couldn't detect intros and credits in ${countOf(count, kind)}"
        else -> "Couldn't analyze ${countOf(count, kind)}"
    }

private fun countOf(
    count: Int,
    kind: ActivityKind?,
): String {
    val unit = when (kind) {
        ActivityKind.METADATA -> "title"
        ActivityKind.DOWNLOAD, ActivityKind.IMPORT -> "download"
        ActivityKind.PREVIEWS, ActivityKind.MARKERS, ActivityKind.OPTIMIZE -> "video"
        ActivityKind.LOUDNESS -> "track"
        ActivityKind.SCAN, ActivityKind.SERVER_TASK, null -> "file"
    }
    return "${formatCount(count)} $unit${if (count == 1) "" else "s"}"
}

/** Rounded, as it is only an estimate. */
internal fun timeLeftText(seconds: Long): String {
    val minutes = (seconds / 60.0).roundToInt()
    val hours = (seconds / 3600.0).roundToInt()
    val days = (seconds / 86_400.0).roundToInt()
    return when {
        minutes < 5 -> "A few minutes"
        minutes < 55 -> "About ${(minutes / 5.0).roundToInt() * 5} minutes"
        hours <= 1 -> "About 1 hour"
        hours < 36 -> "About $hours hours"
        else -> "About $days days"
    }
}

/** With commas, like "1,284". */
private fun formatCount(count: Int): String =
    count
        .toString()
        .reversed()
        .chunked(3)
        .joinToString(",")
        .reversed()
