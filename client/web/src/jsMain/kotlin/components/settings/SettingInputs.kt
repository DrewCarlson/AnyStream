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
package anystream.components.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.Avatar
import anystream.components.IconButton
import anystream.components.activity.BiIcon
import anystream.models.UserPublic
import anystream.models.api.SettingOption
import anystream.models.api.SettingUnit
import anystream.models.api.formatSettingHours
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.OTHER_AMOUNT
import anystream.presentation.settings.pages.SettingAmount
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.name
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.RadioInput
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Small
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.Node

/** The value of [OTHER_AMOUNT], which no setting has. */
private const val OTHER = "other"
private const val PIN_LENGTH_MAX = 8
private const val HOURS_PER_DAY = 24
private val USUAL_HOURS = 1 to 7

/** Two options with texts that are this short stand side by side. */
private const val CARD_TEXT_LENGTH_MAX = 32

private var lastFieldId = 0

/** Ids for the control of a row and for the texts that belong to it. */
internal class FieldIds {
    private val prefix = "setting-${++lastFieldId}"
    val field = "$prefix-field"
    val label = "$prefix-label"
    val help = "$prefix-help"
    val error = "$prefix-error"
}

/** The name, help and error of the row, for whatever changes its value. */
internal fun AttrsScope<*>.describe(
    row: SettingRow,
    ids: FieldIds,
    isGroup: Boolean = false,
) {
    attr("aria-labelledby", ids.label)
    attr("aria-describedby", listOfNotNull(ids.help, ids.error.takeIf { row.error != null }).joinToString(" "))
    if (row.error != null) attr("aria-invalid", "true")
    if (row.isRequired) attr("aria-required", "true")
    if (row.isSaving) attr("aria-busy", "true")
    when {
        row.isEnabled -> Unit
        isGroup -> attr("aria-disabled", "true")
        else -> attr("disabled", "")
    }
}

/** Whether the [input] is what stands in the field. */
private fun SettingRow.isShowing(input: SettingInput): Boolean =
    when (val shown = control) {
        is SettingControl.Number -> input is SettingInput.Amounts && input.amounts.singleOrNull() == shown.amount
        is SettingControl.Text -> input is SettingInput.Values && input.values.singleOrNull() == shown.text
        is SettingControl.Secret -> input is SettingInput.Values && input.values.singleOrNull() == shown.entered
        else -> false
    }

/** Keeps what is typed until the field is left. Isn't a state, as an event can follow before anything is drawn again. */
private class Typing {
    var input: SettingInput? = null
        private set
    private var last: SettingInput? = null

    /** Whether the user is still there, although what had the focus can be gone after it was saved. */
    var isSavedWithKey = false

    fun type(
        row: SettingRow,
        input: SettingInput,
    ) {
        this.input = input
        last = input
        row.onEdit(input)
    }

    fun save(row: SettingRow) {
        // After a refusal the field can show what somebody else has saved, which isn't to be replaced then.
        val typed = input ?: last?.takeIf { row.error != null && row.isShowing(it) } ?: return
        input = null
        row.onSave(typed)
    }

    fun leave(row: SettingRow) {
        if (input != null) return save(row)
        // For example "Other…" without a number. What was wrong stays with the reason.
        if (row.error == null) row.onCancel()
    }

    fun cancel(row: SettingRow) {
        input = null
        last = null
        row.onCancel()
    }
}

/** Saves with Enter or when all of it is left, and Escape brings the saved value back. In a form the form does that. */
private fun AttrsScope<*>.saveWhenLeft(
    row: SettingRow,
    typing: Typing,
    isInForm: Boolean,
) {
    if (isInForm) return
    onKeyDown { event ->
        when {
            // While composing it only chooses one of the words that the keyboard offers.
            event.key == "Enter" && !event.isComposing && (event.target as? Element)?.tagName == "INPUT" -> {
                event.preventDefault()
                typing.isSavedWithKey = true
                typing.save(row)
            }

            event.key == "Escape" && (typing.input != null || row.error != null) -> {
                event.preventDefault()
                typing.cancel(row)
            }
        }
    }
    onFocusOut { event ->
        val next = event.relatedTarget as? Node
        if (next == null || (event.currentTarget as? Node)?.contains(next) != true) typing.leave(row)
    }
}

