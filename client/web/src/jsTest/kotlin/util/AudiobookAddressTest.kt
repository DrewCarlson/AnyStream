/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
import anystream.presentation.audiobook.AudiobookGroupKey
import anystream.presentation.audiobook.AudiobookSelection
import anystream.presentation.audiobook.AudiobookView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AudiobookAddressTest {
    private val libraryId = LibraryId("books")

    @Test
    fun aSelectionIsReadFromItsAddress() {
        assertEquals("/library/books", audiobookAddress(libraryId, AudiobookSelection()))
        AudiobookView.entries.forEach { view ->
            listOf(LibraryQuery(), LibraryQuery(LibrarySort.ARTIST, watched = true, decade = 1990)).forEach { query ->
                val selection = AudiobookSelection(view, query)
                assertEquals(selection, parseAudiobookSelection(audiobookAddress(libraryId, selection)))
            }
        }
        assertEquals(AudiobookSelection(), parseAudiobookSelection("/library/books?view=x&sort="))
    }

    @Test
    fun anAuthorIsReadFromTheAddress() {
        assertEquals("A & B/C?", authorName(authorUrl("A & B/C?")))
        assertNull(authorName("/author?name="))
    }

    @Test
    fun anAuthorOrSeriesIsReadFromItsAddress() {
        listOf(true, false).forEach { isSeries ->
            val key = AudiobookGroupKey(libraryId, "A & B = 1+1? \u00c4", isSeries)
            assertEquals(key, parseAudiobookGroup(libraryId, audiobookAddress(key)))
        }
        assertNull(parseAudiobookGroup(libraryId, "/library/books?view=authors"))
    }
}
