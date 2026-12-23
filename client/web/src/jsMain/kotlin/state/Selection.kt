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
package anystream.state

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.MetadataId

/** The titles of a list that are changed together. */
internal class Selection : SelectionOf<MetadataId>()

/** The entries of a list that are changed together. It ends when none is left. */
@Stable
internal open class SelectionOf<T : Any> {
    /** In the order in which they were chosen. */
    var ids by mutableStateOf(emptySet<T>())
        private set
    private var last: T? = null

    val isActive: Boolean get() = ids.isNotEmpty()

    fun toggle(id: T) {
        ids = if (id in ids) ids - id else ids + id
        last = id
    }

    /** Adds everything from the title that was changed last to [id], in the [order] of the screen. */
    fun selectTo(
        id: T,
        order: List<T>,
    ) {
        val start = last?.let(order::indexOf) ?: -1
        val end = order.indexOf(id)
        if (start < 0 || end < 0) return toggle(id)
        ids = ids + order.subList(minOf(start, end), maxOf(start, end) + 1)
        last = id
    }

    fun selectAll(order: List<T>) {
        ids = ids + order
    }

    fun clear() {
        ids = emptySet()
        last = null
    }
}
