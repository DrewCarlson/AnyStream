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
package anystream.presentation.settings.pages

import anystream.models.UserPublic
import anystream.models.api.NumberStyle
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingUnit
import anystream.models.api.SettingValue
import anystream.models.api.check
import anystream.models.api.durationUnits
import anystream.models.api.formatSettingNumber
import anystream.models.api.hasSeveralValues
import anystream.models.api.parseSettingHours
import anystream.models.api.splitDuration
import anystream.models.api.textOf
import anystream.presentation.server.FileNamePlaceholders
import kotlin.math.abs
import kotlin.math.withSign

/** Lists that are this long have a search. */
private const val SEARCHABLE_OPTIONS = 12

private const val SMALLEST_NUMBER = 0.001

/** The choice after the useful values that opens a field for any other. */
const val OTHER_AMOUNT = "Other\u2026"

/** What is in a field for a number, or an entry of a list. */
data class SettingAmount(
    val text: String,
    /** The chosen one, only for durations. */
    val unit: SettingUnit? = null,
)

/** What somebody entered. It can be a secret, so none of these classes has a text for logs. */
sealed interface SettingInput {
    /** A switch, choice, text, folder or time as it is sent. */
    class Values(
        val values: List<String>,
    ) : SettingInput {
        constructor(value: String) : this(listOf(value))
    }

    /** Numbers as they were typed, or all entries of a list. */
    class Amounts(
        val amounts: List<SettingAmount>,
    ) : SettingInput {
        constructor(amount: SettingAmount) : this(listOf(amount))
    }

    /** Back to the default, or without the secret. */
    data object Default : SettingInput
}

/** How a setting is shown and changed. */
sealed interface SettingControl {
    data class Switch(
        val isOn: Boolean,
    ) : SettingControl

    data class Choice(
        val options: List<SettingOption>,
        val selected: String,
        /** By option, a second line below its name. */
        val examples: Map<String, String> = emptyMap(),
        /** By option, whose picture is next to it. */
        val people: Map<String, UserPublic> = emptyMap(),
    ) : SettingControl

    /** Only in forms of the client, see [ColorField]. */
    data class Color(
        val options: List<SettingOption>,
        val selected: String,
    ) : SettingControl

    /** Only in forms of the client, see [FileNameField]. */
    data class FileName(
        val pattern: String,
        val placeholders: List<FileNamePlaceholders>,
        val presets: List<SettingOption>,
        val example: String?,
        val error: String?,
    ) : SettingControl

    data class Choices(
        val options: List<SettingOption>,
        val selected: List<String>,
    ) : SettingControl {
        val isSearchable: Boolean get() = options.size >= SEARCHABLE_OPTIONS
    }

    data class Number(
        /** Followed by [OTHER_AMOUNT]. Empty when there is only a field. */
        val choices: List<SettingOption>,
        /** Null while another value is entered. */
        val selected: String?,
        /** What is in the field, null while it isn't shown. */
        val amount: SettingAmount?,
        /** What the field starts with after [OTHER_AMOUNT] was chosen. */
        val other: SettingAmount,
        /** To choose from. */
        val units: List<SettingUnit>,
        /** Next to the field when there is nothing to choose. */
        val unit: String?,
    ) : SettingControl

    data class Hours(
        /** Null for all day. */
        val hours: Pair<Int, Int>?,
        val allDay: String,
    ) : SettingControl

    data class Text(
        val text: String,
        val example: String?,
    ) : SettingControl

    /** The saved one is never known. */
    class Secret(
        val isSaved: Boolean,
        val entered: String,
        /** Is removed with the next save of the form. */
        val isRemoved: Boolean,
    ) : SettingControl

    data class Entries(
        val entries: List<SettingAmount>,
        val isNumber: Boolean,
        /** To choose from for each. */
        val units: List<SettingUnit>,
        val example: String?,
        /** What it means to have none, null when that isn't possible. */
        val none: String?,
    ) : SettingControl

    data class Folder(
        /** Empty for none. */
        val path: String,
        val none: String?,
    ) : SettingControl

    data class Info(
        val text: String,
    ) : SettingControl

    data object Action : SettingControl

    data class Link(
        val address: String,
    ) : SettingControl

    /** Only newer versions know it. */
    data class Unsupported(
        val text: String,
    ) : SettingControl
}

internal val SettingValue.all: List<String> get() = values ?: listOfNotNull(value)

private val SettingField.isDuration: Boolean get() = type == SettingFieldType.DURATION || itemType == SettingFieldType.DURATION
private val SettingField.isNumber: Boolean get() = isDuration || type == SettingFieldType.NUMBER || itemType == SettingFieldType.NUMBER

/** Only newer versions know its type, or that of its entries. */
private val SettingField.isUnknown: Boolean
    get() = when (type) {
        null -> true
        SettingFieldType.LIST -> itemType !in listOf(SettingFieldType.TEXT, SettingFieldType.NUMBER, SettingFieldType.DURATION)
        else -> false
    }

