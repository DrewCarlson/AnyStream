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
package anystream.settings

import anystream.models.api.SettingField
import anystream.models.api.SettingUnit
import anystream.models.api.formatSettingNumber
import anystream.models.api.parseSettingNumber
import anystream.models.languageTag
import anystream.models.normalizeLanguage
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/** How the server stores a value and what clients get instead. */
internal abstract class SettingFormat<T : Any>(
    /** One of the types that the table knows. */
    val oldType: String,
) {
    /** Reads what this and older versions have stored, null when it isn't a value. */
    abstract fun read(stored: String): T?

    /** Older versions have to be able to read it, too. */
    abstract fun write(value: T): String

    /** One text for each value, see [SettingField]. */
    abstract fun show(value: T): List<String>

    /** The opposite of [show] for values that were checked. */
    abstract fun accept(values: List<String>): T

    /** Like [read] for what somebody typed, where nothing may be ignored. */
    open fun readEntered(text: String): T? = read(text)

    /** The limits of a number as it is stored. */
    open fun oldLimits(field: SettingField): Pair<Long, Long>? {
        val min = field.min?.toDoubleOrNull() ?: return null
        val max = field.max?.toDoubleOrNull() ?: return null
        val smallest = field.named.mapNotNull { it.value.toDoubleOrNull() }.fold(min, ::minOf)
        return smallest.toLong() to max.toLong()
    }
}

/** Some values are stored as JSON, others as they are. */
private fun unquote(
    stored: String,
    onlyJson: Boolean = false,
): String {
    val text = stored.trim()
    if (!text.startsWith('"')) return text
    val decoded = runCatching { Json.decodeFromString<String>(text) }.getOrNull()
    return (decoded ?: if (onlyJson) text else text.trim('"')).trim()
}

private fun quote(text: String) = Json.encodeToString(text)

internal fun unitName(unit: String): String = SettingUnit.find(unit)?.plural ?: unit

internal object SwitchFormat : SettingFormat<Boolean>("bool") {
    override fun read(stored: String) = unquote(stored).lowercase().toBooleanStrictOrNull()

    override fun write(value: Boolean) = value.toString()

    override fun show(value: Boolean) = listOf(value.toString())

    override fun accept(values: List<String>) = values.single().toBooleanStrict()
}

internal object WholeNumberFormat : SettingFormat<Int>("int") {
    override fun read(stored: String) = unquote(stored).toIntOrNull()

    override fun write(value: Int) = value.toString()

    override fun show(value: Int) = listOf(value.toString())

    override fun accept(values: List<String>) = values.single().toDouble().roundToInt()
}

internal object NumberFormat : SettingFormat<Double>("int") {
    override fun read(stored: String) = parseSettingNumber(unquote(stored))

    override fun write(value: Double) = formatSettingNumber(value)

    override fun show(value: Double) = listOf(formatSettingNumber(value))

    override fun accept(values: List<String>) = values.single().toDouble()
}

/** Stored as a whole number of milliseconds and shown in seconds. */
internal object MillisecondsFormat : SettingFormat<Duration>("int") {
    override fun read(stored: String) = parseSettingNumber(unquote(stored))?.milliseconds

    override fun write(value: Duration) = value.toDouble(DurationUnit.MILLISECONDS).roundToLong().toString()

    override fun show(value: Duration) = listOf(value.shownSeconds())

    override fun accept(values: List<String>) = values.single().toDouble().seconds

    override fun oldLimits(field: SettingField) =
        super.oldLimits(field)?.let { (min, max) -> min.seconds.inWholeMilliseconds to max.seconds.inWholeMilliseconds }
}

private fun parseDuration(text: String): Duration? =
    if (text == "0") Duration.ZERO else Duration.parseOrNull(text)?.takeIf { it.isFinite() && !it.isNegative() }

private fun parseEnteredDuration(text: String): Duration? = parseDuration(text) ?: parseDuration(text.replace(',', '.'))

/**
 * Stored like `"24h"`, and `"0"`.
 *
 * @param allowsZero whether 0 has a meaning. Otherwise it can't be read, as something would run all the time.
 */
internal class DurationFormat(
    private val allowsZero: Boolean,
) : SettingFormat<Duration>("duration") {
    private fun Duration.takeIfAllowed() = takeIf { allowsZero || it > Duration.ZERO }

    override fun read(stored: String) = parseDuration(unquote(stored))?.takeIfAllowed()

    override fun readEntered(text: String) = parseEnteredDuration(unquote(text))?.takeIfAllowed()

    override fun write(value: Duration) = quote(value.withLargestUnit(allowsDays = true))

    override fun show(value: Duration) = listOf(value.shownSeconds())

    override fun accept(values: List<String>) = values.single().toDouble().seconds
}

/** Stored like `"30s,2m,10m,1h"`. Only whole numbers, as older versions ignore others. */
internal object RetryDelaysFormat : SettingFormat<List<Duration>>("string") {
    private val DELAY = Regex("""(\d{1,9})([smhd])""")

