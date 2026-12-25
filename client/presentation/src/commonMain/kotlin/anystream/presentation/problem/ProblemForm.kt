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
package anystream.presentation.problem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.ReportProblemResult
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ProblemType
import anystream.models.api.MAX_PROBLEM_TEXT_LENGTH
import anystream.models.api.ProblemReportBody
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration

/** What a problem is about, a title or a file. */
data class ProblemTarget(
    val metadataId: MetadataId? = null,
    val mediaLinkId: MediaLinkId? = null,
    /** Where the player is, null when nothing is playing. */
    val position: Duration? = null,
)

/** The form to report a problem. */
data class ProblemFormModel(
    val type: ProblemType? = null,
    val text: String = "",
    val isSending: Boolean = false,
    /** Then there is only something to close. */
    val isSent: Boolean = false,
    val error: String? = null,
    val onTypeChanged: (ProblemType) -> Unit = {},
    val onTextChanged: (String) -> Unit = {},
    val onSend: () -> Unit = {},
    val onDismiss: () -> Unit = {},
) {
    val canSend: Boolean
        get() = !isSending && !isSent && type != null && (type != ProblemType.OTHER || text.isNotBlank())
}

val ProblemType.label: String
    get() = when (this) {
        ProblemType.VIDEO -> "Video"
        ProblemType.SOUND -> "Sound"
        ProblemType.SUBTITLES -> "Subtitles"
        ProblemType.WRONG_TITLE -> "Wrong title"
        ProblemType.OTHER -> "Something else"
    }

/**
 * Reports a problem with [target], null while there is none to report.
 *
 * @param onDismiss when the user closes the form. A report that is being sent still arrives.
 */
@Composable
fun produceProblemForm(
    client: AnyStreamClient,
    target: ProblemTarget?,
    onDismiss: () -> Unit,
): ProblemFormModel? {
    val scope = rememberCoroutineScope()
    var form by remember(target) { mutableStateOf(ProblemFormModel()) }
    if (target == null) return null

    fun send() {
        val type = form.type
        if (!form.canSend || type == null) return
        form = form.copy(isSending = true, error = null)
        val report = ProblemReportBody(type, form.text.trim(), target.metadataId, target.mediaLinkId, target.position)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val error = withContext(NonCancellable) {
                try {
                    when (client.problems.report(report)) {
                        ReportProblemResult.SENT -> null
                        ReportProblemResult.TOO_MANY -> "You've reached today's limit for reports. Try again tomorrow."
                        ReportProblemResult.NOT_FOUND -> "You can't report this title. Your server may need an update."
                    }
                } catch (_: Throwable) {
                    "Couldn't send the report. Check your connection and try again."
                }
            }
            form = form.copy(isSending = false, isSent = error == null, error = error)
        }
    }

    return form.copy(
        onTypeChanged = { form = form.copy(type = it) },
        onTextChanged = { form = form.copy(text = it.take(MAX_PROBLEM_TEXT_LENGTH)) },
        onSend = ::send,
        onDismiss = onDismiss,
    )
}
