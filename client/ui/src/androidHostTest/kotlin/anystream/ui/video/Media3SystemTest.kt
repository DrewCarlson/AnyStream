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
package anystream.ui.video

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

class Media3SystemTest {
    private val movie = PlayerHandle.NowPlaying("Movie")

    @Test
    fun `offers episodes only when there are some`() {
        val previous = Player.COMMAND_SEEK_TO_PREVIOUS
        val next = Player.COMMAND_SEEK_TO_NEXT

        fun episodes(nowPlaying: PlayerHandle.NowPlaying?) =
            findSessionCommands(isEnabled = true, nowPlaying) intersect setOf(previous, next)

        assertEquals(emptySet(), episodes(null))
        assertEquals(emptySet(), episodes(movie))
        assertEquals(setOf(next), episodes(movie.copy(onNext = {})))
        assertEquals(setOf(previous, next), episodes(movie.copy(onPrevious = {}, onNext = {})))
    }

    @Test
    fun `can't be started or changed while nobody sees it`() {
        val commands = findSessionCommands(isEnabled = false, movie.copy(onPrevious = {}, onNext = {}))

        assertTrue(Player.COMMAND_GET_METADATA in commands)
        assertFalse(Player.COMMAND_PLAY_PAUSE in commands)
        assertFalse(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM in commands)
        assertFalse(Player.COMMAND_SEEK_TO_NEXT in commands)
    }

    @Test
    fun `other apps can't open media`() {
        val commands = findSessionCommands(isEnabled = true, movie)

        assertTrue(Player.COMMAND_PLAY_PAUSE in commands)
        assertFalse(Player.COMMAND_SET_MEDIA_ITEM in commands)
        assertFalse(Player.COMMAND_CHANGE_MEDIA_ITEMS in commands)
        assertFalse(Player.COMMAND_RELEASE in commands)
    }

    @Test
    fun `starts over without a position`() {
        assertEquals(ZERO, findSeekPosition(C.TIME_UNSET))
        assertEquals(90.seconds, findSeekPosition(90_000))
    }

    @Test
    fun `media that is still loading doesn't show the position of the previous one`() {
        val previous = SimpleBasePlayer.State
            .Builder()
            .setPlaylist(listOf(SimpleBasePlayer.MediaItemData.Builder("previous").build()))
            .setPlaybackState(Player.STATE_ENDED)
            .setContentPositionMs(40_000)
            .build()

        val loading = previous.asLoading(playWhenReady = true, position = ZERO)
        assertEquals(0, loading.contentPositionMsSupplier.get())
        assertEquals(Player.STATE_BUFFERING, loading.playbackState)
        assertTrue(loading.playWhenReady)
        assertEquals(90_000, previous.asLoading(playWhenReady = true, position = 90.seconds).contentPositionMsSupplier.get())
    }

    @Test
    fun `continues in a small window only while something plays`() {
        val states = PlayerHandle.State.entries.filter { canEnterPictureInPicture(playWhenReady = true, it) }

        assertEquals(setOf(PlayerHandle.State.BUFFERING, PlayerHandle.State.READY), states.toSet())
        assertTrue(PlayerHandle.State.entries.none { canEnterPictureInPicture(playWhenReady = false, it) })
    }

    @Test
    fun `keeps the size of the small window allowed`() {
        assertEquals(1778, limitAspectRatio(16f / 9))
        assertEquals(2390, limitAspectRatio(2.76f))
        assertEquals(563, limitAspectRatio(9f / 16))
        assertTrue(1000f / limitAspectRatio(.1f) <= 2.39f)
    }
}
