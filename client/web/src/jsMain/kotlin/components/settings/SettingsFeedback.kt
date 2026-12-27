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
package anystream.components.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import anystream.components.LocalToaster
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.Toaster
import anystream.presentation.settings.pages.SettingFeedback
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val TOGETHER_TIME = 3.seconds

/** Says what was done, once for several changes in a row, whose Undo then takes all of them back. */
@Composable
internal fun FeedbackToast(feedback: SettingFeedback?) {
    val toaster = LocalToaster.current
    val last = remember { LastFeedback() }
    LaunchedEffect(feedback) {
        if (feedback == null) return@LaunchedEffect
        last.show(toaster, feedback)
        feedback.onShown()
    }
}

private class LastFeedback {
    private var text: String? = null
    private var shownAt: TimeMark? = null
    private var toastId: Long? = null
    private var undos = emptyList<() -> Unit>()

    fun show(
        toaster: Toaster,
        feedback: SettingFeedback,
    ) {
        val isShown = feedback.text == text && toaster.messages.any { it.id == toastId }
        val isTogether = isShown && shownAt?.let { it.elapsedNow() < TOGETHER_TIME } == true
        val onUndo = feedback.onUndo
        undos = if (isTogether) undos + listOfNotNull(onUndo) else listOfNotNull(onUndo)
        if (isTogether) toastId?.let(toaster::dismiss)
        text = feedback.text
        shownAt = TimeSource.Monotonic.markNow()
        val present = undos
        val action = if (present.isEmpty()) null else ToastAction("Undo", onClick = { present.asReversed().forEach { it() } })
        toaster.show(feedback.text, if (feedback.isError) ToastLevel.Error else ToastLevel.Success, action = action)
        toastId = toaster.messages.lastOrNull()?.id
    }
}
