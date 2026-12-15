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
package anystream.client

import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.UserId
import kotlinx.serialization.Serializable

private const val SELECTIONS_KEY = "LIBRARY_SELECTIONS"
private const val MAX_SELECTIONS = 100

/** What a user chose to list of a library. */
@Serializable
data class LibrarySelection(
    val query: LibraryQuery = LibraryQuery(),
    /** Artists instead of albums, or series instead of books. */
    val showsGroups: Boolean = false,
    val areGroupsDescending: Boolean = false,
)

/** The last selection of every library and user on this device. */
class LibrarySelections(
    private val dataStore: SessionDataStore,
) {
    /** The usual one when nothing else was chosen. */
    fun find(
        userId: UserId?,
        libraryId: LibraryId,
    ): LibrarySelection = read()["${userId?.value}/${libraryId.value}"] ?: LibrarySelection()

    fun save(
        userId: UserId?,
        libraryId: LibraryId,
        selection: LibrarySelection,
    ) {
        if (userId == null || find(userId, libraryId) == selection) return
        val key = "${userId.value}/${libraryId.value}"
        val others = read() - key
        val selections = if (selection == LibrarySelection()) others else others + (key to selection)
        val latest = selections.entries.drop((selections.size - MAX_SELECTIONS).coerceAtLeast(0)).associate { it.toPair() }
        dataStore.write(SELECTIONS_KEY, json.encodeToString(latest))
    }

    private fun read(): Map<String, LibrarySelection> = dataStore.readJson<Map<String, LibrarySelection>>(SELECTIONS_KEY).orEmpty()
}
