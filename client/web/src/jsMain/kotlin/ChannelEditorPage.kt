/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import anystream.components.IconButton
import anystream.components.settings.FooterButton
import anystream.presentation.livetv.ClockText
import anystream.presentation.livetv.EditorButton
import anystream.presentation.livetv.EditorField
import anystream.presentation.livetv.EditorLine
import anystream.presentation.livetv.EditorTab
import anystream.presentation.livetv.Television
import anystream.presentation.livetv.TemplateCard
import anystream.presentation.livetv.editorLines
import anystream.presentation.livetv.openTab
import anystream.presentation.livetv.save
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

private val hexColor = Regex("#[a-fA-F0-9]{6}")
private const val FALLBACK_COLOR = "#683048"

/** All channels, or the one that is changed. */
@Composable
internal fun ChannelEditorPage(
    tv: Television,
    clock: ClockText,
) {
    val draft = tv.draft
    Div({ classes("as-page-header") }) {
        IconButton("bi-chevron-left", "Back", tooltipPlacement = "bottom") { tv.goBack() }
        H1 { Text(draft?.title ?: "Channels") }
        if (draft != null) {
            Div({ classes("as-page-actions") }) {
                FooterButton("Cancel", isEnabled = !tv.isBusy, onClick = tv::goBack)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Button)
                    if (tv.isBusy) disabled()
                    onClick { tv.save() }
                }) {
                    if (tv.isBusy) Span({ classes("spinner-border", "spinner-border-sm") })
                    Text("Save")
                }
            }
        }
    }
    Div({ classes("as-list-body") }) {
        if (draft != null) {
            Div({
                classes("as-tv-buttons")
                attr("role", "group")
                attr("aria-label", "Part of the channel")
            }) {
                EditorTab.entries.forEach { tab ->
                    key(tab) { LineButton(EditorButton(tab.label, tab == draft.tab) { tv.openTab(tab) }) }
                }
            }
        }
        Div({ classes("as-tv-editor") }) {
            tv.editorLines(clock).forEach { line -> key(line.key) { Line(line) } }
        }
    }
}

@Composable
private fun Line(line: EditorLine) {
    Div({ classes("as-tv-line") }) {
        if (line.isHeading) {
            H2 { Text(line.text) }
        } else if (line.text.isNotEmpty()) {
            Div { Text(line.text) }
        }
        line.detail?.let { Div({ classes("as-tv-detail") }) { Text(it) } }
        line.field?.let { Field(it, fieldId = "tv-${line.key.replace(' ', '-')}") }
        if (line.cards.isNotEmpty()) Div({ classes("as-tv-cards") }) { line.cards.forEach { key(it.id) { Card(it) } } }
        if (line.buttons.isNotEmpty()) {
            Div({ classes("as-tv-buttons") }) { line.buttons.forEachIndexed { index, button -> key(index) { LineButton(button) } } }
        }
    }
}

@Composable
private fun LineButton(button: EditorButton) {
    val isOn = button.isOn
    Button({
        classes(
            when {
                isOn != null -> "as-chip"
                button.isMain -> "as-btn-primary"
                else -> "as-btn-secondary"
            },
        )
        type(ButtonType.Button)
        if (isOn != null) attr("aria-pressed", isOn.toString())
        if (button.spoken != button.label) attr("aria-label", button.spoken)
        onClick { button.onClick() }
    }) { Span { Text(button.label) } }
}

@Composable
private fun Field(
    field: EditorField,
    fieldId: String,
) {
    Label(forId = fieldId) { Text(field.label) }
    Input(InputType.Text) {
        id(fieldId)
        classes("form-control")
        value(field.value)
        onInput { field.onChange(it.value) }
        onKeyDown { if (it.key == "Enter") field.onDone() }
    }
}

@Composable
private fun Card(card: TemplateCard) {
    Button({
        classes("as-tv-card")
        type(ButtonType.Button)
        attr("style", "background: ${card.color.takeIf(hexColor::matches) ?: FALLBACK_COLOR}")
        onClick { card.onClick() }
    }) {
        ChannelMark(card.logo, card.initials)
        Div({ classes("as-tv-title") }) { Text(card.name) }
        Div({ classes("as-tv-detail") }) { Text(card.subtitle) }
    }
}
