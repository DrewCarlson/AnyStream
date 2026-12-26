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
package anystream.ui.music

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import anystream.presentation.music.MusicQueue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe

private val tracks = listOf("a", "b", "c").map {
    MusicTrack(MetadataId(it), it, "Artist", MetadataId("album"), "Album", mediaLinkId = MediaLinkId(it))
}

private fun QueueItems.titles() = list.map { it.track.title }

class MusicSheetStateTest :
    FunSpec({
        test("a fast movement decides more than how far the player is open") {
            staysOpen(progress = 0.5f, velocity = 0f, fling = 500f) shouldBe true
            staysOpen(progress = 0.49f, velocity = 0f, fling = 500f) shouldBe false
            staysOpen(progress = 0.9f, velocity = 501f, fling = 500f) shouldBe false
            staysOpen(progress = 0.1f, velocity = -501f, fling = 500f) shouldBe true
            staysOpen(progress = 0.9f, velocity = 400f, fling = 500f) shouldBe true
        }

        test("a cover changes the track when it is moved far or fast") {
            swipeDirection(offset = -0.3f, velocity = 0f, fling = 500f) shouldBe -1
            swipeDirection(offset = 0.3f, velocity = 0f, fling = 500f) shouldBe 1
            swipeDirection(offset = 0.29f, velocity = 0f, fling = 500f) shouldBe 0
            swipeDirection(offset = -0.05f, velocity = -600f, fling = 500f) shouldBe -1
            // Thrown back.
            swipeDirection(offset = -0.6f, velocity = 600f, fling = 500f) shouldBe 0
            swipeDirection(offset = 0f, velocity = 600f, fling = 500f) shouldBe 0
        }

        test("the player follows the finger and the gesture for back") {
            val player = SlidingPart(isOpen = true)
            player.hold()
            player.dragBy(0.3f)
            player.progress shouldBe (0.7f plusOrMinus 0.001f)
            player.dragBy(2f)
            player.progress shouldBe 0f
            player.release(velocity = 0f, fling = 500f)
            player.isOpen shouldBe false
            val back = SlidingPart(isOpen = true)
            back.onBackProgress(0.5f)
            back.progress shouldBe (0.9f plusOrMinus 0.001f)
            back.onBack(isDone = false)
            back.isOpen shouldBe true
            back.onBack(isDone = true)
            back.isOpen shouldBe false
        }

        test("the covers next to the current one are the neighbours in the queue") {
            val middle = SwipedTracks(MusicQueue.of(tracks, 1))
            middle.all.map { it.title } shouldBe listOf("b", "a", "c")
            middle.placeOf(tracks[1], -0.25f) shouldBe -0.25f
            middle.placeOf(tracks[0], 0.25f) shouldBe -0.75f
            middle.placeOf(tracks[2], -0.25f) shouldBe 0.75f
            SwipedTracks(MusicQueue.of(tracks)).previous shouldBe null
            SwipedTracks(MusicQueue.of(tracks, 2)).next shouldBe null
        }

        test("the cover fits above or next to the buttons in every window") {
            val insets = PlayerInsets(top = 24.dp, bottom = 24.dp)
            val phone = placeCover(DpSize(400.dp, 880.dp), insets, 288.dp)
            phone shouldBe CoverPlace(24.dp, 104.dp, 352.dp, isAside = false)
            placeCover(DpSize(800.dp, 1280.dp), insets, 288.dp).size shouldBe 480.dp
            for (window in listOf(DpSize(320.dp, 568.dp), DpSize(400.dp, 880.dp), DpSize(800.dp, 1280.dp))) {
                val cover = placeCover(window, insets, 288.dp)
                cover.isAside shouldBe false
                cover.top + cover.size + 288.dp shouldBeLessThanOrEqualTo window.height - insets.bottom - PLAYER_TABS_HEIGHT + 1.dp
            }
            for (window in listOf(DpSize(740.dp, 360.dp), DpSize(1280.dp, 800.dp))) {
                val cover = placeCover(window, insets, 288.dp)
                cover.isAside shouldBe true
                cover.left shouldBeGreaterThanOrEqualTo PLAYER_TOOLBAR_HEIGHT
                cover.left + cover.size shouldBeLessThanOrEqualTo window.width / 2
                cover.top + cover.size shouldBeLessThanOrEqualTo window.height - insets.bottom - PLAYER_TABS_HEIGHT
            }
        }

        test("tracks of the queue keep their number when they move") {
            // The same track can be added again.
            val items = QueueItems(MusicQueue.of(tracks + tracks[0]))
            val ids = items.list.map { it.id }
            ids.shouldBeUnique()
            items.move(from = 1, to = 2)
            items.titles() shouldBe listOf("a", "c", "b", "a")
            items.update(MusicQueue.of(listOf(tracks[0], tracks[2], tracks[1], tracks[0]), 2))
            items.list.map { it.id } shouldBe listOf(ids[0], ids[2], ids[1], ids[3])
            items.currentId shouldBe ids[1]
            items.remove(ids[1]) shouldBe null
            items.remove(ids[2]) shouldBe 1
            items.remove(ids[2]) shouldBe null
            items.titles() shouldBe listOf("a", "b", "a")
        }
    })