/** @param onOpen for a value that needs more space than the row has. */
@Composable
internal fun SettingInputField(
    row: SettingRow,
    ids: FieldIds,
    isInForm: Boolean,
    onOpen: () -> Unit,
) {
    fun choose(input: SettingInput) = if (isInForm) row.onEdit(input) else row.onSave(input)

    fun chooseValue(value: String) = choose(SettingInput.Values(value))
    when (val control = row.control) {
        null -> Span({
            classes("as-setting-loading", "as-shimmer")
            attr("role", "status")
            attr("aria-label", "Loading")
        })

        is SettingControl.Switch -> SwitchInput(control.isOn, { describe(row, ids) }) { chooseValue("$it") }

        is SettingControl.Choice -> if (control.examples.isEmpty() && control.people.isEmpty()) {
            SelectInput(control.options, control.selected, { describe(row, ids) }, ::chooseValue)
        } else {
            OptionList(row, ids, control.options, control.selected, control.examples, people = control.people, onSelect = ::chooseValue)
        }

        is SettingControl.Color -> ColorInput(row, ids, control, ::chooseValue)

        is SettingControl.Number -> NumberInput(row, ids, control, isInForm)

        is SettingControl.Hours -> HoursInput(row, ids, control, ::chooseValue)

        is SettingControl.Text -> TextInput(row, ids, control, isInForm)

        is SettingControl.Secret -> if (row.kind == FieldKind.PIN) {
            PinInput(row, ids, control, isInForm)
        } else {
            SecretInput(row, ids, control, isInForm)
        }

        is SettingControl.Choices -> if (isInForm && !control.isSearchable) {
            CheckList(control.options, control.selected, row.isEnabled, { describe(row, ids, isGroup = true) }) {
                row.onEdit(SettingInput.Values(it))
            }
        } else {
            val names = control.selected.map { value -> control.options.find { it.value == value }?.title ?: value }
            OpenButton(row, ids, names.joinToString(), onOpen)
        }

        is SettingControl.Entries -> if (isInForm) {
            EntryList(row, control, control.entries) { row.onEdit(SettingInput.Amounts(it)) }
        } else {
            OpenButton(row, ids, row.text.orEmpty(), onOpen)
        }

        is SettingControl.Folder -> OpenButton(row, ids, control.path.ifEmpty { control.none ?: "Choose a folder" }, onOpen)

        is SettingControl.FileName -> FileNameInput(row, ids, control)

        is SettingControl.Info -> Value(control.text)

        is SettingControl.Unsupported -> Value(control.text)

        // The whole row does something.
        SettingControl.Action, is SettingControl.Link -> Unit
    }
}

@Composable
private fun Value(text: String) {
    Span({ classes("as-setting-value") }) { Text(text) }
}

@Composable
internal fun SwitchInput(
    isOn: Boolean,
    attrs: AttrsScope<*>.() -> Unit,
    onChange: (Boolean) -> Unit,
) {
    Span({
        classes("as-toggle")
        if (isOn) classes("is-on")
    }) {
        CheckboxInput(checked = isOn) {
            classes("as-toggle-input")
            attr("role", "switch")
            attrs()
            onChange { onChange(it.value) }
        }
        Span({ classes("as-toggle-thumb") })
    }
}

@Composable
internal fun SelectInput(
    options: List<SettingOption>,
    selected: String,
    attrs: AttrsScope<*>.() -> Unit,
    onSelect: (String) -> Unit,
) {
    val shown = selected.takeIf { value -> options.any { it.value == value } }.orEmpty()
    val isMissing = options.none { it.value == shown }
    Select({
        classes("form-select")
        attrs()
        onChange { event ->
            val chosen = event.value ?: return@onChange
            // It can be refused, and then it is still the old one.
            event.target.value = shown
            onSelect(chosen)
        }
    }) {
        if (isMissing) {
            Option("", {
                attr("disabled", "")
                attr("hidden", "")
            }) { Text("Choose") }
        }
        options.forEach { option -> key(option.value) { Option(option.value) { Text(option.title) } } }
        DisposableEffect(shown, options) {
            scopeElement.value = shown
            onDispose { }
        }
    }
}

