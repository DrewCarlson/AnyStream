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
package anystream.ui.browse

import androidx.media3.common.C
import androidx.media3.common.Player
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookResponse
import anystream.models.api.MusicTrack
import anystream.presentation.music.MusicQueue
import anystream.ui.music.MusicPlayerState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class AudioLibraryTest {
    private val tracks = listOf("a", "b").map {
        MusicTrack(MetadataId(it), it, "Artist", MetadataId("album"), "Album", mediaLinkId = MediaLinkId(it))
    }

    @Test
    fun `only cars and apps that the system trusts can browse`() {
        assertTrue(canBrowse("com.google.android.projection.gearhead", ownPackage = "anystream", isTrusted = false))
        assertTrue(canBrowse("anystream", ownPackage = "anystream", isTrusted = false))
        assertTrue(canBrowse("com.example", ownPackage = "anystream", isTrusted = true))
        assertFalse(canBrowse("com.example", ownPackage = "anystream", isTrusted = false))
    }

    @Test
    fun `lists are split into pages`() {
        val list = (1..5).toList()
        assertEquals(list, list.page(0, Int.MAX_VALUE))
        assertEquals(listOf(3, 4), list.page(1, 2))
        assertEquals(listOf(5), list.page(2, 2))
        assertEquals(emptyList(), list.page(3, 2))
        assertEquals(emptyList(), list.page(Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun `the item that an app has chosen is opened, or else the first one`() {
        val items = listOf("a", "b")
        assertEquals("b", items.startItem(1))
        assertEquals("a", items.startItem(C.INDEX_UNSET))
        assertEquals("a", items.startItem(2))
    }

    @Test
    fun `something can be opened while nothing plays, but the list can't be changed`() {
        val music = MusicPlayerState(MusicQueue.of(tracks))
        listOf(null, music).forEach {
            assertTrue(Player.COMMAND_SET_MEDIA_ITEM in findAudioCommands(it))
            assertFalse(Player.COMMAND_CHANGE_MEDIA_ITEMS in findAudioCommands(it))
            assertFalse(Player.COMMAND_RELEASE in findAudioCommands(it))
        }
        assertFalse(Player.COMMAND_SEEK_TO_NEXT in findAudioCommands(null))
        assertTrue(Player.COMMAND_SEEK_TO_NEXT in findAudioCommands(music))
        assertFalse(Player.COMMAND_SEEK_TO_NEXT in findAudioCommands(MusicPlayerState(MusicQueue.of(tracks, startIndex = 1))))
    }

    @Test
    fun `books are skipped through instead of shuffled`() {
        val book = Audiobook(MetadataId("book"), "Book", addedAt = Instant.fromEpochSeconds(0))
        val commands = findAudioCommands(MusicPlayerState(MusicQueue.of(tracks), AudiobookResponse(book, emptyList())))
        assertTrue(Player.COMMAND_SEEK_FORWARD in commands)
        assertTrue(Player.COMMAND_SET_SPEED_AND_PITCH in commands)
        assertFalse(Player.COMMAND_SET_SHUFFLE_MODE in commands)
        assertFalse(Player.COMMAND_SEEK_TO_NEXT in commands)
    }
}
