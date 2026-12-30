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

import anystream.models.ItemChangeKind
import anystream.models.MediaKind
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.api.ItemChangeView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.ProblemGroupView

/** What a problem means for the file and the one thing that fixes it. */
data class ProblemText(
    val title: String,
    val explanation: String,
    val fix: ProblemFix,
)

enum class ProblemFix(
    val label: String?,
) {
    Retry("Retry"),
    Match("Choose match"),
    Confirm("Keep this match"),
    None(null),
}

fun ProblemCode.text(): ProblemText =
    when (this) {
        ProblemCode.PATH_UNAVAILABLE -> {
            ProblemText("Folder unavailable", "Couldn't read the folder. Check that it's mounted and readable.", ProblemFix.Retry)
        }

        ProblemCode.FILE_UNREADABLE -> {
            ProblemText("File unreadable", "Couldn't open the file. Check its permissions, then retry.", ProblemFix.Retry)
        }

        ProblemCode.PROBE_FAILED -> {
            ProblemText(
                "Stream details unavailable",
                "Couldn't read the file's video and audio streams. It may be damaged.",
                ProblemFix.Retry,
            )
        }

        ProblemCode.NO_MATCH -> {
            ProblemText("Not matched", "No title matched the file name. Choose a match or rename the file.", ProblemFix.Match)
        }

        ProblemCode.NEEDS_EPISODE -> {
            ProblemText(
                "Episode not found",
                "The show has no episode with the number or title in the file name. Choose the episode or another show.",
                ProblemFix.Match,
            )
        }

        ProblemCode.WRONG_MEDIA_TYPE -> {
            ProblemText("Match is the wrong type", "The chosen match isn't the same kind of media as this library.", ProblemFix.Match)
        }

        ProblemCode.PROVIDER_UNAVAILABLE -> {
            ProblemText(
                "Metadata provider unavailable",
                "Couldn't load the title from the metadata provider. Check the server's internet connection, or retry later.",
                ProblemFix.Retry,
            )
        }

        ProblemCode.WAITING_FOR_DETAILS -> {
            ProblemText(
                "Waiting for details",
                "The details of this title aren't available yet. They're added automatically as soon as they are.",
                ProblemFix.Retry,
            )
        }

        ProblemCode.UNCERTAIN_MATCH -> {
            ProblemText(
                "Match may be wrong",
                "The matched title differs from the file name. Compare them, then keep it or choose another.",
                ProblemFix.Confirm,
            )
        }

        ProblemCode.UNSUPPORTED -> {
            ProblemText("Not supported", "This file type isn't supported and was skipped.", ProblemFix.None)
        }

        ProblemCode.DEPENDENCY_FAILED -> {
            ProblemText("Blocked by another problem", "An earlier step this file depends on failed.", ProblemFix.Retry)
        }

        ProblemCode.IMAGE_FAILED -> {
            ProblemText("Artwork missing", "Couldn't download the artwork. The server will try again automatically.", ProblemFix.Retry)
        }

        ProblemCode.INTERNAL -> {
            ProblemText(
                "Processing failed",
                "Something went wrong while processing this file. Check the server log for details.",
                ProblemFix.Retry,
            )
        }
    }

/** Short label for the files with this problem, e.g. "4 files not matched". */
fun ProblemCode.filesLabel(count: Int): String {
    val files = if (count == 1) "1 file" else "$count files"
    return when (this) {
        ProblemCode.NO_MATCH -> "$files not matched"
        ProblemCode.PROVIDER_UNAVAILABLE -> "$files waiting on the metadata provider"
        ProblemCode.WAITING_FOR_DETAILS -> "$files waiting for details"
        ProblemCode.UNCERTAIN_MATCH -> "$files with a match to review"
        ProblemCode.IMAGE_FAILED -> "$files missing artwork"
        else -> "$files: ${text().title.lowercase()}"
    }
}

private const val MAX_TYPES = 4

