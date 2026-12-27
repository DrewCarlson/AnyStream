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
package anystream.models.api

import kotlin.math.abs
import kotlin.math.roundToLong

private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
private const val SECONDS_PER_DAY = 86_400L
private const val DAYS_PER_WEEK = 7L
private const val DAYS_PER_YEAR = 365L

/** All numbers have at most three decimals. */
private const val PRECISION = 1_000L
private const val DECIMALS = 3
private const val MAX_DIGITS = 12
private const val MAX_LENGTH = 1_000
private const val MAX_ENTRIES = 100
private const val HOURS_PER_DAY = 24

private val NUMBER = Regex("""-?(\d+([.,]\d*)?|[.,]\d+)""")

/** Either a thousand or one with three decimals, depending on the language. */
private val UNCLEAR_NUMBER = Regex("""-?[1-9]\d{0,2}(,\d{3})+""")
private val HOURS = Regex("""([01]\d|2[0-3]):00-([01]\d|2[0-3]):00""")

/** A name for the entries of [SettingField.named] that stands for all options. */
const val ALL_OPTIONS = "*"

/** The units that this version knows, see [SettingField.unit]. */
enum class SettingUnit(
    val singular: String,
    val plural: String,
    /** How many seconds it has, null when it isn't one of time. */
    val seconds: Long? = null,
) {
    SECONDS("second", "seconds", 1),
    MINUTES("minute", "minutes", SECONDS_PER_MINUTE),
    HOURS("hour", "hours", SECONDS_PER_HOUR),
    DAYS("day", "days", SECONDS_PER_DAY),
    GB("GB", "GB"),
    MBPS("Mbps", "Mbps"),
    ;

    companion object {
        /** Null for one that only newer versions know, whose name can be shown. */
        fun find(name: String?): SettingUnit? = entries.find { it.name == name }
    }
}

/**
 * Reads a number with a point or a comma, null when it isn't one or could be two different ones, like `1,000`. Clients know
 * the language and use [NumberStyle.parse].
 */
fun parseSettingNumber(text: String): Double? = text.trim().takeUnless(UNCLEAR_NUMBER::matches)?.let(::readNumber)

private fun readNumber(text: String): Double? {
    if (!NUMBER.matches(text) || text.count(Char::isDigit) > MAX_DIGITS) return null
    return text.replace(',', '.').toDoubleOrNull()
}

/** As values are sent, like `2` or `2.5`. */
fun formatSettingNumber(number: Double): String {
    val parts = (abs(number) * PRECISION).roundToLong()
    val sign = if (number < 0 && parts > 0) "-" else ""
    val decimals = (parts % PRECISION).toString().padStart(DECIMALS, '0').trimEnd('0')
    return sign + parts / PRECISION + if (decimals.isEmpty()) "" else ".$decimals"
}

/** How people read and write numbers, see [NumberStyle.English]. Values that are sent don't depend on it. */
class NumberStyle(
    private val decimal: Char,
    /** Between thousands, null for nothing. */
    grouping: Char?,
) {
    private val grouping: Char? = grouping.takeIf { it != decimal }
    private val groupings: Set<Char> =
        SPACES + ARABIC_GROUPING + (this.grouping?.let { if (it in APOSTROPHES) APOSTROPHES else setOf(it) } ?: emptySet())

    fun format(number: Double): String {
        val (whole, decimals) = split(number)
        if (grouping == null) return whole + decimals
        val digits = whole.removePrefix("-")
        val grouped = digits
            .reversed()
            .chunked(THOUSAND_DIGITS)
            .joinToString("$grouping")
            .reversed()
        return whole.removeSuffix(digits) + grouped + decimals
    }

    /** For a field, where separators of thousands are in the way. */
    fun formatInput(number: Double): String = split(number).run { first + second }

    private fun split(number: Double): Pair<String, String> {
        val text = formatSettingNumber(number)
        val whole = text.substringBefore('.')
        return whole to text.drop(whole.length).replace('.', decimal)
    }

    /**
     * Point and comma are both read as decimal, unless the character separates thousands in this language and is where it
     * has to be for that. So `1.000` is one in English and thousand in German.
     */
    fun parse(text: String): Double? {
        val plain = text
            .trim()
            .map { if (it == ARABIC_DECIMAL) decimal else it.digitToIntOrNull()?.digitToChar() ?: it }
            .joinToString("")
        val whole = plain.substringBefore(decimal)
        val parts = whole.removePrefix("-").split(*groupings.toCharArray())
        val isGrouped = parts.size > 1 &&
            parts.first().length in 1..THOUSAND_DIGITS &&
            !parts.first().startsWith('0') &&
            parts.drop(1).all { it.length == THOUSAND_DIGITS } &&
            parts.all { part -> part.all { it in '0'..'9' } }
        val ungrouped = if (isGrouped) whole.filterNot { it in groupings } + plain.drop(whole.length) else plain
        return readNumber(ungrouped.replace(decimal, '.'))
    }

    companion object {
        private val SPACES = setOf(' ', '\u00A0', '\u202F')
        private val APOSTROPHES = setOf('\'', '\u2019')
        private const val ARABIC_DECIMAL = '\u066B'
        private const val ARABIC_GROUPING = '\u066C'
        private const val THOUSAND_DIGITS = 3

        val English = NumberStyle('.', ',')
    }
}

