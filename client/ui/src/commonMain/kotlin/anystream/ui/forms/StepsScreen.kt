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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.presentation.settings.things.StepProblem
import anystream.presentation.settings.things.StepsEnd
import anystream.presentation.settings.things.StepsModel
import anystream.ui.components.QrCodeImage
import anystream.ui.platform.rememberSecretCopying
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.rememberLinkSharing
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

private val SHOWN_AGAIN = ClosingQuestion(
    title = "Have you copied it?",
    text = "It won't be shown again.",
    stay = "Go back",
    leave = "Done",
)

/** Creates something, with one question at a time. What it shows last stays in the same frame. */
@Composable
internal fun StepsScreen(
    model: StepsModel,
    modifier: Modifier = Modifier,
) {
    val end = model.end
    var isCopied by remember(end == null) { mutableStateOf(false) }
    val goesOn = model.isSingleChoice && LocalKeyFocus.current.isTelevision
    FormFrame(
        title = end?.title ?: model.title,
        mainText = when {
            end != null -> "Done"
            goesOn -> null
            else -> model.mainText
        },
        onMain = end?.onDone ?: model.form.onSave,
        onClose = end?.onDone ?: model.onClose,
        hasChanges = if (end == null) model.isUnsaved else end.secret != null && !isCopied,
        isBusy = model.form.isBusy,
        modifier = modifier,
        onBack = model.onBack.takeIf { end == null },
        progress = (model.index + 1 to model.count).takeIf { model.count > 1 && end == null },
        question = SHOWN_AGAIN.takeIf { end != null },
        page = if (end == null) model.index else Int.MAX_VALUE,
        answer = if (end == null) model.answer else null,
    ) {
        if (end == null) {
            key(model.index) { Step(model, goesOn) }
        } else {
            LastPage(end, onSecretCopy = { isCopied = true })
        }
    }
}

@Composable
private fun Step(
    model: StepsModel,
    goesOn: Boolean,
) = Column(verticalArrangement = Arrangement.spacedBy(fieldSpace)) {
    val isWhole = LocalFormFrame.current?.openRow == null
    // All fields of a form with one step are explained by its title.
    if (isWhole && model.form.title != model.title) {
        Text(
            text = model.form.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
    }
    FormFields(model.form, onChoose = model.form.onSave.takeIf { goesOn })
}

private val StepsModel.answer: (@Composable () -> Unit)?
    get() {
        val problem = problem ?: return form.answer
        return { Problem(problem, onSolve, onSkip) }
    }

@Composable
private fun Problem(
    problem: StepProblem,
    onSolve: (() -> Unit)?,
    onSkip: (() -> Unit)?,
) = FormProblem(problem.text) {
    val backText = problem.backText
    val skipText = problem.skipText
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        if (backText != null && onSolve != null) FormButton(backText, onSolve, Modifier.takesFormFocus())
        if (skipText != null && onSkip != null) FormButton(skipText, onSkip, Modifier.takesFormFocus())
    }
}

/** Something that is only shown now, like a key. It never is in logs or in what is saved of the screen. */
@Composable
private fun LastPage(
    end: StepsEnd,
    onSecretCopy: () -> Unit,
) = Column(
    modifier = Modifier.fillMaxWidth(),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(Space.m),
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SuccessColor, modifier = Modifier.size(44.dp))
    Text(end.text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    end.link?.let { LinkContent(it, end.title, end.hasQr) }
    end.secret?.let { secret ->
        // Nothing can be copied on a TV.
        if (isTelevision) QrText(secret, "QR code of the secret", null, "Scan it to copy it on your phone.")
        CopyValue(secret, isSecret = true, end.title, onCopy = onSecretCopy)
    }
}

/** For the middle of a column. */
@Composable
internal fun ColumnScope.LinkContent(
    link: String,
    title: String,
    hasQr: Boolean,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    if (hasQr || isTelevision) {
        QrCodeImage(link, "QR code of the link", Modifier.size(if (isTelevision) 150.dp else 220.dp).codeFrame())
    }
    CopyValue(link, isSecret = false, title, onCopy = {})
}

private val COPIED_FOR = 2.seconds

@Composable
private fun ColumnScope.CopyValue(
    text: String,
    isSecret: Boolean,
    title: String,
    onCopy: () -> Unit,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val copy = rememberSecretCopying()
    val sharing = rememberLinkSharing().takeIf { !isSecret }
    var copies by remember { mutableIntStateOf(0) }
    var isCopied by remember { mutableStateOf(false) }
    LaunchedEffect(copies) {
        if (copies == 0) return@LaunchedEffect
        isCopied = true
        delay(COPIED_FOR)
        isCopied = false
    }
    val content = @Composable {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.Center,
            color = colors.onSurface,
        )
    }
    // Nothing can be selected with a remote control, which would only stop here.
    Box(Modifier.padding(horizontal = Space.xs)) { if (isTelevision) content() else SelectionContainer { content() } }
    if (copy == null || isTelevision) return
    FormButton(
        text = if (isCopied) "Copied" else "Copy",
        onClick = {
            copy(text)
            copies += 1
            onCopy()
        },
        icon = Icons.Rounded.ContentCopy,
        modifier = Modifier.fillMaxWidth().takesFormFocus(),
    )
    // On computers it would only copy the link as well.
    if (sharing != null && sharing.confirmation == null) {
        FormButton(sharing.label, { sharing.share(title, text) }, Modifier.fillMaxWidth().takesFormFocus(), icon = Icons.Rounded.Share)
    }
}
