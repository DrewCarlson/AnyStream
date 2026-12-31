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
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.presentation.settings.pages.FieldKind
import anystream.ui.components.FieldText
import anystream.ui.components.SecretInput
import anystream.ui.components.TextFieldKeys
import anystream.ui.components.rememberFieldText
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.ComposePlatform
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.composePlatform

private val FIELD_HEIGHT = 52.dp

/** A field with several lines scrolls after them. */
private const val LINES_MAX = 6

/** What a key at the end of the keyboard does. */
internal class FieldEnd(
    /** Whether another field follows. */
    val hasNext: Boolean,
    /** Presses the main button. */
    val onDone: () -> Unit,
) {
    /** A computer goes on with Tab, there Enter always presses the main button. */
    val action: ImeAction get() = if (hasNext && composePlatform != ComposePlatform.DESKTOP) ImeAction.Next else ImeAction.Done
}

/** The keyboard that fits to what is typed. */
internal fun FieldKind.keyboard(action: ImeAction): KeyboardOptions =
    when (this) {
        FieldKind.TEXT -> {
            KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = action)
        }

        FieldKind.URL -> {
            KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Uri, action)
        }

        FieldKind.USERNAME, FieldKind.PATH -> {
            KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Text, action)
        }

        FieldKind.PIN -> {
            KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.NumberPassword, action)
        }
    }

internal fun numberKeyboard(action: ImeAction) = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = action)

@Composable
internal fun fieldTextStyle(isMono: Boolean = false): TextStyle {
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = FIELD_TEXT_SIZE, color = colors.onSurface)
    return if (isMono) style.copy(fontFamily = FontFamily.Monospace) else style
}

/** @param lines how many it shows without a text. With more than one, Enter begins a new line. */
@Composable
internal fun TextInput(
    value: String,
    onValueChange: (String) -> Unit,
    name: String,
    end: FieldEnd,
    keyboard: KeyboardOptions,
    modifier: Modifier = Modifier,
    error: String? = null,
    example: String? = null,
    maxLength: Int? = null,
    isMono: Boolean = false,
    hasClear: Boolean = true,
    contentType: ContentType? = null,
    lines: Int = 1,
) = TextInput(
    text = rememberFieldText(value, onValueChange),
    onValueChange = onValueChange,
    name = name,
    end = end,
    keyboard = keyboard,
    modifier = modifier,
    error = error,
    example = example,
    maxLength = maxLength,
    isMono = isMono,
    hasClear = hasClear,
    contentType = contentType,
    lines = lines,
)

/**
 * @param name for screen readers.
 * @param text for something that changes the text at the cursor, see [rememberFieldText].
 */
@Composable
internal fun TextInput(
    text: FieldText,
    onValueChange: (String) -> Unit,
    name: String,
    end: FieldEnd,
    keyboard: KeyboardOptions,
    modifier: Modifier = Modifier,
    error: String? = null,
    example: String? = null,
    maxLength: Int? = null,
    isMono: Boolean = false,
    hasClear: Boolean = true,
    contentType: ContentType? = null,
    lines: Int = 1,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    TextFieldKeys { keys, isReadOnly ->
        BasicTextField(
            state = text.state,
            modifier = modifier
                .takesFormFocus()
                // Up and Down lead to the other lines.
                .then(if (lines > 1) Modifier else keys)
                .fillMaxWidth()
                .semantics {
                    contentDescription = name
                    if (error != null) error(error)
                    if (contentType != null) this.contentType = contentType
                },
            readOnly = isReadOnly,
            inputTransformation = maxLength?.let { InputTransformation.maxLengthReject(it) },
            textStyle = fieldTextStyle(isMono),
            keyboardOptions = keyboard,
            onKeyboardAction = KeyboardActionHandler { performDefaultAction ->
                // What was typed last can still be on its way.
                text.report(onValueChange)
                if (keyboard.imeAction == ImeAction.Done || keyboard.imeAction == ImeAction.Search) end.onDone() else performDefaultAction()
            },
            lineLimits = if (lines > 1) TextFieldLineLimits.MultiLine(lines, LINES_MAX) else TextFieldLineLimits.SingleLine,
            interactionSource = interactionSource,
            cursorBrush = SolidColor(Color.White),
            decorator = { field ->
                FieldBox(
                    isFocused = isFocused,
                    isWrong = error != null,
                    field = field,
                    example = example?.takeIf { text.state.text.isEmpty() },
                    isMono = isMono,
                ) {
                    // Keyboards of TVs have a key for it.
                    if (hasClear && isFocused && text.state.text.isNotEmpty() && !LocalKeyFocus.current.isTelevision) {
                        FormIconButton(Icons.Rounded.Cancel, "Clear", onClick = { text.state.clearText() }, Modifier.skippedByNextKey())
                    }
                }
            },
        )
    }
}

/** For a password, key or PIN, which can be looked at. */
@Composable
internal fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    name: String,
    end: FieldEnd,
    modifier: Modifier = Modifier,
    error: String? = null,
    isPin: Boolean = false,
    maxLength: Int? = null,
) {
    var isVisible by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    TextFieldKeys { keys, isReadOnly ->
        SecretInput(
            value = value,
            onValueChange = onValueChange,
            error = error,
            readOnly = isReadOnly,
            obfuscation = when {
                isVisible -> TextObfuscationMode.Visible
                composePlatform == ComposePlatform.DESKTOP || isPin -> TextObfuscationMode.Hidden
                else -> TextObfuscationMode.RevealLastTyped
            },
            accepts = { text -> (maxLength == null || text.length <= maxLength) && (!isPin || text.all { it in '0'..'9' }) },
            keyboardOptions = if (isPin) {
                FieldKind.PIN.keyboard(end.action)
            } else {
                KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Password, end.action)
            },
            keyboardActions = KeyboardActions(onDone = { end.onDone() }),
            textStyle = fieldTextStyle(),
            cursorColor = Color.White,
            interactionSource = interactionSource,
            modifier = modifier
                .takesFormFocus()
                .then(keys)
                .fillMaxWidth()
                .semantics { contentDescription = name },
        ) {
            TextFieldDecorator { field ->
                FieldBox(isFocused, isWrong = error != null, field) {
                    FormIconButton(
                        icon = if (isVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        label = if (isVisible) "Hide" else "Show",
                        onClick = { isVisible = !isVisible },
                        modifier = Modifier.skippedByNextKey(),
                    )
                }
            }
        }
    }
}

/** On phones the next key leads to the next field. A computer has no keyboard on its screen, there Tab leads to all buttons. */
@Composable
private fun Modifier.skippedByNextKey(): Modifier {
    val canFocus = composePlatform == ComposePlatform.DESKTOP || LocalKeyFocus.current.isTelevision
    return focusProperties { this.canFocus = canFocus }
}

/** @param example shown while nothing is typed. */
@Composable
private fun FieldBox(
    isFocused: Boolean,
    isWrong: Boolean,
    field: @Composable () -> Unit,
    example: String? = null,
    isMono: Boolean = false,
    end: @Composable RowScope.() -> Unit,
) {
    val border = when {
        isWrong -> colors.error
        isFocused -> Color.White
        else -> FieldBorder
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(FieldCorners)
            .background(FieldColor)
            .border(if (isFocused || isWrong) 2.dp else 1.dp, border, FieldCorners)
            .heightIn(min = FIELD_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = Space.xs)) {
            if (example != null) {
                Text(
                    text = example,
                    style = fieldTextStyle(isMono),
                    color = colors.onSurfaceVariant.copy(alpha = 0.6f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            field()
        }
        end()
    }
}