/** Options with a second line. */
@Composable
internal fun OptionList(
    row: SettingRow,
    ids: FieldIds,
    options: List<SettingOption>,
    selected: String?,
    examples: Map<String, String>,
    isMono: Boolean = false,
    people: Map<String, UserPublic> = emptyMap(),
    onSelect: (String) -> Unit,
) {
    val hasCards = options.size == 2 && people.isEmpty() && examples.values.all { it.length <= CARD_TEXT_LENGTH_MAX }
    Div({
        classes(if (hasCards) "as-option-cards" else "as-options")
        attr("role", "radiogroup")
        describe(row, ids, isGroup = true)
    }) {
        options.forEach { option ->
            key(option.value) {
                val isSelected = option.value == selected
                Label(attrs = {
                    classes("as-option")
                    if (isSelected) classes("is-selected")
                }) {
                    RadioInput(checked = isSelected) {
                        name(ids.field)
                        if (!row.isEnabled) disabled()
                        onChange { onSelect(option.value) }
                    }
                    people[option.value]?.let { Avatar(it.displayName, size = 32, color = it.avatarColor) }
                    Span({ classes("as-setting-text") }) {
                        Span({ classes("as-setting-label") }) { Text(option.title) }
                        examples[option.value]?.let { example ->
                            Small({
                                classes("as-setting-hint")
                                if (isMono) classes("is-mono")
                            }) { Text(example) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorInput(
    row: SettingRow,
    ids: FieldIds,
    control: SettingControl.Color,
    onSelect: (String) -> Unit,
) {
    Div({
        classes("as-colors")
        attr("role", "radiogroup")
        describe(row, ids, isGroup = true)
    }) {
        control.options.forEach { option ->
            key(option.value) {
                Label(attrs = {
                    classes("as-color")
                    title(option.title)
                    style { property("background", colorOf(option.value)) }
                }) {
                    RadioInput(checked = option.value == control.selected) {
                        name(ids.field)
                        attr("aria-label", option.title)
                        if (!row.isEnabled) disabled()
                        onChange { onSelect(option.value) }
                    }
                    BiIcon("bi-check-lg")
                }
            }
        }
    }
}

/** Without a color a profile has the gray one of [anystream.components.Avatar]. */
private fun colorOf(value: String): String = value.ifEmpty { "#2a2d34" }

@Composable
private fun NumberInput(
    row: SettingRow,
    ids: FieldIds,
    control: SettingControl.Number,
    isInForm: Boolean,
) {
    val typing = remember { Typing() }
    var field by remember { mutableStateOf<HTMLElement?>(null) }
    var isWanted by remember { mutableStateOf(false) }
    var group by remember { mutableStateOf<HTMLElement?>(null) }
    val amount = control.amount
    LaunchedEffect(amount == null) {
        if (amount == null && typing.isSavedWithKey && hasLostFocus) (group?.querySelector("select") as? HTMLElement)?.focusInPlace()
        typing.isSavedWithKey = false
    }
    LaunchedEffect(field, isWanted) {
        val shown = field
        if (isWanted && shown != null) {
            shown.focus()
            isWanted = false
        }
    }
    Span({
        classes("as-number")
        saveWhenLeft(row, typing, isInForm)
        ref {
            group = it
            onDispose { group = null }
        }
    }) {
        if (control.choices.isNotEmpty()) {
            SelectInput(
                options = control.choices + SettingOption(OTHER, OTHER_AMOUNT),
                selected = if (amount == null) control.selected.orEmpty() else OTHER,
                attrs = { describe(row, ids) },
            ) { value ->
                when {
                    value == OTHER -> {
                        isWanted = true
                        row.onEdit(SettingInput.Amounts(control.other))
                    }

                    isInForm -> {
                        row.onEdit(SettingInput.Values(value))
                    }

                    else -> {
                        typing.type(row, SettingInput.Values(value))
                        typing.save(row)
                    }
                }
            }
        }
        if (amount != null) {
            AmountInput(
                amount = amount,
                units = control.units,
                unit = control.unit,
                isEnabled = row.isEnabled,
                attrs = { describe(row, ids) },
                onField = { field = it },
            ) { typing.type(row, SettingInput.Amounts(it)) }
        }
    }
}

/** A number with its unit after it. */
@Composable
internal fun AmountInput(
    amount: SettingAmount,
    units: List<SettingUnit>,
    unit: String?,
    isEnabled: Boolean,
    attrs: AttrsScope<*>.() -> Unit,
    onField: (HTMLElement?) -> Unit = {},
    onChange: (SettingAmount) -> Unit,
) {
    // The unit can be chosen right after typing, before the new number is drawn.
    val latest = remember { arrayOf(amount) }
    latest[0] = amount

    fun change(next: SettingAmount) {
        latest[0] = next
        onChange(next)
    }
    // Isn't a number field, as those only accept the comma or the period, whatever the language of the browser is.
    Input(InputType.Text) {
        classes("form-control", "is-number")
        value(amount.text)
        attr("inputmode", "decimal")
        attr("autocomplete", "off")
        attrs()
        ref {
            onField(it)
            onDispose { onField(null) }
        }
        onInput { change(latest[0].copy(text = it.value)) }
    }
    val shownUnit = amount.unit
    when {
        units.size > 1 && shownUnit != null -> SelectInput(
            options = units.map { SettingOption(it.name, it.plural) },
            selected = shownUnit.name,
            attrs = {
                attr("aria-label", "Unit")
                if (!isEnabled) attr("disabled", "")
            },
        ) { name -> change(latest[0].copy(unit = SettingUnit.find(name))) }

        units.isNotEmpty() -> Span({ classes("as-unit") }) { Text(units.first().plural) }

        unit != null -> Span({ classes("as-unit") }) { Text(unit) }
    }
}

@Composable
private fun HoursInput(
    row: SettingRow,
    ids: FieldIds,
    control: SettingControl.Hours,
    onChange: (String) -> Unit,
) {
    val hours = control.hours
    Span({ classes("as-number") }) {
        SelectInput(
            options = listOf(SettingOption("", control.allDay), SettingOption(OTHER, "Between")),
            selected = if (hours == null) "" else OTHER,
            attrs = { describe(row, ids) },
        ) { onChange(if (it == OTHER) formatSettingHours(USUAL_HOURS.first, USUAL_HOURS.second) else "") }
        if (hours != null) {
            val (start, end) = hours
            HourInput("From", start, except = end, row.isEnabled) { onChange(formatSettingHours(it, end)) }
            Span({ classes("as-unit") }) { Text("to") }
            HourInput("Until", end, except = start, row.isEnabled) { onChange(formatSettingHours(start, it)) }
        }
    }
}

@Composable
private fun HourInput(
    label: String,
    hour: Int,
    except: Int,
    isEnabled: Boolean,
    onChange: (Int) -> Unit,
) {
    SelectInput(
        options = (0..<HOURS_PER_DAY).filter { it != except }.map { SettingOption("$it", "${it.toString().padStart(2, '0')}:00") },
        selected = "$hour",
        attrs = {
            attr("aria-label", label)
            if (!isEnabled) attr("disabled", "")
        },
    ) { onChange(it.toInt()) }
}

/** Without what keyboards and browsers do for sentences. */
internal fun AttrsScope<*>.hasNoWords() {
    attr("autocomplete", "off")
    attr("autocapitalize", "none")
    attr("autocorrect", "off")
    attr("spellcheck", "false")
}

@Composable
private fun TextInput(
    row: SettingRow,
    ids: FieldIds,
    control: SettingControl.Text,
    isInForm: Boolean,
) {
    val typing = remember { Typing() }
    Input(InputType.Text) {
        classes("form-control")
        value(control.text)
        control.example?.let { placeholder(it) }
        when (row.kind) {
            FieldKind.TEXT -> {
                attr("autocomplete", "off")
            }

            FieldKind.URL -> {
                hasNoWords()
                attr("inputmode", "url")
            }

            FieldKind.PIN -> {
                attr("inputmode", "numeric")
            }

            FieldKind.USERNAME, FieldKind.PATH -> {
                hasNoWords()
            }
        }
        row.maxLength?.let { attr("maxlength", "$it") }
        describe(row, ids)
        saveWhenLeft(row, typing, isInForm)
        onInput { typing.type(row, SettingInput.Values(it.value)) }
    }
}

@Composable
private fun SecretInput(
    row: SettingRow,
    ids: FieldIds,
    control: SettingControl.Secret,
    isInForm: Boolean,
) {
    if (control.isRemoved) {
        Span({ classes("as-number") }) {
            Value("Is removed when you save")
            SmallButton("Keep", row, onClick = row.onCancel)
        }
        return
    }
    val typing = remember { Typing() }
    Span({ classes("as-number") }) {
        Input(InputType.Password) {
            classes("form-control")
            value(control.entered)
            // Else the browser offers the password of the user for this server.
            attr("autocomplete", "new-password")
            if (control.isSaved) placeholder("Saved")
            row.maxLength?.let { attr("maxlength", "$it") }
            describe(row, ids)
            saveWhenLeft(row, typing, isInForm)
            onInput { typing.type(row, SettingInput.Values(it.value)) }
        }
        if (control.isSaved && !row.isRequired) SmallButton("Remove", row, onClick = row.onRestore)
    }
}

/** Is only typed after a press on "Set PIN" or "Change", so that an empty field doesn't look like something to fill in. */
@Composable
private fun PinInput(
    row: SettingRow,
    ids: FieldIds,
    control: SettingControl.Secret,
    isInForm: Boolean,
) {
    val typing = remember { Typing() }
    var isOpen by remember { mutableStateOf(false) }
    val isShown = !control.isRemoved && (isOpen || control.entered.isNotEmpty() || (row.isRequired && !control.isSaved))
    Span({ classes("as-number") }) {
        if (isShown) {
            Input(InputType.Password) {
                classes("form-control", "is-pin")
                value(control.entered)
                attr("autocomplete", "new-password")
                attr("inputmode", "numeric")
                attr("maxlength", "${row.maxLength ?: PIN_LENGTH_MAX}")
                describe(row, ids)
                saveWhenLeft(row, typing, isInForm)
                onInput { typing.type(row, SettingInput.Values(it.value)) }
                if (isOpen) {
                    ref {
                        it.focus()
                        onDispose { }
                    }
                }
            }
            if (!row.isRequired || control.isSaved) {
                SmallButton("Cancel", row) {
                    isOpen = false
                    typing.cancel(row)
                }
            }
        } else {
            val isSet = control.isSaved && !control.isRemoved
            Value(if (isSet) "Set" else "None")
            SmallButton(if (isSet) "Change" else "Set PIN", row) {
                if (control.isRemoved) row.onCancel()
                isOpen = true
            }
            if (isSet && !row.isRequired) SmallButton("Remove", row, onClick = row.onRestore)
            if (control.isRemoved) SmallButton("Undo", row, onClick = row.onCancel)
        }
    }
}

/** @param row what it is about, as its text alone doesn't tell. */
@Composable
internal fun SmallButton(
    text: String,
    row: SettingRow,
    onClick: () -> Unit,
) {
    Button({
        classes("as-btn-ghost")
        attr("type", "button")
        attr("aria-label", "$text, ${row.title}")
        if (!row.isEnabled) disabled()
        onClick { onClick() }
    }) { Text(text) }
}

@Composable
private fun OpenButton(
    row: SettingRow,
    ids: FieldIds,
    text: String,
    onOpen: () -> Unit,
) {
    Button({
        classes("as-open-value")
        attr("type", "button")
        attr("aria-haspopup", "dialog")
        describe(row, ids)
        // The value belongs to the name of a button, unlike with fields.
        attr("aria-labelledby", "${ids.label} ${ids.field}")
        onClick { onOpen() }
    }) {
        Span({ id(ids.field) }) { Text(text.ifEmpty { "None" }) }
        BiIcon("bi-chevron-down")
    }
}

@Composable
internal fun CheckList(
    options: List<SettingOption>,
    selected: List<String>,
    isEnabled: Boolean = true,
    attrs: AttrsScope<*>.() -> Unit = {},
    onChange: (List<String>) -> Unit,
) {
    Div({
        classes("as-checks")
        attr("role", "group")
        attrs()
    }) {
        options.forEach { option ->
            key(option.value) {
                val isSelected = option.value in selected
                Label(attrs = { classes("as-check") }) {
                    CheckboxInput(checked = isSelected) {
                        classes("form-check-input")
                        if (!isEnabled) disabled()
                        onChange { event -> onChange(if (event.value) selected + option.value else selected - option.value) }
                    }
                    Span { Text(option.title) }
                }
            }
        }
    }
}

/** Entries that are typed, with their order. */
@Composable
internal fun EntryList(
    row: SettingRow,
    control: SettingControl.Entries,
    entries: List<SettingAmount>,
    onChange: (List<SettingAmount>) -> Unit,
) {
    var list by remember { mutableStateOf<HTMLElement?>(null) }
    var wanted by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(wanted, entries.size) {
        val fields = list?.querySelectorAll("input") ?: return@LaunchedEffect
        val index = wanted ?: return@LaunchedEffect
        // The last one can be gone, then the next entry is added from here.
        val field = fields.item(index.coerceIn(0, maxOf(fields.length - 1, 0))) ?: list?.querySelector(".as-entry-add")
        (field as? HTMLElement)?.focus()
        wanted = null
    }
    Div({
        classes("as-entries")
        attr("role", "group")
        attr("aria-label", row.title)
        ref {
            list = it
            onDispose { list = null }
        }
    }) {
        if (entries.isEmpty() && control.none != null) Value(control.none.orEmpty())
        entries.forEachIndexed { index, entry ->
            val label = "${row.title}, ${index + 1}"
            Div({ classes("as-entry") }) {
                val attrs: AttrsScope<*>.() -> Unit = {
                    attr("aria-label", label)
                    if (row.error != null) attr("aria-invalid", "true")
                    if (!row.isEnabled) attr("disabled", "")
                }

                fun change(next: SettingAmount) = onChange(entries.toMutableList().also { it[index] = next })
                if (control.isNumber) {
                    Span({ classes("as-entry-number") }) { Text("${index + 1}") }
                    AmountInput(entry, control.units, unit = null, row.isEnabled, attrs, onChange = ::change)
                } else {
                    Input(InputType.Text) {
                        classes("form-control")
                        value(entry.text)
                        control.example?.let { placeholder(it) }
                        hasNoWords()
                        attrs()
                        onInput { change(entry.copy(text = it.value)) }
                    }
                }
                IconButton("bi-x-lg", "Remove $label", isEnabled = row.isEnabled) {
                    wanted = index - 1
                    onChange(entries.filterIndexed { position, _ -> position != index })
                }
            }
        }
        Button({
            classes("as-entry-add")
            attr("type", "button")
            if (!row.isEnabled) disabled()
            onClick {
                wanted = entries.size
                // The next wait is often as long as the last one.
                val last = entries.lastOrNull().takeIf { control.isNumber }
                onChange(entries + (last ?: SettingAmount("", control.units.firstOrNull())))
            }
        }) {
            BiIcon("bi-plus-lg")
            Text(if (entries.isEmpty()) "Add" else "Add another")
        }
    }
}
