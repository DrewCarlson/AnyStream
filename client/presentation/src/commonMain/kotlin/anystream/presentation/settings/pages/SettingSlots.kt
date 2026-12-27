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
import anystream.presentation.settings.things.ThingKind
import anystream.routing.OverviewPage

/** Something to find with the search that isn't a described setting, for example a library or a user. */
data class SettingEntry(
    val id: String,
    val title: String,
    val text: String? = null,
    val words: List<String> = emptyList(),
    /** Where it is, like "Server". Not needed in a [SettingSlot], which has its place. */
    val path: List<String> = emptyList(),
    val icon: String? = null,
    /** Null when it isn't one with a page of its own. */
    val thing: ThingKind? = null,
    /** When it is a page below the overview of the server. */
    val overviewPage: OverviewPage? = null,
)

/** What the client puts where the server only names a screen. */
sealed interface SettingSlot {
    /** The client draws it. */
    data class Screen(
        val entries: List<SettingEntry> = emptyList(),
    ) : SettingSlot

    /** The same rows as those of the server, for example for settings of this device, which the server never gets. */
    data class Rows(
        val fields: List<SettingField>,
        /** Of all [fields]. Their texts and versions aren't used. */
        val values: Map<String, SettingValue>,
        val onSave: suspend (SettingChange) -> Unit,
    ) : SettingSlot
}

data class SettingSlots(
    /** By the name of the screen. Null for those that this client doesn't have, others are of a newer server. */
    val screens: Map<String, SettingSlot?>,
    /** The browser is always as new as the server, so there is no other place for a screen that it doesn't know. */
    val isBrowser: Boolean = false,
    /** Further results of the search, for example the pages with the state of the server. */
    val entries: List<SettingEntry> = emptyList(),
)
