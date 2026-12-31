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
package anystream.screens.settings.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.DialogFrame
import anystream.components.IconButton
import anystream.components.SegmentedControl
import anystream.components.activity.BiIcon
import anystream.components.settings.FooterButton
import anystream.components.settings.findWith
import anystream.components.settings.focusInPlace
import anystream.models.api.PolicyMissing
import anystream.presentation.policies.PolicyChoiceModel
import anystream.presentation.policies.PolicyImportance
import anystream.presentation.policies.PolicyItemModel
import anystream.presentation.policies.PolicyOptionModel
import anystream.presentation.policies.PolicyTextInput
import anystream.presentation.policies.label
import anystream.screens.DialogSelect
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.max
import org.jetbrains.compose.web.attributes.min
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** The button that opens an item, with its id. */
internal const val POLICY_ITEM = "data-policy-item"

/** The buttons of a choice, with what they do and its value. */
private const val CHOICE_BUTTON = "data-choice-button"
private const val UP = "up"
private const val DOWN = "down"
private const val REMOVE = "remove"

/** More need a search. */
private const val SHORT_LIST = 12

/** Of hundreds of languages, which are found by typing. */
private const val OPTIONS_SHOWN = 50

/** One item of a policy, with everything about it when it [isOpen]. */
@Composable
internal fun PolicyItemView(
    item: PolicyItemModel,
    isOpen: Boolean,
    onToggle: () -> Unit,
) {
    Li({ classes("as-policy-item") }) {
        Div({ classes("as-policy-item-row") }) {
            Button({
                classes("as-policy-item-main")
                attr("type", "button")
                attr("aria-expanded", isOpen.toString())
                attr(POLICY_ITEM, "${item.id}")
                onClick { onToggle() }
            }) {
                BiIcon("bi-chevron-right", listOf("as-row-chevron"))
                Span({ classes("as-setting-text") }) {
                    Span({ classes("as-setting-label") }) { Text(item.name) }
                    Span({ classes("as-setting-hint") }) { Text(item.summary) }
                    item.error?.let { Span({ classes("as-setting-problem") }) { Text(it) } }
                }
            }
            Div({ classes("as-policy-importance") }) {
                if (item.importance == null) Span({ classes("as-setting-value") }) { Text(item.importanceText) }
                SegmentedControl<PolicyImportance?>(
                    label = "Importance of ${item.name}",
                    options = PolicyImportance.entries.map { it to it.label },
                    selected = item.importance,
                ) { importance -> importance?.let(item.onImportance) }
            }
        }
        if (isOpen) ItemDetails(item)
    }
}

@Composable
private fun ItemDetails(item: PolicyItemModel) {
    var isAdding by remember { mutableStateOf(false) }
    Div({ classes("as-policy-panel") }) {
        P({ classes("as-setting-hint") }) { Text(item.help) }
        Choices(item)
        if (item.addable.isNotEmpty() || item.textInput != null) {
            Div({ classes("as-policy-more") }) {
                item.textInput?.let { key("text") { TextChoice(it) } }
                if (item.addable.isNotEmpty()) {
                    Button({
                        classes("as-entry-add")
                        attr("type", "button")
                        attr("aria-haspopup", "dialog")
                        onClick { isAdding = true }
                    }) {
                        BiIcon("bi-plus-lg")
                        Text("Add a choice")
                    }
                }
            }
        }
        Div({ classes("as-policy-fields") }) {
            // Newer servers can have others.
            DialogSelect(
                label = "If the first choice isn't there",
                options = PolicyMissing.entries.map<PolicyMissing, Pair<PolicyMissing?, String>> { it to it.label },
                selected = item.missing,
            ) { missing -> missing?.let(item.onMissing) }
            PointsField(item)
            FooterButton("Remove item", isDangerous = true, onClick = item.onRemove)
        }
    }
    if (isAdding) PolicyOptionsDialog("Add to ${item.name}", item.addable) { isAdding = false }
}

@Composable
private fun PointsField(item: PolicyItemModel) {
    var isTooMany by remember { mutableStateOf(false) }
    Label(null, { classes("as-dialog-field", "is-points") }) {
        Text("Points")
        Input(InputType.Number) {
            classes("form-control")
            min("0")
            max("${item.maxPoints}")
            value(item.points)
            // Not with each key, or 15 would be 1 in between.
            onChange { event ->
                val entered = event.value
                    ?.toDouble()
                    ?.takeUnless(Double::isNaN)
                    ?.toInt()
                isTooMany = entered != null && entered > item.maxPoints
                val points = entered?.coerceIn(0, item.maxPoints)
                event.target.value = "${points ?: item.points}"
                if (points != null && points != item.points) item.onPoints(points)
            }
        }
    }
    Span({
        classes("as-setting-hint", "as-policy-points-hint")
        attr("role", "status")
    }) { if (isTooMany) Text("${item.maxPoints} points is the most") }
}