/** What was entered in a field, either [values] to send or a [problem]. */
class CheckedSetting(
    val values: List<String>,
    val reason: SettingProblemReason? = null,
    val problem: String? = null,
) {
    val value: String get() = values.firstOrNull().orEmpty()
    val isValid: Boolean get() = problem == null
}

private fun invalid(text: String) = CheckedSetting(emptyList(), SettingProblemReason.INVALID, text)

/** Whether it has several values, see [SettingChange.values]. */
val SettingField.hasSeveralValues: Boolean get() = type == SettingFieldType.CHOICES || type == SettingFieldType.LIST

/**
 * Checks what somebody entered with the same rules on clients and the server. The server also checks what only it knows,
 * for example whether a folder exists.
 *
 * @param numbers only for the numbers in the problem.
 */
fun SettingField.check(
    entered: List<String>,
    numbers: NumberStyle = NumberStyle.English,
): CheckedSetting {
    if (entered.size > MAX_ENTRIES || entered.any { it.length > MAX_LENGTH }) return invalid("This is too long.")
    if (!hasSeveralValues && entered.size != 1) return invalid("Enter a value.")
    return when (type) {
        SettingFieldType.CHOICES -> checkChoices(entered)
        SettingFieldType.LIST -> checkList(entered, numbers)
        else -> checkOne(type, entered.single().trim(), numbers)
    }
}

fun SettingField.check(entered: String): CheckedSetting = check(listOf(entered))

private fun SettingField.checkOne(
    type: SettingFieldType?,
    value: String,
    numbers: NumberStyle,
): CheckedSetting =
    when (type) {
        SettingFieldType.SWITCH -> if (value == "true" ||
            value == "false"
        ) {
            CheckedSetting(listOf(value))
        } else {
            invalid("Turn this on or off.")
        }

        SettingFieldType.CHOICE -> checkOption(value)

        SettingFieldType.NUMBER, SettingFieldType.DURATION -> checkNumber(type, value, numbers)

        SettingFieldType.TIME_RANGE -> checkHours(value)

        SettingFieldType.TEXT, SettingFieldType.FOLDER -> checkText(value)

        SettingFieldType.SECRET -> if (value.isEmpty()) invalid("Enter a value.") else checkText(value)

        else -> invalid("This can't be changed.")
    }

private fun checkText(value: String): CheckedSetting =
    if (value.any(Char::isISOControl)) invalid("Enter this on one line.") else CheckedSetting(listOf(value))

private fun SettingField.checkOption(value: String): CheckedSetting =
    // Without options the server has them with the present values.
    if (options.isEmpty() || (options + named).any { it.value == value }) {
        CheckedSetting(listOf(value))
    } else {
        CheckedSetting(emptyList(), SettingProblemReason.NOT_AVAILABLE, "Choose one of: ${options.joinToString { it.title }}.")
    }

private fun SettingField.checkChoices(entered: List<String>): CheckedSetting {
    val unknown = entered.firstOrNull { value -> options.none { it.value == value } }
    if (unknown != null) return CheckedSetting(emptyList(), SettingProblemReason.NOT_AVAILABLE, "'$unknown' can't be chosen.")
    return CheckedSetting(options.map { it.value }.filter { it in entered })
}

private fun SettingField.checkList(
    entered: List<String>,
    numbers: NumberStyle,
): CheckedSetting {
    if (entered.isEmpty() && named.none { it.value.isEmpty() }) return invalid("Add at least one.")
    val checked = entered.map { entry ->
        if (entry.isBlank()) return invalid("Enter a value.")
        checkOne(itemType, entry.trim(), numbers).also { if (!it.isValid) return it }.value
    }
    // Two equal waits after each other are fine, two equal networks aren't needed.
    return CheckedSetting(if (itemType == SettingFieldType.TEXT) checked.distinct() else checked)
}

private fun SettingField.checkNumber(
    type: SettingFieldType,
    value: String,
    numbers: NumberStyle,
): CheckedSetting {
    val number =
        parseSettingNumber(value)
            ?: return invalid(if (UNCLEAR_NUMBER.matches(value)) "Enter the number without a comma." else limitText(numbers))
    // Parts of a second aren't stored for durations. What is only rounded to a value with a name doesn't mean that one.
    val shown = formatSettingNumber(if (type == SettingFieldType.DURATION) number.roundToLong().toDouble() else number)
    if (named.any { it.value.toDoubleOrNull() == number }) return CheckedSetting(listOf(shown))
    val smallest = min?.toDoubleOrNull()
    val largest = max?.toDoubleOrNull()
    return when {
        (smallest != null && number < smallest) || (largest != null && number > largest) -> {
            CheckedSetting(emptyList(), SettingProblemReason.OUT_OF_RANGE, limitText(numbers))
        }

        isWhole && number % 1.0 != 0.0 -> {
            invalid(listOfNotNull("Enter a whole number", rangeText(numbers)).joinToString() + ".")
        }

        else -> {
            CheckedSetting(listOf(shown))
        }
    }
}