    /** Without the entries that can't be read. */
    override fun read(stored: String): List<Duration>? = unquote(stored).split(',').mapNotNull { readDelay(it.trim()) }.ifEmpty { null }

    private fun readDelay(text: String): Duration? {
        val (count, unit) = DELAY.matchEntire(text)?.destructured ?: return null
        val number = count.toInt()
        return when (unit) {
            "s" -> number.seconds
            "m" -> number.minutes
            "h" -> number.hours
            else -> number.days
        }
    }

    override fun readEntered(text: String): List<Duration>? =
        unquote(text).split(',').map { parseEnteredDuration(it.trim()) ?: return null }

    override fun write(value: List<Duration>) = quote(value.joinToString(",") { it.withLargestUnit(allowsDays = false) })

    override fun show(value: List<Duration>) = value.map { it.shownSeconds() }

    override fun accept(values: List<String>) = values.map { it.toDouble().seconds }
}

/**
 * @param emptyValue is meant by an empty text.
 * @param hasQuotes false when quotes around it never belong to it, even if the rest isn't JSON.
 * @param isJson whether it's stored with quotes.
 */
internal class TextFormat(
    private val emptyValue: String = "",
    private val hasQuotes: Boolean = true,
    oldType: String = "string",
    /** Null when it can be anything. */
    private val allowed: Set<String>? = null,
    private val isJson: Boolean = false,
) : SettingFormat<String>(oldType) {
    override fun read(stored: String): String? {
        val text = unquote(stored, onlyJson = hasQuotes).ifEmpty { emptyValue }
        return if (allowed == null) text else text.lowercase().takeIf { it in allowed }
    }

    /** A quote at the start would be taken for JSON. */
    override fun write(value: String) = value.ifEmpty { emptyValue }.let { if (isJson || it.startsWith('"')) quote(it) else it }

    override fun show(value: String) = listOf(value)

    override fun accept(values: List<String>) = values.single()
}

/** Stored like `en, de`, clients get the longer codes that all languages have. */
internal object LanguagesFormat : SettingFormat<List<String>>("string") {
    private fun split(text: String) = unquote(text).split(',', ';', ' ').filter { it.isNotBlank() }

    override fun read(stored: String) = split(stored).mapNotNull(::normalizeLanguage).distinct()

    override fun readEntered(text: String): List<String>? = split(text).map { normalizeLanguage(it) ?: return null }.distinct()

    override fun write(value: List<String>) = value.joinToString { languageTag(it) ?: it }

    override fun show(value: List<String>) = value

    override fun accept(values: List<String>) = values
}

/** The names that ffmpeg has for the codecs which graphics cards can decode. */
val HARDWARE_CODECS = mapOf(
    "h264" to "H.264",
    "hevc" to "HEVC",
    "av1" to "AV1",
    "vp9" to "VP9",
    "mpeg2video" to "MPEG-2",
    "vc1" to "VC-1",
)

/** Stored as `all`, or like `h264, hevc`. */
internal object CodecsFormat : SettingFormat<Set<String>>("string") {
    private const val ALL = "all"

    private fun split(text: String): List<String> {
        val codecs = unquote(text).lowercase()
        return if (codecs == ALL) HARDWARE_CODECS.keys.toList() else codecs.split(',').map(String::trim).filter(String::isNotEmpty)
    }

    override fun read(stored: String) = HARDWARE_CODECS.keys intersect split(stored).toSet()

    override fun readEntered(text: String) = split(text).toSet().takeIf { HARDWARE_CODECS.keys.containsAll(it) }?.let { read(text) }

    override fun write(value: Set<String>) = if (value.containsAll(HARDWARE_CODECS.keys)) ALL else show(value).joinToString()

    override fun show(value: Set<String>) = HARDWARE_CODECS.keys.filter { it in value }

    override fun accept(values: List<String>) = values.toSet()
}

/** Stored like `10.0.0.0/8, ::1`. */
internal object NetworksFormat : SettingFormat<List<String>>("string") {
    override fun read(stored: String) = unquote(stored).split(',').map(String::trim).filter(String::isNotEmpty)

    override fun write(value: List<String>) = value.joinToString()

    override fun show(value: List<String>) = value

    override fun accept(values: List<String>) = values
}

private fun Duration.shownSeconds(): String = formatSettingNumber(toDouble(DurationUnit.SECONDS))

private fun Duration.withLargestUnit(allowsDays: Boolean): String =
    when {
        this == Duration.ZERO -> "0"
        allowsDays && this > 1.days && this == inWholeDays.days -> "${inWholeDays}d"
        this == inWholeHours.hours -> "${inWholeHours}h"
        this == inWholeMinutes.minutes -> "${inWholeMinutes}m"
        else -> "${inWholeSeconds}s"
    }