@Composable
private fun Choices(item: PolicyItemModel) {
    var pressed by remember { mutableStateOf<String?>(null) }
    var moved by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }
    // Browsers take the focus from an element that moves.
    LaunchedEffect(item.choices.map { it.value }) {
        pressed?.let { document.body?.findWith(CHOICE_BUTTON, it)?.focusInPlace() }
        pressed = null
        item.choices.find { it.value == moved }?.let { status = "${it.name} is now number ${it.place}" }
        moved = null
    }
    Ol({ classes("as-policy-choices") }) {
        item.choices.forEachIndexed { index, choice ->
            key(choice.value) {
                Li({ if (choice.isNever) classes("is-never") }) {
                    ChoiceText(choice)
                    val canMove = item.choices.any { it.onMoveUp != null || it.onMoveDown != null }
                    if (canMove) {
                        listOf(UP to choice.onMoveUp, DOWN to choice.onMoveDown).forEach { (direction, onMove) ->
                            IconButton(
                                icon = "bi-arrow-$direction",
                                label = "Move ${choice.name} $direction",
                                attrs = {
                                    attr(CHOICE_BUTTON, "$direction ${choice.value}")
                                    // It keeps the focus when the choice arrives at the end.
                                    attr("aria-disabled", (onMove == null).toString())
                                },
                            ) {
                                if (onMove != null) {
                                    pressed = "$direction ${choice.value}"
                                    moved = choice.value
                                    onMove()
                                }
                            }
                        }
                    }
                    choice.onNever?.let { onNever ->
                        Button({
                            classes("as-btn-ghost", "as-policy-never")
                            attr("type", "button")
                            attr("aria-pressed", choice.isNever.toString())
                            attr("aria-label", "Never ${choice.name}")
                            onClick { onNever() }
                        }) { Text("Never") }
                    }
                    choice.onRemove?.let { onRemove ->
                        IconButton(
                            icon = "bi-x-lg",
                            label = "Remove ${choice.name}",
                            attrs = { attr(CHOICE_BUTTON, "$REMOVE ${choice.value}") },
                        ) {
                            val next = item.choices.getOrNull(index + 1) ?: item.choices.getOrNull(index - 1)
                            // The last one can't be removed.
                            pressed = next?.let { "${if (item.choices.size > 2) REMOVE else UP} ${it.value}" }
                            onRemove()
                        }
                    }
                }
            }
        }
    }
    Div({
        classes("visually-hidden")
        attr("role", "status")
    }) { Text(status) }
}

@Composable
private fun ChoiceText(choice: PolicyChoiceModel) {
    Span({ classes("as-policy-place") }) { Text(choice.place?.toString() ?: "–") }
    Span({ classes("as-setting-text") }) {
        Span({ classes("as-setting-label") }) { Text(choice.name) }
        choice.help?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
    }
}

/** For what nobody can choose from a list, like the name of a group. */
@Composable
private fun TextChoice(input: PolicyTextInput) {
    var text by remember { mutableStateOf("") }
    Form(attrs = {
        classes("as-policy-text")
        addEventListener("submit") {
            it.preventDefault()
            input.onAdd(text)
            text = ""
        }
    }) {
        Input(InputType.Text) {
            classes("form-control")
            value(text)
            placeholder(input.label)
            attr("aria-label", input.label)
            attr("autocomplete", "off")
            attr("autocapitalize", "off")
            attr("spellcheck", "false")
            onInput { text = it.value }
        }
        Button({
            classes("as-btn-secondary")
            attr("type", "submit")
            if (text.isBlank()) disabled()
        }) { Text("Add") }
    }
}

/** One of them is added at once. */
@Composable
internal fun PolicyOptionsDialog(
    title: String,
    options: List<PolicyOptionModel>,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val found = options.filter { it.name.contains(query.trim(), ignoreCase = true) }
    DialogFrame(title, onClose, attrs = { classes("as-form-dialog") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                H2({
                    attr("tabindex", "-1")
                    attr("autofocus", "")
                }) { Text(title) }
            }
            Div({ classes("as-form-body") }) {
                if (options.size > SHORT_LIST) {
                    Input(InputType.Search) {
                        classes("form-control", "as-value-search")
                        value(query)
                        placeholder("Search")
                        attr("aria-label", "Search")
                        attr("autocomplete", "off")
                        onInput { query = it.value }
                    }
                }
                Div({ classes("as-options") }) {
                    found.take(OPTIONS_SHOWN).forEach { option ->
                        key(option.id) {
                            Button({
                                classes("as-option")
                                attr("type", "button")
                                onClick {
                                    onClose()
                                    option.onSelect()
                                }
                            }) {
                                Span({ classes("as-setting-text") }) {
                                    Span({ classes("as-setting-label") }) { Text(option.name) }
                                    option.help?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
                                }
                            }
                        }
                    }
                }
                Div({ attr("role", "status") }) {
                    when {
                        found.isEmpty() -> P({ classes("as-setting-hint") }) { Text("Nothing found") }
                        found.size > OPTIONS_SHOWN -> P({ classes("as-setting-hint") }) { Text("Search to find more.") }
                    }
                }
            }
            Div({ classes("as-form-footer") }) { FooterButton("Cancel", onClick = onClose) }
        }
    }
}
