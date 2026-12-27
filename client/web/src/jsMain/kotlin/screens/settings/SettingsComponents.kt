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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.*
import kotlin.random.Random

/** Settings that belong together. What they have in common ("On this device") is only said once, in [title] or [hint]. */
@Composable
internal fun SettingsGroup(
    title: String,
    hint: String? = null,
    content: @Composable () -> Unit,
) {
    val titleId = remember { "settings-${Random.nextInt(Int.MAX_VALUE)}" }
    Section({
        classes("as-settings-group")
        attr("aria-labelledby", titleId)
    }) {
        H3({ id(titleId) }) { Text(title) }
        if (hint != null) P({ classes("as-setting-hint") }) { Text(hint) }
        content()
    }
}

/**
 * A setting with its [control] at the end. The whole row is the label of the control, unless [isField] is false, which
 * is needed for buttons, links and more than one control. [hint] is for what [label] can't tell.
 */
@Composable
internal fun SettingRow(
    label: String,
    hint: String? = null,
    isField: Boolean = true,
    control: @Composable () -> Unit,
) {
    val row = @Composable {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(label) }
            if (hint != null) Div({ classes("as-setting-hint") }) { Text(hint) }
        }
        control()
    }
    if (isField) {
        Label(attrs = { classes("as-setting-row") }) { row() }
    } else {
        Div({ classes("as-setting-row") }) { row() }
    }
}

@Composable
fun SettingsSubheading(text: String) {
    H3({ classes("as-settings-subheading") }) { Text(text) }
}

@Composable
fun SettingsToggleRow(
    label: String,
    description: String? = null,
    checked: Boolean,
    isEnabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingRow(label, description) {
        SettingsToggle(checked = checked, isEnabled = isEnabled, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun SettingsToggle(
    checked: Boolean,
    isEnabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Span({
        classes("as-toggle")
        if (checked) classes("is-on")
    }) {
        CheckboxInput(checked = checked) {
            classes("as-toggle-input")
            if (!isEnabled) disabled()
            attr("role", "switch")
            attr("aria-checked", checked.toString())
            onChange { onCheckedChange(it.value) }
        }
        Span({ classes("as-toggle-thumb") })
    }
}
