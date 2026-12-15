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

import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.TagId
import anystream.models.VideoResolution
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryAddressTest {
    @Test
    fun theUsualChoicesKeepTheAddressClean() {
        assertEquals("", LibraryQuery().toAddressQuery())
        assertEquals(LibraryQuery(), parseLibraryQuery("/library/a"))
    }

    @Test
    fun everyChoiceSurvivesAReload() {
        val query = LibraryQuery(
            sort = LibrarySort.RELEASED,
            descending = false,
            genre = TagId("a&b"),
            decade = 1990,
            contentRating = "TV-MA 18+",
            watched = false,
            minRating = 80,
            resolution = VideoResolution.FULL_HD,
            addedWithin = 30,
            isStarted = true,
            isHdr = true,
            audioLanguage = "eng",
        )
        assertEquals(query, parseLibraryQuery("/library/a" + query.toAddressQuery()))
    }

    @Test
    fun ignoresWhatItDoesNotKnow() {
        val address = "/library/a?sort=smell&decade=old&watched=maybe&genre=&descending=1&other=2&minRating=a" +
            "&resolution=b&isHdr=4k&audioLanguage="
        assertEquals(LibraryQuery(), parseLibraryQuery(address))
    }

    @Test
    fun theNameOfASeriesCanContainAnything() {
        val url = seriesUrl(LibraryId("a"), "Tom & Jerry = 100% + ä")
        assertEquals("Tom & Jerry = 100% + ä", seriesName(url))
        assertFalse(showsSeries(url))
        assertNull(seriesName("/library/a?view=series"))
        assertTrue(showsSeries("/library/a?view=series"))
    }

    @Test
    fun clearingTheFiltersKeepsTheOrder() {
        val query = LibraryQuery(sort = LibrarySort.RATING, descending = false, watched = true)
        assertTrue(query.isFiltered)
        assertFalse(query.withoutFilters().isFiltered)
        assertEquals(LibraryQuery(sort = LibrarySort.RATING, descending = false), query.withoutFilters())
    }
}
