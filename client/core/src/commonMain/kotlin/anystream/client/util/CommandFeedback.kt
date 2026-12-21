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

import anystream.commands.CommandAcceptance
import anystream.commands.RejectionReason

enum class CommandAction(
    val label: String,
) {
    Scan("Scan"),
    RefreshMetadata("Metadata refresh"),
    RefreshImages("Artwork refresh"),
    RetryProcessing("Processing retry"),
    Match("Match update"),
    RemoveFolder("Folder removal"),
}

enum class FeedbackLevel { Success, Info, Warning, Error }

data class CommandFeedback(
    val title: String,
    val detail: String? = null,
    val level: FeedbackLevel,
)

fun commandFeedback(
    action: CommandAction,
    results: List<CommandAcceptance>,
    failedRequests: Int = 0,
): CommandFeedback {
    val rejected = results.filterIsInstance<CommandAcceptance.Rejected>()
    val failures = rejected.size + failedRequests
    val accepted = results.size - rejected.size
    if (failures > 0) {
        val reason = if (failedRequests > 0) {
            "Couldn't confirm the request. Check the status before trying again."
        } else {
            rejected.map { it.reason.message() }.distinct().joinToString(" ")
        }
        return CommandFeedback(
            title = when {
                failedRequests > 0 -> "${action.label} may not have started"
                accepted > 0 -> "${action.label} partially queued"
                else -> "${action.label} not queued"
            },
            detail = reason,
            level = if (accepted > 0) FeedbackLevel.Warning else FeedbackLevel.Error,
        )
    }
    if (results.isEmpty()) {
        return CommandFeedback("Nothing to ${if (action == CommandAction.Scan) "scan" else "process"}", level = FeedbackLevel.Info)
    }
    if (results.all { it is CommandAcceptance.Coalesced }) {
        return CommandFeedback("${action.label} already queued or running", level = FeedbackLevel.Info)
    }
    return CommandFeedback(
        title = "${action.label} queued",
        detail = if (results.any { it is CommandAcceptance.Replaced }) "The previous request was replaced." else null,
        level = FeedbackLevel.Success,
    )
}

fun previewFeedback(
    files: Int,
    started: Int,
): CommandFeedback =
    when {
        files == 0 -> CommandFeedback("No video files to preview", level = FeedbackLevel.Info)

        started == files -> CommandFeedback("Preview generation started", level = FeedbackLevel.Success)

        started > 0 -> CommandFeedback(
            "Preview generation partially started",
            "${files - started} of $files files couldn't start.",
            FeedbackLevel.Warning,
        )

        else -> CommandFeedback("Preview generation didn't start", "Check the file status and try again.", FeedbackLevel.Error)
    }

fun RejectionReason.message(): String =
    when (this) {
        RejectionReason.UnsupportedMediaKind -> "This media type doesn't support this action."
        RejectionReason.TargetNotFound -> "No matching library folder or file was found."
        is RejectionReason.ConflictsWithRunningJob -> "Another operation is running. Wait for it to finish, then try again."
        is RejectionReason.InvalidTransition -> "This file isn't ready for this action. Check its current status."
    }
