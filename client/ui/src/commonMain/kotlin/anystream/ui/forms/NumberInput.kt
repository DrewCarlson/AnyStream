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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import anystream.client.findNumberStyle
import anystream.models.api.SettingOption
import anystream.models.api.SettingUnit
import anystream.presentation.settings.pages.OTHER_AMOUNT
import anystream.presentation.settings.pages.SettingAmount
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.ui.components.rememberFieldText
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus

/** By how often a held button has repeated: 5 after the first number and 10 after the second one. */
private const val FIVES_AFTER = 5
private const val TENS_AFTER = 15

private fun stepAfter(repeats: Int): Int =
    when {
        repeats < FIVES_AFTER -> 1
        repeats < TENS_AFTER -> 5
        else -> 10
    }

/** Useful numbers, and a field for any other after "Other…". */
@Composable
internal fun NumberInput(
    control: SettingControl.Number,
    onInput: (SettingInput) -> Unit,
    name: String,
    end: FieldEnd,
    modifier: Modifier = Modifier,
    error: String? = null,
    onChoose: () -> Unit = {},
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    var hasPressedOther by remember { mutableStateOf(false) }
    if (control.choices.isNotEmpty()) {
        OptionList(
            // The field below is what "Other…" opens, so it has no value.
            options = control.choices + SettingOption(OTHER_AMOUNT, OTHER_AMOUNT),
            selected = control.selected ?: OTHER_AMOUNT,
            onChoose = { value ->
                if (value == OTHER_AMOUNT) {
                    hasPressedOther = true
                    if (control.amount == null) onInput(SettingInput.Amounts(control.other))
                } else {
                    hasPressedOther = false
                    onInput(SettingInput.Values(value))
                    onChoose()
                }
            },
        )
    }
    control.amount?.let { amount ->
        AmountInput(
            amount = amount,
            onChange = { onInput(SettingInput.Amounts(it)) },
            units = control.units,
            unit = control.unit,
            name = name,
            end = end,
            error = error,
            isTypedNext = hasPressedOther && !LocalKeyFocus.current.isTelevision,
        )
    }
}

/**
 * @param unit next to the field when there is none to choose.
 * @param isTypedNext opens the keyboard, and what is typed replaces the number.
 */
@Composable
internal fun AmountInput(
    amount: SettingAmount,
    onChange: (SettingAmount) -> Unit,
    units: List<SettingUnit>,
    unit: String?,
    name: String,
    end: FieldEnd,
    modifier: Modifier = Modifier,
    error: String? = null,
    isTypedNext: Boolean = false,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val numbers = remember { findNumberStyle() }
    val onValueChange = { value: String -> onChange(amount.copy(text = value)) }
    val text = rememberFieldText(amount.text, onValueChange)
    val field = remember { FocusRequester() }
    LaunchedEffect(isTypedNext) {
        if (!isTypedNext) return@LaunchedEffect
        field.requestFocus()
        text.state.edit { selection = TextRange(0, length) }
    }

    // Held buttons are quicker than the model.
    fun change(steps: Int) {
        val present = numbers.parse("${text.state.text}") ?: 0.0
        text.state.setTextAndPlaceCursorAtEnd(numbers.formatInput((present + steps).coerceAtLeast(0.0)))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
        if (isTelevision) StepButton(Icons.Rounded.Remove, "Less") { change(-it) }
        TextInput(
            text = text,
            onValueChange = onValueChange,
            name = name,
            end = end,
            keyboard = numberKeyboard(end.action),
            error = error,
            hasClear = false,
            modifier = Modifier.focusRequester(field).width(if (isTelevision) 110.dp else 130.dp),
        )
        if (isTelevision) StepButton(Icons.Rounded.Add, "More") { change(it) }
        if (unit != null) {
            Text(unit, style = MaterialTheme.typography.bodyLarge, color = detailColor, modifier = Modifier.padding(start = Space.xxs))
        }
    }
    if (units.isNotEmpty()) {
        Segments(
            options = units.map { SettingOption(it.name, it.plural) },
            selected = amount.unit?.name,
            onChoose = { chosen -> onChange(amount.copy(unit = units.first { it.name == chosen })) },
        )
    }
}

/** Goes on while OK is held, in larger steps after a while. */
@Composable
private fun StepButton(
    icon: ImageVector,
    label: String,
    onStep: (Int) -> Unit,
) {
    var repeats by remember { mutableIntStateOf(0) }
    PressSurface(
        pressModifier = Modifier
            .onPreviewKeyEvent { event ->
                val isOk = event.key == Key.DirectionCenter || event.key == Key.Enter
                when {
                    !isOk -> {
                        false
                    }

                    event.type == KeyEventType.KeyDown -> {
                        onStep(stepAfter(repeats))
                        repeats += 1
                        true
                    }

                    else -> {
                        repeats = 0
                        true
                    }
                }
            }.clickable(role = Role.Button) { onStep(1) }
            .semantics { contentDescription = label },
        shape = FieldCorners,
        color = ButtonColor,
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        }
    }
}
