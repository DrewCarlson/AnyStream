/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.client.api.SettingsState
import anystream.client.findNumberStyle
import anystream.models.api.NumberStyle
import anystream.models.api.SettingFieldType
import anystream.presentation.settings.pages.describe

/** Leads to a setting that belongs to what is shown. */
data class SettingLink(
    val title: String,
    /** The page of the settings that has it. */
    val page: String,
    val id: String,
)

/** What the user can change of the settings, nothing on older servers. */
internal class LinkedSettings(
    private val state: SettingsState,
    private val numbers: NumberStyle,
) {
    class Linked(
        private val id: String,
        private val page: String,
        /** Like "Every day", null while it isn't known. */
        val text: String?,
        /** Whether it is a switch that is off. */
        val isOff: Boolean,
        /** Whether it is the time between two runs. */
        val isInterval: Boolean,
    ) {
        fun link(title: String) = SettingLink(title, page, id)
    }

    fun find(id: String): Linked? {
        val pages = state.pages
            ?.sections
            .orEmpty()
            .flatMap { it.pages }
        return pages.firstNotNullOfOrNull { page ->
            val field = page.groups.firstNotNullOfOrNull { group -> group.fields.find { it.id == id } } ?: return@firstNotNullOfOrNull null
            val value = state.values[id]
            Linked(
                id = id,
                page = page.id,
                text = field.describe(value, numbers),
                isOff = field.type == SettingFieldType.SWITCH && value?.value == "false",
                isInterval = field.isInterval,
            )
        }
    }

    fun link(
        id: String,
        title: String,
    ): SettingLink? = find(id)?.link(title)
}

@Composable
internal fun rememberLinkedSettings(client: AnyStreamClient): LinkedSettings {
    val state by remember(client) { client.settings.state }.collectAsState(client.settings.lastState())
    return remember(state) { LinkedSettings(state, findNumberStyle()) }
}
