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
package anystream.ui.forms

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import anystream.presentation.settings.things.ThingQuestion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.ComposePlatform
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.composePlatform
import anystream.ui.util.scrollsVertically

/**
 * Asks before something is lost. The focus starts at the button that changes nothing.
 *
 * @param stay of the button that changes nothing.
 * @param busyText what to tell while it's busy, because it can take long.
 * @param error why it didn't work, the question stays then.
 */
@Composable
internal fun QuestionDialog(
    title: String,
    text: String?,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    stay: String = "Cancel",
    isDangerous: Boolean = true,
    isBusy: Boolean = false,
    busyText: String? = null,
    error: String? = null,
) {
    Dialog(onDismissRequest = { if (!isBusy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val first = remember { FocusRequester() }
        val usesKeys = LocalKeyFocus.current.isShown || composePlatform == ComposePlatform.DESKTOP
        LaunchedEffect(Unit) { if (usesKeys) first.requestFocus() }
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, LocalFormFrame provides null) {
            Column(
                modifier = modifier
                    .padding(20.dp)
                    .widthIn(max = 330.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.surfaceContainerHighest)
                    .semantics { paneTitle = title }
                    .arrowKeys()
                    .scrollsVertically()
                    .padding(22.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                if (text != null) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = Space.xs),
                    )
                }
                if (isBusy && busyText != null) {
                    Text(
                        text = busyText,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = Space.s).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                if (error != null) FieldError(error, Modifier.padding(top = Space.xxs))
                ButtonRow(Modifier.fillMaxWidth().padding(top = 18.dp)) {
                    FormButton(stay, onDismiss, modifier = Modifier.focusRequester(first), isEnabled = !isBusy)
                    FormButton(
                        text = confirm,
                        onClick = onConfirm,
                        kind = if (isDangerous) ButtonKind.DANGEROUS else ButtonKind.MAIN,
                        isBusy = isBusy,
                    )
                }
            }
        }
    }
}

@Composable
internal fun QuestionDialog(
    question: ThingQuestion,
    modifier: Modifier = Modifier,
) = QuestionDialog(
    title = question.title,
    text = question.text,
    confirm = question.confirm,
    onDismiss = question.onDismiss,
    onConfirm = question.onConfirm,
    modifier = modifier,
    isDangerous = question.isDangerous,
    isBusy = question.isBusy,
    busyText = question.busyText,
    error = question.error,
)
