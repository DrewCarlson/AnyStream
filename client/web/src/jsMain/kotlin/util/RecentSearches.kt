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
package anystream.util

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.UserId
import kotlinx.browser.localStorage

private const val MAX_QUERIES = 8

/** What [userId] has found something with in this browser. */
internal class RecentSearches(
    userId: UserId?,
) {
    private val key = "recent-searches-${userId?.value}"

    /** The last one is first. */
    var queries by mutableStateOf(
        localStorage
            .getItem(key)
            .orEmpty()
            .lines()
            .filter(String::isNotBlank),
    )
        private set

    fun add(query: String) {
        queries = (listOf(query) + queries.filterNot { it.equals(query, ignoreCase = true) }).take(MAX_QUERIES)
        localStorage.setItem(key, queries.joinToString("\n"))
    }

    fun clear() {
        queries = emptyList()
        localStorage.removeItem(key)
    }
}
