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

import anystream.models.MetadataId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SelectionTest {
    private val order = List(6) { MetadataId("$it") }
    private val selection = Selection()

    private fun selected() = selection.ids.map { it.value }

    @Test
    fun endsWhenNothingIsLeft() {
        selection.toggle(order[1])
        assertTrue(selection.isActive)
        selection.toggle(order[1])
        assertFalse(selection.isActive)
    }

    @Test
    fun selectsARangeInBothDirections() {
        selection.toggle(order[2])
        selection.selectTo(order[4], order)
        assertEquals(listOf("2", "3", "4"), selected())
        // The next range starts where the last one ended.
        selection.toggle(order[3])
        selection.selectTo(order[0], order)
        assertEquals(setOf("0", "1", "2", "3", "4"), selected().toSet())
    }

    @Test
    fun aRangeWithoutAStartIsOnlyOneTitle() {
        selection.selectTo(order[3], order)
        assertEquals(listOf("3"), selected())
        // The first title is in a part of the list that isn't loaded anymore.
        selection.selectTo(order[5], order.drop(4))
        assertEquals(listOf("3", "5"), selected())
        selection.clear()
        selection.selectTo(order[1], order)
        assertEquals(listOf("1"), selected())
    }

    @Test
    fun selectsEverythingThatIsKnown() {
        selection.toggle(order[4])
        selection.selectAll(order)
        assertEquals(order.toSet(), selection.ids)
    }
}