private fun SettingField.nameOfNone(): String? = named.find { it.value.isEmpty() }?.title

/** @param seen what was in the field. It isn't always exactly what the field can show, so it is used where nothing was changed. */
private fun SettingField.enteredValues(
    input: SettingInput,
    seen: List<String>,
    numbers: NumberStyle,
): List<String> =
    when (input) {
        is SettingInput.Values -> input.values

        is SettingInput.Amounts -> input.amounts.mapIndexed { index, amount ->
            (listOfNotNull(seen.getOrNull(index)) + seen).find { toAmount(it, numbers) == amount }
                ?: if (isNumber) numbers.toValue(amount, isDuration) else amount.text
        }

        SettingInput.Default -> defaults ?: listOf(default.orEmpty())
    }

/** What is in the field, null for a secret that is saved, which nobody knows. */
internal fun SettingField.presentValues(
    input: SettingInput?,
    saved: SettingValue?,
    numbers: NumberStyle,
): List<String>? {
    if (type != SettingFieldType.SECRET) {
        return if (input == null) saved?.all ?: allDefaults else enteredValues(input, saved?.all.orEmpty(), numbers)
    }
    val entered = (input as? SettingInput.Values)?.values.orEmpty().filter { it.isNotBlank() }
    return entered.takeUnless { it.isEmpty() && saved?.hasValue == true && input != SettingInput.Default }
}

/** Null when it is what is saved, and a failure with the text to show when it is wrong. */
internal fun SettingField.toChange(
    input: SettingInput,
    seen: SettingValue?,
    numbers: NumberStyle,
): Result<SettingChange?> {
    if (input == SettingInput.Default) return Result.success(SettingChange(id, version = seen?.version))
    val entered = enteredValues(input, seen?.all.orEmpty(), numbers)
    // Choosing the default that is shown instead of a value that can't be read saves it. Only leaving a field doesn't.
    val canBeSame = type != SettingFieldType.SECRET && !(isUnreadable(seen) && input is SettingInput.Values)
    if (canBeSame && entered == seen?.all) return Result.success(null)
    val checked = copy(options = seen?.options ?: options).check(entered, numbers)
    checked.problem?.let { return Result.failure(IllegalArgumentException(it)) }
    if (canBeSame && checked.values == seen?.all) return Result.success(null)
    return Result.success(
        SettingChange(
            id = id,
            value = checked.value.takeUnless { hasSeveralValues },
            values = checked.values.takeIf { hasSeveralValues },
            version = seen?.version,
        ),
    )
}

/** What can't be read stays as it is, the check then tells what is wrong. */
private fun NumberStyle.toValue(
    amount: SettingAmount,
    isDuration: Boolean,
): String {
    val entered = parse(amount.text) ?: return amount.text
    val number = if (isDuration) entered * (amount.unit?.seconds ?: 1) else entered
    // 0 can have a meaning, so nothing else is rounded to it.
    return formatSettingNumber(if (number != 0.0 && abs(number) < SMALLEST_NUMBER) SMALLEST_NUMBER.withSign(number) else number)
}

private fun SettingField.toAmount(
    value: String,
    numbers: NumberStyle,
): SettingAmount {
    val number = value.toDoubleOrNull()?.takeIf { isNumber }
    if (!isDuration) return SettingAmount(if (number == null) value else numbers.formatInput(number))
    val (count, unit) = splitDuration(number ?: 0.0)
    return SettingAmount(if (number == null) "" else numbers.formatInput(count), unit)
}