private fun SettingField.limitText(numbers: NumberStyle): String = "Enter ${rangeText(numbers) ?: "a number"}."

private fun checkHours(value: String): CheckedSetting {
    if (value.isEmpty()) return CheckedSetting(listOf(value))
    val (start, end) = HOURS.matchEntire(value)?.destructured ?: return invalid("Choose two full hours.")
    return if (start == end) invalid("Choose two different hours.") else CheckedSetting(listOf(value))
}

/** The accepted numbers, like "0 to 60 seconds". Null without limits. */
fun SettingField.rangeText(numbers: NumberStyle = NumberStyle.English): String? {
    val smallest = min?.toDoubleOrNull() ?: return null
    val largest = max?.toDoubleOrNull() ?: return null
    if (type == SettingFieldType.DURATION || itemType == SettingFieldType.DURATION) {
        return "${durationText(smallest, numbers)} to ${durationText(largest, numbers)}"
    }
    return "${numbers.format(smallest)} to ${withUnit(largest, numbers)}"
}

/** The [values] in words, like "No limit", "50 GB" or "Every week". Empty when nothing is entered. */
fun SettingField.textOf(
    values: List<String>,
    options: List<SettingOption> = this.options,
    numbers: NumberStyle = NumberStyle.English,
): String {
    val names = (named + options).associate { it.value to it.title }
    if (hasSeveralValues) {
        val all = names[ALL_OPTIONS]
        return when {
            values.isEmpty() -> names[""].orEmpty()
            all != null && options.all { it.value in values } -> all
            else -> values.joinToString { names[it] ?: textOfOne(itemType, it, numbers) }
        }
    }
    val value = values.firstOrNull().orEmpty()
    return names[value] ?: textOfOne(type, value, numbers)
}

private fun SettingField.textOfOne(
    type: SettingFieldType?,
    value: String,
    numbers: NumberStyle,
): String {
    val number = value.toDoubleOrNull()
    return when {
        type == SettingFieldType.SWITCH -> if (value == "true") "On" else "Off"

        type == SettingFieldType.TIME_RANGE -> value.replace("-", " to ")

        type == SettingFieldType.NUMBER && number != null -> withUnit(number, numbers)

        type == SettingFieldType.DURATION && number != null -> if (isInterval) {
            intervalText(
                number,
                numbers,
            )
        } else {
            durationText(number, numbers)
        }

        else -> value
    }
}

private fun SettingField.withUnit(
    number: Double,
    numbers: NumberStyle,
): String {
    val text = numbers.format(number)
    val name = unit ?: return text
    val known = SettingUnit.find(name) ?: return "$text $name"
    if (known == SettingUnit.DAYS && number == DAYS_PER_YEAR.toDouble() && formatSettingNumber(number) in presets) return "1 year"
    return "$text ${if (number == 1.0) known.singular else known.plural}"
}

/** The units that a duration can be entered in, smallest first. */
val SettingField.durationUnits: List<SettingUnit>
    get() = units
        .mapNotNull(SettingUnit::find)
        .filter { it.seconds != null }
        .ifEmpty { listOf(SettingUnit.SECONDS) }
        .sortedBy { it.seconds }

/** The largest unit that has a whole number of it, and else the smallest one, which needs the fewest decimals. */
fun SettingField.splitDuration(seconds: Double): Pair<Double, SettingUnit> {
    val largestFirst = durationUnits.reversed().map { seconds / checkNotNull(it.seconds) to it }
    return largestFirst.firstOrNull { (count, _) -> count >= 1 && count % 1.0 == 0.0 }
        ?: largestFirst.last()
}

private fun SettingField.durationText(
    seconds: Double,
    numbers: NumberStyle,
): String {
    val (count, unit) = splitDuration(seconds)
    return "${numbers.format(count)} ${if (count == 1.0) unit.singular else unit.plural}"
}

private fun SettingField.intervalText(
    seconds: Double,
    numbers: NumberStyle,
): String {
    val (count, unit) = splitDuration(seconds)
    return when {
        count == 1.0 -> "Every ${unit.singular}"
        unit == SettingUnit.DAYS && count == DAYS_PER_WEEK.toDouble() -> "Every week"
        else -> "Every ${numbers.format(count)} ${unit.plural}"
    }
}

/** The hours of a [SettingFieldType.TIME_RANGE] from 0 to 23, null for all day. */
fun parseSettingHours(value: String): Pair<Int, Int>? =
    HOURS.matchEntire(value)?.destructured?.let { (start, end) -> start.toInt() to end.toInt() }

fun formatSettingHours(
    start: Int,
    end: Int,
): String {
    require(start in 0..<HOURS_PER_DAY && end in 0..<HOURS_PER_DAY)

    fun text(hour: Int) = hour.toString().padStart(2, '0') + ":00"
    return "${text(start)}-${text(end)}"
}
