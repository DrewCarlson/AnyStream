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
package anystream.service.settings

import anystream.db.StoredSetting
import anystream.di.ServerScope
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingView
import anystream.models.api.check
import anystream.models.api.parseSettingNumber
import anystream.service.dlna.DlnaSettings
import anystream.settings.ServerSettings
import anystream.settings.Setting
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What apps get that were made before there were pages of settings. They show a list of texts as they are stored, and
 * also the rows that nothing uses anymore.
 */
@SingleIn(ServerScope::class)
@Inject
class OldSettings(
    private val facts: SettingFacts,
    private val dlnaSettings: DlnaSettings,
) {
    sealed interface Result {
        class Saved(
            val setting: SettingView,
        ) : Result

        class Rejected(
            val text: String,
        ) : Result
    }

    internal sealed interface Check {
        /** @param text is what to store. */
        class Accepted(
            val text: String,
        ) : Check

        class Rejected(
            val text: String,
        ) : Check
    }

    internal fun show(row: StoredSetting): SettingView {
        val isHidden = row.value.isNotEmpty() && ServerSettings.find(row.key)?.isSecret == true
        return SettingView(
            key = row.key,
            value = if (isHidden) HIDDEN_SECRET else row.value,
            type = row.type,
            tier = row.tier,
            category = row.category,
            title = row.title,
            description = row.description,
            defaultValue = row.defaultValue,
            constraints = row.constraints,
            updatedAt = row.updatedAt,
        )
    }

    internal suspend fun check(
        row: StoredSetting,
        value: String,
    ): Check {
        // Also what these apps show instead of a secret, which is saved with the rest.
        if (value == show(row).value) return Check.Accepted(row.value)
        val setting = ServerSettings.find(row.key)
        facts.findLock(row.key)?.let { return Check.Rejected("$it.") }
        findOldProblem(row, setting, value)?.let { return Check.Rejected(it) }
        if (setting == null) return Check.Accepted(value)
        if (setting.isSecret && HIDDEN_SECRET in value) return Check.Rejected("Enter the whole value again.")
        val text = setting.storeOld(value) ?: return Check.Rejected(formatHint(row))
        return findProblem(setting, text)?.let(Check::Rejected) ?: Check.Accepted(text)
    }

    internal suspend fun checkReset(row: StoredSetting): Check {
        facts.findLock(row.key)?.let { return Check.Rejected("$it.") }
        return Check.Accepted(row.defaultValue)
    }

    private suspend fun findProblem(
        setting: Setting<*>,
        text: String,
    ): String? {
        val values = setting.show(text).orEmpty()
        val isRemoved = setting.isSecret && text.isEmpty()
        if (!isRemoved) {
            setting.field
                .check(values)
                .problem
                ?.let { return it }
        }
        return dlnaSettings.findRejection(setting, values) ?: facts.findProblem(setting.key, values)?.text
    }

    private fun formatHint(row: StoredSetting): String =
        when {
            row.type == "duration" -> "Enter a time like 12h or 7d."
            row.key == ServerSettings.RetryDelays.key -> "Enter times like 30s, 2m or 1h, separated by commas."
            row.key == ServerSettings.SubtitleLanguages.key -> "Enter languages like en, de."
            row.key == ServerSettings.HardwareDecoding.key -> "Enter all, or the names of codecs separated by commas."
            else -> "Enter a valid value."
        }

    /** By the type and constraints of the row, in its own units. */
    private fun findOldProblem(
        row: StoredSetting,
        setting: Setting<*>?,
        value: String,
    ): String? {
        val constraints = parseConstraints(row.constraints)
        when (row.type) {
            "bool" -> {
                if (value != "true" && value != "false") return "Enter 'true' or 'false'"
            }

            "int" -> {
                val allowsParts = setting?.field?.type == SettingFieldType.NUMBER && setting.default is Double
                val number = if (allowsParts) {
                    parseSettingNumber(value) ?: return "Enter a number"
                } else {
                    value.toIntOrNull()?.toDouble() ?: return "Enter a whole number"
                }

                fun limit(name: String) = (constraints?.get(name) as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                limit("min")?.let { if (number < it) return "Enter $it or more" }
                limit("max")?.let { if (number > it) return "Enter $it or less" }
            }

            "enum" -> {
                val allowed = (constraints?.get("members") ?: constraints?.get("values"))
                    ?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?: return "This can't be changed."
                if (value !in allowed) return "Choose one of: ${allowed.joinToString()}"
            }
        }
        return null
    }

    private fun parseConstraints(text: String?): JsonObject? =
        text?.takeIf(String::isNotBlank)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
}
