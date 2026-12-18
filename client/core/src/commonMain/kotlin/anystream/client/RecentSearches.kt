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

private const val MAX_QUERIES = 8

/** What the current user has found something with on this device. */
class RecentSearches(
    private val dataStore: SessionDataStore,
    private val sessionManager: SessionManager,
) {
    private val key get() = "RECENT_SEARCHES_${sessionManager.fetchUser()?.id?.value}"

    /** The last one is first. */
    fun read(): List<String> = dataStore.readJson<List<String>>(key).orEmpty()

    fun add(query: String) {
        val queries = (listOf(query) + read().filterNot { it.equals(query, ignoreCase = true) }).take(MAX_QUERIES)
        dataStore.write(key, json.encodeToString(queries))
    }

    fun clear() = dataStore.remove(key)
}
