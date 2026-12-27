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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import anystream.models.api.SettingOption
import anystream.presentation.server.FileNamePlaceholder
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.SettingControl
import anystream.ui.components.FieldText
import anystream.ui.components.rememberFieldText
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.windowSize

private const val CUSTOM = "Custom"

/** How files are named: one of the patterns to start with, or an own one with placeholders. */
@Composable
internal fun FileNameInput(
    control: SettingControl.FileName,
    onChange: (String) -> Unit,
    name: String,
    end: FieldEnd,
    modifier: Modifier = Modifier,
    error: String? = null,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    val preset = control.presets.find { it.value == control.pattern }
    var isCustom by rememberSaveable { mutableStateOf(preset == null) }
    var isTyping by remember { mutableStateOf(false) }
    val isTelevision = LocalKeyFocus.current.isTelevision
    // The keyboard leaves no room for more than the field and its example.
    val isTight = isTyping && windowSize == WindowSize.COMPACT && !isTelevision
    if (control.presets.isNotEmpty() && !isTight) {
        OptionList(
            options = control.presets + SettingOption(CUSTOM, CUSTOM),
            selected = if (isCustom) CUSTOM else preset?.value,
            onChoose = { value ->
                isCustom = value == CUSTOM
                if (!isCustom) onChange(value)
            },
            examples = if (preset == null || isCustom) emptyMap() else mapOf(preset.value to control.example.orEmpty()),
        )
    }
    val problem = error ?: control.error
    when {
        !isCustom -> {
            problem?.let { FieldError(it) }
        }

        isTelevision -> {
            Text(control.pattern, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
            FileExample(control.example, problem)
            if (LocalFormServer.current?.link == null) {
                FieldHelp("Write it on your phone or computer. Your pattern is used here as soon as it is saved.")
            }
            PhoneCode(title = "Write it on your phone or computer", text = "Your pattern is used here as soon as it is saved.")
        }

        else -> {
            val text = rememberFieldText(control.pattern, onChange)
            TextInput(
                text = text,
                onValueChange = onChange,
                name = name,
                end = end,
                keyboard = FieldKind.PATH.keyboard(end.action),
                error = problem,
                isMono = true,
                modifier = Modifier.onFocusChanged { isTyping = it.hasFocus },
            )
            FileExample(control.example, problem)
            Placeholders(control, text, isTight)
        }
    }
}

@Composable
private fun FileExample(
    example: String?,
    problem: String?,
) {
    if (problem != null) {
        FieldError(problem)
    } else if (!example.isNullOrEmpty()) {
        Text(
            text = example,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** Each is put where the cursor is. */
@Composable
private fun Placeholders(
    control: SettingControl.FileName,
    text: FieldText,
    isTight: Boolean,
) {
    fun insert(placeholder: FileNamePlaceholder) = text.state.edit { replace(selection.min, selection.max, placeholder.token) }
    if (isTight) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            control.placeholders.flatMap { it.placeholders }.forEach { key(it.token) { PlaceholderChip(it) { insert(it) } } }
        }
        return
    }
    control.placeholders.forEach { group ->
        FieldLabel(group.label, Modifier.padding(top = Space.xs))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            group.placeholders.forEach { key(it.token) { PlaceholderChip(it) { insert(it) } } }
        }
    }
}

/** Doesn't take the focus from the field when it is touched, or the keyboard would close. */
@Composable
private fun PlaceholderChip(
    placeholder: FileNamePlaceholder,
    onClick: () -> Unit,
) {
    val hasKeys = LocalKeyFocus.current.isShown
    PressSurface(
        pressModifier = Modifier
            .clickable(role = Role.Button, onClickLabel = "Insert", onClick = onClick)
            .semantics { contentDescription = "${placeholder.token}, ${placeholder.meaning}" },
        modifier = Modifier.focusProperties { canFocus = hasKeys },
        shape = FieldCorners,
        color = OptionColor,
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = placeholder.token,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = Space.s, vertical = 10.dp),
        )
    }
}
