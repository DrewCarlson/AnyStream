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

import anystream.models.api.SettingCondition
import anystream.models.api.SettingField
import anystream.models.api.SettingGroup
import anystream.models.api.SettingPages
import anystream.models.api.SettingScope
import anystream.models.api.SettingValue

/** @param find the values of a setting, null when it isn't known. */
internal fun SettingCondition?.isMet(find: (id: String) -> List<String>?): Boolean {
    if (this == null) return true
    // It can be of a newer server, and hiding a setting without a reason would be worse.
    val values = find(id) ?: return true
    return value in values.ifEmpty { listOf("") }
}

internal val SettingGroup.isHeading: Boolean get() = screen == null && fields.isEmpty()

/** Puts the rows of the client in, and leaves out what isn't shown now or doesn't exist on this client. */
internal fun SettingPages.fill(
    slots: SettingSlots,
    find: (id: String) -> List<String>?,
): SettingPages {
    fun visible(group: SettingGroup): SettingGroup? {
        if (!group.shownIf.isMet(find)) return null
        val screen = group.screen
        val fields = when {
            screen == null -> if (group.isHeading) return group else group.fields

            screen !in slots.screens -> return group.takeUnless { slots.isBrowser || it.scope == SettingScope.DEVICE }

            else -> when (val slot = slots.screens[screen]) {
                null -> return null
                is SettingSlot.Screen -> return group
                is SettingSlot.Rows -> slot.fields
            }
        }
        return fields.filter { it.shownIf.isMet(find) }.ifEmpty { null }?.let { group.copy(fields = it, screen = null) }
    }

    return SettingPages(
        sections.mapNotNull { section ->
            val pages = section.pages.mapNotNull { page ->
                val groups = page.groups.mapNotNull(::visible)
                val used = groups.filterIndexed { index, group -> !group.isHeading || groups.getOrNull(index + 1)?.saveTogether == true }
                if (used.isEmpty()) null else page.copy(groups = used)
            }
            if (pages.isEmpty()) null else section.copy(pages = pages)
        },
    )
}

/** A setting with all that is known about it. */
internal class KnownSetting(
    val field: SettingField,
    val value: SettingValue?,
    /** Null for one of the server. */
    val slot: SettingSlot.Rows?,
    /** Null for one that the server describes. */
    val form: FormField? = null,
)

/** Looks up settings of the server and of the client alike. */
internal class KnownSettings(
    fields: List<SettingField>,
    private val values: Map<String, SettingValue>,
    slots: SettingSlots,
) {
    private val own = slots.screens.values
        .filterIsInstance<SettingSlot.Rows>()
        .flatMap { slot -> slot.fields.map { KnownSetting(it, slot.values[it.id], slot) } }
        .associateBy { it.field.id }
    private val described = fields.associateBy { it.id }
    private var forms: Map<String, FormField> = emptyMap()

    val ids: Set<String> get() = described.keys

    constructor(pages: SettingPages, values: Map<String, SettingValue>, slots: SettingSlots) : this(
        pages.sections
            .flatMap { it.pages }
            .flatMap { it.groups }
            .flatMap { it.fields },
        values,
        slots,
    )

    /** Those of a form of the client. */
    constructor(fields: List<FormField>, values: Map<String, SettingValue>) : this(
        fields.map { it.field },
        values,
        SettingSlots(emptyMap()),
    ) {
        forms = fields.associateBy { it.field.id }
    }

    fun find(field: SettingField): KnownSetting = own[field.id] ?: KnownSetting(field, values[field.id], null, forms[field.id])

    fun find(id: String): KnownSetting? = own[id] ?: described[id]?.let(::find)

    /** Until the values are there, the defaults are the best guess for what is shown. */
    fun findValues(id: String): List<String>? {
        val setting = find(id) ?: return values[id]?.all
        // It isn't known whether a secret has a certain value.
        if (setting.value?.hasValue != null) return null
        return setting.value?.all ?: setting.field.defaults ?: setting.field.default?.let(::listOf)
    }
}
