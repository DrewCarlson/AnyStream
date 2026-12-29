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
package anystream.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import anystream.presentation.account.TwoStepModel
import anystream.presentation.account.TwoStepState
import anystream.ui.components.QrCodeImage
import anystream.ui.forms.ClosingQuestion
import anystream.ui.forms.FieldEnd
import anystream.ui.forms.FieldLabel
import anystream.ui.forms.FormAction
import anystream.ui.forms.FormFields
import anystream.ui.forms.FormFrame
import anystream.ui.forms.FormProblem
import anystream.ui.forms.TextInput
import anystream.ui.forms.answer
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.pages.OpenRow
import anystream.ui.settings.pages.REQUIRED
import anystream.ui.settings.pages.rememberReturningFocus
import anystream.ui.settings.pages.secretRow
import anystream.ui.settings.pages.smallForm
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus

private const val CODE_GROUP = 4
private const val LABEL = "Two-step login"
private const val CODE_LABEL = "Code from the app"

/** Two-step login in the settings, everything about it is in one sheet. */
@Composable
internal fun TwoStepRow(
    model: TwoStepModel,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    val state = model.state ?: return
    if (state == TwoStepState.FailedToLoad) return RetryMessage("Couldn't load two-step login.", model.onRetry, isFirst = isFirst)
    var isOpen by rememberSaveable { mutableStateOf(false) }
    // Turning it off has nothing more to show.
    var wasOn by remember { mutableStateOf(state is TwoStepState.On) }
    LaunchedEffect(state) {
        if (wasOn && state == TwoStepState.Off) isOpen = false
        wasOn = state is TwoStepState.On
    }
    val isStarted = state is TwoStepState.Confirming || state is TwoStepState.RecoveryCodes
    val focus = rememberReturningFocus(isOpen || isStarted)
    OpenRow(
        title = LABEL,
        onClick = { isOpen = true },
        value = if (state is TwoStepState.On || state is TwoStepState.RecoveryCodes) "On" else "Off",
        isFirst = isFirst,
        modifier = modifier.focusRequester(focus),
    )
    if (!isOpen && !isStarted) return
    TwoStepSheet(model, state) {
        isOpen = false
        // It also forgets what went wrong.
        if (isStarted || model.error != null) model.onClose()
    }
}

@Composable
private fun TwoStepSheet(
    model: TwoStepModel,
    state: TwoStepState,
    onClose: () -> Unit,
) {
    when (state) {
        TwoStepState.FailedToLoad -> {}

        TwoStepState.Off -> {
            TwoStepPassword(model, null, "Set up", model.onStartSetup, onClose)
        }

        is TwoStepState.On -> {
            TwoStepPassword(model, state, "New recovery codes", model.onReplaceRecoveryCodes, onClose)
        }

        is TwoStepState.Confirming -> {
            TwoStepCode(model, state, onClose)
        }

        is TwoStepState.RecoveryCodes -> {
            TwoStepCodes(state, onClose)
        }
    }
}

/** @param on null while it is off. */
@Composable
private fun TwoStepPassword(
    model: TwoStepModel,
    on: TwoStepState.On?,
    mainText: String,
    onMain: (String) -> Unit,
    onClose: () -> Unit,
) {
    // Never in the saved state.
    var password by remember { mutableStateOf("") }
    var hasTried by remember { mutableStateOf(false) }
    var errorCount by remember { mutableIntStateOf(0) }

    fun run(action: (String) -> Unit) {
        hasTried = true
        if (password.isEmpty()) errorCount += 1 else action(password)
    }

    val form = smallForm(
        id = "two-step",
        title = LABEL,
        help = if (on == null) {
            "When you sign in with your password, you'll also enter a code from an authenticator app on your phone."
        } else {
            "Recovery codes left: ${on.recoveryCodesLeft}"
        },
        rows = listOf(
            secretRow("password", "Your password", password, REQUIRED.takeIf { hasTried && password.isEmpty() }) { password = it },
        ),
        mainText = mainText,
        onMain = { run(onMain) },
        onClose = onClose,
        isBusy = model.isBusy,
        error = model.error,
        errorCount = errorCount,
    )
    FormFrame(
        title = LABEL,
        mainText = mainText,
        onMain = form.onSave,
        onClose = onClose,
        // A password alone is no work that could be lost.
        hasChanges = false,
        isBusy = model.isBusy,
        second = if (on == null) null else FormAction("Turn off") { run(model.onDisable) },
        answer = form.answer,
    ) { FormFields(form, hasLabel = true) }
}

@Composable
private fun TwoStepCode(
    model: TwoStepModel,
    state: TwoStepState.Confirming,
    onClose: () -> Unit,
) {
    var code by remember { mutableStateOf("") }
    val submit = { if (code.isNotBlank()) model.onConfirmSetup(code) }
    FormFrame(LABEL, "Turn on", submit, onClose, hasChanges = true, isBusy = model.isBusy) {
        SetupKey(state, Modifier.fillMaxWidth())
        FieldLabel(CODE_LABEL, Modifier.padding(top = Space.l))
        TextInput(
            value = code,
            onValueChange = { code = it },
            name = CODE_LABEL,
            end = FieldEnd(hasNext = false, onDone = submit),
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        )
        model.error?.let { FormProblem(it, Modifier.padding(top = Space.m)) }
    }
}

@Composable
private fun TwoStepCodes(
    state: TwoStepState.RecoveryCodes,
    onClose: () -> Unit,
) = FormFrame(
    title = "Recovery codes",
    mainText = "I've saved them",
    onMain = onClose,
    onClose = onClose,
    hasChanges = true,
    isBusy = false,
    question = ClosingQuestion(
        title = "Have you saved the codes?",
        text = "They won't be shown again.",
        stay = "Go back",
        leave = "I've saved them",
    ),
) { CodeList(state, Modifier.fillMaxWidth()) }

@Composable
internal fun CopyableText(text: String) {
    val content = @Composable { Text(text, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace) }
    // Nothing can be selected with a remote control, which would only stop here.
    if (LocalKeyFocus.current.isTelevision) content() else SelectionContainer { content() }
}

/** What the authenticator app needs. */
@Composable
private fun SetupKey(
    state: TwoStepState.Confirming,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text("Scan this with your authenticator app, or enter the key there.", style = MaterialTheme.typography.bodyMedium)
        QrCodeImage(
            content = state.uri,
            contentDescription = "QR code for your authenticator app",
            modifier = Modifier
                .size(220.dp)
                .background(Color.White, Corners.large)
                .padding(Space.s),
        )
        CopyableText(state.secret.chunked(CODE_GROUP).joinToString(" "))
    }
}

@Composable
private fun CodeList(
    state: TwoStepState.RecoveryCodes,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(
            text = "Two-step login is on. Save these recovery codes now because you won't see them again. " +
                "Each one lets you sign in once without your phone.",
            style = MaterialTheme.typography.bodyMedium,
        )
        CopyableText(state.codes.joinToString("\n"))
    }
}