/** @return null while the value isn't known. */
internal fun SettingField.controlOf(
    value: SettingValue?,
    input: SettingInput?,
    numbers: NumberStyle,
): SettingControl? {
    when (type) {
        SettingFieldType.INFO -> return SettingControl.Info(value?.text ?: default.orEmpty())
        SettingFieldType.ACTION -> return SettingControl.Action
        SettingFieldType.LINK -> return SettingControl.Link(link.orEmpty())
        else -> Unit
    }
    if (value == null) return null
    val values = when (input) {
        is SettingInput.Values -> input.values
        SettingInput.Default -> defaults ?: listOfNotNull(default)
        is SettingInput.Amounts, null -> value.all
    }
    val first = values.firstOrNull().orEmpty()
    if (isUnknown) return SettingControl.Unsupported(value.text)
    val options = value.options ?: options
    return when (type) {
        SettingFieldType.SWITCH -> {
            SettingControl.Switch(first == "true")
        }

        SettingFieldType.CHOICE -> {
            val known = named + options
            // For example a graphics card that was removed.
            val name = value.text.ifEmpty { first }
            // Without a name nothing was chosen yet.
            val present = if (name.isEmpty() || known.any { it.value == first }) emptyList() else listOf(SettingOption(first, name))
            SettingControl.Choice(known + present, first)
        }

        SettingFieldType.CHOICES -> {
            SettingControl.Choices(options, values)
        }

        SettingFieldType.NUMBER, SettingFieldType.DURATION -> {
            numberControl(first, (input as? SettingInput.Amounts)?.amounts?.firstOrNull(), numbers)
        }

        SettingFieldType.TIME_RANGE -> {
            SettingControl.Hours(parseSettingHours(first), nameOfNone() ?: "All day")
        }

        SettingFieldType.TEXT -> {
            SettingControl.Text(first, example)
        }

        SettingFieldType.SECRET -> {
            SettingControl.Secret(
                isSaved = value.hasValue == true,
                entered = (input as? SettingInput.Values)?.values?.firstOrNull().orEmpty(),
                isRemoved = input == SettingInput.Default,
            )
        }

        SettingFieldType.LIST -> {
            SettingControl.Entries(
                entries = (input as? SettingInput.Amounts)?.amounts ?: values.map { toAmount(it, numbers) },
                isNumber = isNumber,
                units = if (isDuration) durationUnits else emptyList(),
                example = example,
                none = nameOfNone(),
            )
        }

        SettingFieldType.FOLDER -> {
            SettingControl.Folder(first, nameOfNone())
        }

        else -> {
            SettingControl.Unsupported(value.text)
        }
    }
}

private fun SettingField.numberControl(
    value: String,
    entered: SettingAmount?,
    numbers: NumberStyle,
): SettingControl.Number {
    val hasChoices = named.isNotEmpty() || presets.isNotEmpty()
    val names = named.map { it.value }
    // A value that isn't one of the useful ones is still what is chosen.
    val others = (presets + value).distinct().filter { it.isNotEmpty() && it !in names }.sortedBy { it.toDoubleOrNull() }
    val unitName = unit?.takeIf { type == SettingFieldType.NUMBER }
    return SettingControl.Number(
        choices = if (hasChoices) named + others.map { SettingOption(it, textOf(listOf(it), numbers = numbers)) } else emptyList(),
        selected = value.takeIf { hasChoices && entered == null },
        amount = entered ?: if (hasChoices) null else toAmount(value, numbers),
        other = toAmount(listOfNotNull(value, default, min).firstOrNull { it !in names } ?: "", numbers),
        units = if (isDuration) durationUnits else emptyList(),
        unit = unitName?.let { SettingUnit.find(it)?.plural ?: it },
    )
}

/** With what only forms of the client have. */
internal fun KnownSetting.control(
    input: SettingInput?,
    numbers: NumberStyle,
): SettingControl? {
    val control = field.controlOf(value, input, numbers)
    return when {
        form is ColorField && control is SettingControl.Choice -> {
            SettingControl.Color(control.options, control.selected)
        }

        form is FileNameField && control is SettingControl.Text -> {
            SettingControl.FileName(control.text, form.placeholders, form.presets, form.example, form.error)
        }

        form != null && control is SettingControl.Choice -> {
            control.copy(examples = form.examples, people = form.people)
        }

        else -> {
            control
        }
    }
}

/** Whether the accepted numbers are of interest right now. */
internal val SettingControl?.hasNumberField: Boolean
    get() = when (this) {
        is SettingControl.Number -> amount != null
        is SettingControl.Entries -> isNumber
        else -> false
    }

/** The [value] in words, null while it isn't known. */
internal fun SettingField.describe(
    value: SettingValue?,
    numbers: NumberStyle,
): String? {
    if (value == null) return null
    if (isUnknown) return value.text
    val options = value.options ?: options
    return when (type) {
        // What the server says is all there is to show.
        SettingFieldType.SECRET, SettingFieldType.INFO, SettingFieldType.ACTION, SettingFieldType.LINK -> value.text

        SettingFieldType.CHOICE -> (named + options).find { it.value == value.value }?.title ?: value.text.ifEmpty { value.value.orEmpty() }

        else -> textOf(value.all, options, numbers)
    }
}

internal fun SettingField.describeDefault(numbers: NumberStyle): String? =
    textOf(defaults ?: listOfNotNull(default), numbers = numbers).ifEmpty { null }

/** Whether the default is shown because the server can't read what is saved. */
internal fun SettingField.isUnreadable(value: SettingValue?): Boolean =
    value?.note != null && value.all == (defaults ?: listOfNotNull(default))

/** Whether it isn't at its default. Nobody knows that of a secret. */
internal fun SettingField.isChanged(value: SettingValue?): Boolean {
    val present = value?.all ?: return false
    return when {
        isUnknown || type == SettingFieldType.SECRET -> false
        type == SettingFieldType.CHOICES -> defaults != null && defaults?.toSet() != present.toSet()
        hasSeveralValues -> defaults != null && defaults != present
        else -> default != null && default != present.firstOrNull()
    }
}
