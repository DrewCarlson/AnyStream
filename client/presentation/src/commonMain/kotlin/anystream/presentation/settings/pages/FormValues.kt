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

import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingValue

/**
 * The answers of a form, which are what was saved before and the changes to it. They can be secrets, so there is no text for
 * logs.
 */
class FormValues internal constructor(
    private val values: Map<String, List<String>>,
    private val changed: Set<String>,
) {
    /** @param saved fields without a value have their default. */
    constructor(
        fields: List<FormField>,
        saved: Map<String, SettingValue>,
        changes: List<SettingChange>,
    ) : this(
        values = buildMap {
            fields.forEach { put(it.field.id, saved[it.field.id]?.all ?: it.field.allDefaults) }
            changes.forEach { change ->
                val field = fields.find { it.field.id == change.id }?.field
                put(change.id, change.values ?: change.value?.let(::listOf) ?: field?.allDefaults.orEmpty())
            }
        },
        changed = changes.mapTo(mutableSetOf()) { it.id },
    )

    internal val all: Map<String, List<String>> get() = values

    fun list(id: String): List<String> = values[id].orEmpty().filter { it.isNotEmpty() }

    /** Empty without one, also for a secret that is saved. */
    fun text(id: String): String = values[id]?.firstOrNull().orEmpty()

    fun isOn(id: String): Boolean = text(id) == "true"

    fun number(id: String): Double? = text(id).toDoubleOrNull()

    /** For a secret with an empty [text] this means that it is removed. */
    fun isChanged(id: String): Boolean = id in changed

    /** Whether one of them was changed, for a request that sends all of them. */
    fun isAnyChanged(vararg ids: String): Boolean = ids.any { it in changed }
}

internal val SettingField.allDefaults: List<String> get() = defaults ?: listOfNotNull(default)
