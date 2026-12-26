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
package anystream.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.KeyboardActionScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction

/**
 * An outlined field for passwords. The one of Material can't be read-only, which [TextFieldKeys] needs.
 *
 * @param accepts whether the text can be changed to this one.
 * @param keyboardActions only Done is used.
 */
@Composable
internal fun SecretTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: @Composable () -> Unit,
    isError: Boolean,
    readOnly: Boolean,
    obfuscation: TextObfuscationMode,
    accepts: (String) -> Boolean,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    textStyle: TextStyle,
    shape: Shape,
    colors: TextFieldColors,
    modifier: Modifier = Modifier,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
) {
    val text = rememberFieldText(value, onValueChange)
    val currentAccepts by rememberUpdatedState(accepts)
    val inputTransformation = remember {
        InputTransformation { if (!currentAccepts(asCharSequence().toString())) revertAllChanges() }
    }
    val interactionSource = remember { MutableInteractionSource() }
    val labelHeight = MaterialTheme.typography.bodySmall.lineHeight
    // Half of the label is above the border.
    val labelSpace = with(LocalDensity.current) { labelHeight.toDp() / 2 }
    CompositionLocalProvider(LocalTextSelectionColors provides colors.textSelectionColors) {
        BasicSecureTextField(
            state = text.state,
            modifier = modifier
                .semantics(mergeDescendants = true) {
                    if (isError) error("Invalid input")
                    // Otherwise screen readers get the password.
                    if (obfuscation != TextObfuscationMode.Visible) editableText = AnnotatedString("•".repeat(text.state.text.length))
                }.padding(top = labelSpace)
                .defaultMinSize(OutlinedTextFieldDefaults.MinWidth, OutlinedTextFieldDefaults.MinHeight),
            readOnly = readOnly,
            inputTransformation = inputTransformation,
            textStyle = textStyle.copy(color = if (isError) colors.errorTextColor else colors.focusedTextColor),
            keyboardOptions = keyboardOptions,
            onKeyboardAction = KeyboardActionHandler { performDefaultAction ->
                // What was typed last can still be on its way.
                text.report(onValueChange)
                val onDone = keyboardActions.onDone
                if (keyboardOptions.imeAction == ImeAction.Done && onDone != null) {
                    DefaultAction(performDefaultAction).onDone()
                } else {
                    performDefaultAction()
                }
            },
            interactionSource = interactionSource,
            cursorBrush = SolidColor(if (isError) colors.errorCursorColor else colors.cursorColor),
            decorator = OutlinedTextFieldDefaults.decorator(
                state = text.state,
                enabled = true,
                lineLimits = TextFieldLineLimits.SingleLine,
                outputTransformation = null,
                interactionSource = interactionSource,
                label = { label() },
                leadingIcon = leadingIcon,
                trailingIcon = trailingIcon,
                isError = isError,
                colors = colors,
                container = {
                    OutlinedTextFieldDefaults.Container(
                        enabled = true,
                        isError = isError,
                        interactionSource = interactionSource,
                        colors = colors,
                        shape = shape,
                    )
                },
            ),
            textObfuscationMode = obfuscation,
        )
    }
}

private class DefaultAction(
    private val perform: () -> Unit,
) : KeyboardActionScope {
    override fun defaultKeyboardAction(imeAction: ImeAction) = perform()
}

/** Connects the [state] of a field with a text that is kept outside of it. */
@Stable
private class FieldText(
    value: String,
) {
    val state = TextFieldState(value)

    /** What both sides knew last. The value from outside is behind while the user types and must not replace the newer text then. */
    private var known = value

    fun show(value: String) {
        if (value == known) return
        known = value
        if (!state.text.contentEquals(value)) state.setTextAndPlaceCursorAtEnd(value)
    }

    fun report(onValueChange: (String) -> Unit) {
        val text = state.text.toString()
        if (text == known) return
        known = text
        onValueChange(text)
    }
}

/** Isn't saved with the screen, unlike the state that Compose remembers. Passwords must not be written to the disk. */
@Composable
private fun rememberFieldText(
    value: String,
    onValueChange: (String) -> Unit,
): FieldText {
    val text = remember { FieldText(value) }
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    SideEffect { text.show(value) }
    LaunchedEffect(text) {
        snapshotFlow { text.state.text.toString() }.collect { text.report(currentOnValueChange) }
    }
    return text
}
