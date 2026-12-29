/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.client

import anystream.models.api.CalendarKind
import anystream.models.api.CalendarScope
import kotlinx.serialization.Serializable

/** How a user looked at the calendar last. Names that this version doesn't know count as not chosen. */
@Serializable
data class CalendarChoice(
    /** The name of the view, null for the one that fits the window. */
    val view: String? = null,
    val scope: String? = null,
    val kinds: List<String> = emptyList(),
) {
    val knownScope: CalendarScope get() = CalendarScope.entries.firstOrNull { it.name == scope } ?: CalendarScope.ALL
    val knownKinds: Set<CalendarKind>
        get() = CalendarKind.entries
            .filter { it.name in kinds }
            .ifEmpty { CalendarKind.entries }
            .toSet()
}

/** For the current user on this device. */
class CalendarPreferences(
    private val dataStore: SessionDataStore,
    private val sessionManager: SessionManager,
) {
    private val key get() = "CALENDAR_${sessionManager.fetchUser()?.id?.value}"

    fun read(): CalendarChoice = dataStore.readJson<CalendarChoice>(key) ?: CalendarChoice()

    fun save(choice: CalendarChoice) = dataStore.write(key, json.encodeToString(choice))
}
