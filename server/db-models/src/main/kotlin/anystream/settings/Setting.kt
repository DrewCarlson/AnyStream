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
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.hasSeveralValues
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * A setting of the server. Everything about it is here once: what clients show, which values it can have, its default,
 * and how it is stored. See [ServerSettings] for all of them.
 */
class Setting<T : Any> internal constructor(
    field: SettingField,
    private val format: SettingFormat<T>,
    val default: T,
    /** The same as it was stored first, which older apps compare with the value. */
    val storedDefault: String = format.write(default),
    /** The default of earlier versions, which servers that never changed it don't keep. */
    val formerDefault: String? = null,
) {
    /** Never changes, as users have it in their database. */
    val key: String = field.id

    val isSecret: Boolean = field.type == SettingFieldType.SECRET

    /** What clients show. */
    val field: SettingField = format.show(default).let { shown ->
        when {
            isSecret -> field
            field.hasSeveralValues -> field.copy(defaults = shown)
            else -> field.copy(default = shown.single())
        }
    }

    /** One of the types that the table and older apps know. */
    val oldType: String get() = format.oldType

    /** Null when [stored] can't be read. */
    fun read(stored: String): T? = format.read(stored)

    /** The values for clients, null when [stored] can't be read. */
    fun show(stored: String): List<String>? = read(stored)?.let(format::show)

    /** @param values were checked. */
    fun store(values: List<String>): String = format.write(format.accept(values))

    /** How a [text] from the generated form of older apps is stored, null when it doesn't fit. */
    fun storeOld(text: String): String? {
        val value = format.readEntered(text.trim()) ?: return null
        val isNumber = oldType == "int" || oldType == "bool"
        return if (!isNumber && format.read(text) == value) text.trim() else format.write(value)
    }

    /** What older apps need to know about the values, in the form of the table. */
    fun oldConstraints(): String? {
        val constraints = buildJsonObject {
            if (oldType == "int") {
                format.oldLimits(field)?.let { (min, max) ->
                    put("min", min)
                    put("max", max)
                }
            }
            if (oldType == "enum") putJsonArray("members") { field.options.forEach { add(it.value) } }
            if (isSecret) put("secret", true)
            if (field.type == SettingFieldType.FOLDER) put("format", "folder")
            if (format == NetworksFormat) put("format", "networks")
        }
        return constraints.takeIf { it.isNotEmpty() }?.toString()
    }

    /** Older apps don't show units and names of values. */
    fun oldDescription(): String {
        val none = field.named.firstOrNull { it.value == "0" || it.value.isEmpty() }
        val hint = when {
            format is DurationFormat -> "Like 12h or 7d." + none?.let { " Enter 0 for: ${it.title}." }.orEmpty()

            format == RetryDelaysFormat -> "Like 30s, 2m or 1h, separated by commas."

            format == MillisecondsFormat -> "In milliseconds."

            format == CodecsFormat -> "Enter all, or some of ${field.options.joinToString { it.value }}, separated by commas."

            format == LanguagesFormat -> "Like en, de. Leave it empty to turn this off."

            format == NetworksFormat -> "Separated by commas."

            field.type == SettingFieldType.CHOICE && field.options.isEmpty() -> "Enter its ID or name."

            oldType == "int" -> listOfNotNull(
                field.unit?.let { "In ${unitName(it)}." },
                none?.let { "Enter 0 for: ${it.title}." },
            ).joinToString(" ")

            else -> ""
        }
        return listOfNotNull(field.help, hint.ifEmpty { null }).joinToString(" ")
    }
}

internal fun option(
    value: String,
    title: String,
) = SettingOption(value, title)
