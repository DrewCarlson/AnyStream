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
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.api.ItemChangeView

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
            ProblemText("Folder unavailable", "The folder could not be read. Check that it is mounted and readable.", ProblemFix.Retry)
        }

        ProblemCode.FILE_UNREADABLE -> {
            ProblemText("File unreadable", "The file could not be opened. Check its permissions, then retry.", ProblemFix.Retry)
        }

        ProblemCode.PROBE_FAILED -> {
            ProblemText(
                "Stream details unavailable",
                "The file's video and audio streams could not be read. It may be damaged.",
                ProblemFix.Retry,
            )
        }

        ProblemCode.NO_MATCH -> {
            ProblemText("Not matched", "No title matched the file name. Choose a match or rename the file.", ProblemFix.Match)
        }

        ProblemCode.NEEDS_EPISODE -> {
            ProblemText("Episode not identified", "The season and episode could not be found. Choose them for this file.", ProblemFix.Match)
        }

        ProblemCode.WRONG_MEDIA_TYPE -> {
            ProblemText("Match is the wrong type", "The chosen match is not the same kind of media as this library.", ProblemFix.Match)
        }

        ProblemCode.PROVIDER_UNAVAILABLE -> {
            ProblemText(
                "Metadata provider unavailable",
                "The metadata provider could not be reached. It is retried automatically.",
                ProblemFix.Retry,
            )
        }

        ProblemCode.UNCERTAIN_MATCH -> {
            ProblemText(
                "Match may be wrong",
                "The matched title differs from the file name. Keep it or choose another.",
                ProblemFix.Confirm,
            )
        }

        ProblemCode.UNSUPPORTED -> {
            ProblemText("Not supported", "This file type is not supported and was skipped.", ProblemFix.None)
        }

        ProblemCode.DEPENDENCY_FAILED -> {
            ProblemText("Waiting on another problem", "An earlier step this file depends on failed.", ProblemFix.Retry)
        }

        ProblemCode.IMAGE_FAILED -> {
            ProblemText("Artwork missing", "Artwork could not be downloaded. It is retried in the background.", ProblemFix.Retry)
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
        ProblemCode.UNCERTAIN_MATCH -> "$files with a match to review"
        ProblemCode.IMAGE_FAILED -> "$files missing artwork"
        else -> "$files: ${text().title.lowercase()}"
    }
}

fun RunCause.label(): String =
    when (this) {
        RunCause.USER -> "manual"
        RunCause.WATCHER -> "folder watcher"
        RunCause.SCHEDULE -> "scheduled refresh"
        RunCause.STARTUP -> "startup"
        RunCause.SYSTEM -> "automatic"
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