/** Says what a scan left out, for the numbers of files by their types, null when there is nothing. */
fun skippedFilesLabel(types: Map<String, Int>): String? {
    if (types.isEmpty()) return null
    val names = types.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }
    val more = if (names.size > MAX_TYPES) " and ${names.size - MAX_TYPES} more" else ""
    val files = if (types.values.sum() == 1) "1 file with an unsupported type" else "${types.values.sum()} files with unsupported types"
    return "$files: ${names.take(MAX_TYPES).joinToString(", ")}$more"
}

/** What an administrator can do for a show or folder in Needs attention. */
fun ProblemGroupView.nextStep(): String {
    val title = if (mediaKind == MediaKind.TV) "show" else "title"
    return when (problems.maxByOrNull { it.value }?.key) {
        ProblemCode.NO_MATCH, ProblemCode.WRONG_MEDIA_TYPE -> "Choose the $title"
        ProblemCode.NEEDS_EPISODE -> "Check the $title and season"
        ProblemCode.UNCERTAIN_MATCH -> "Keep the matches or choose another $title"
        ProblemCode.PATH_UNAVAILABLE, ProblemCode.FILE_UNREADABLE, ProblemCode.PROBE_FAILED -> "Check the files, then try again"
        ProblemCode.UNSUPPORTED -> "These files aren't supported"
        else -> "Try again"
    }
}

/** Like "Seasons 1–3, 5 · Specials", null when there are none. */
fun seasonsLabel(seasons: List<Int>): String? {
    val sorted = seasons.distinct().sorted()
    val numbered = sorted.filter { it > 0 }
    val ranges = numbered
        .fold(emptyList<IntRange>()) { ranges, season ->
            val last = ranges.lastOrNull()
            if (last?.last == season - 1) ranges.dropLast(1) + listOf(last.first..season) else ranges + listOf(season..season)
        }.joinToString { if (it.first == it.last) "${it.first}" else "${it.first}–${it.last}" }
    val specials = "Specials".takeIf { 0 in sorted }
    val label = when (numbered.size) {
        0 -> null
        1 -> "Season $ranges"
        else -> "Seasons $ranges"
    }
    return listOfNotNull(label, specials).joinToString(" · ").ifEmpty { null }
}

fun RunCause.label(): String =
    when (this) {
        RunCause.USER -> "manual"
        RunCause.WATCHER -> "folder watcher"
        RunCause.SCHEDULE -> "scheduled refresh"
        RunCause.STARTUP -> "startup"
        RunCause.SYSTEM -> "automatic"
    }

/**
 * Whether the run itself failed, like for a folder that can't be read. Problems of its files are only shown with the
 * files, as they can be solved since then.
 */
val OperationSummaryView.hasOwnProblem: Boolean
    get() = when (lastProblemCode) {
        ProblemCode.IMAGE_FAILED, ProblemCode.WAITING_FOR_DETAILS -> false
        null, ProblemCode.PATH_UNAVAILABLE, ProblemCode.INTERNAL -> state == OperationStateView.Failed || lastError != null
        else -> itemsFailed == 0
    }

/** A one-line description of a file's last change, e.g. "Matched to Dune · folder watcher". */
fun ItemChangeView.describe(): String {
    val what = when (kind) {
        ItemChangeKind.MATCHED -> "Matched${title?.let { " to $it" }.orEmpty()}"
        ItemChangeKind.MATCH_CHANGED -> "Match changed${title?.let { " to $it" }.orEmpty()}"
        ItemChangeKind.MANUALLY_MATCHED -> "Match chosen${title?.let { ": $it" }.orEmpty()}"
        ItemChangeKind.ANALYZED -> "Stream details updated"
        ItemChangeKind.METADATA_UPDATED -> "Metadata updated"
        ItemChangeKind.IMAGES_UPDATED -> "Artwork updated${title?.let { " ($it)" }.orEmpty()}"
        ItemChangeKind.RESOLVED -> "Problem resolved"
    }
    val by = if (cause == RunCause.USER) userName?.let { "by $it" } ?: "manual" else cause.label()
    return "$what · $by"
}
