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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import anystream.presentation.music.MusicQueue
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe

private val tracks = listOf("First", "Second", "Third", "Fourth").map {
    MusicTrack(MetadataId(it), it, "Artist", MetadataId("album"), "Album", mediaLinkId = MediaLinkId(it))
}

class UpcomingTracksTest :
    FunSpec({
        test("upcoming tracks are played, moved and removed") {
            var queue by mutableStateOf(MusicQueue.of(tracks))
            ScreenFixture(isTelevision = false, hasTabs = false) {
                UpcomingTracks(
                    queue = queue,
                    onPlay = { index -> queue = queue.startingAt(index)!! },
                    onRemove = { index -> queue = queue.without(index) },
                    onMove = { from, to -> queue = queue.moved(from, to) },
                )
            }.use { screen ->
                fun titles() = queue.upcoming.map { it.value.title }

                screen.names shouldNotContain "First"
                screen.click("More options for Second")
                screen.names shouldNotContain "Move up"
                screen.click("Move down")
                titles() shouldBe listOf("Third", "Second", "Fourth")
                screen.click("More options for Fourth")
                screen.names shouldNotContain "Move down"
                screen.click("Play next")
                titles() shouldBe listOf("Fourth", "Third", "Second")
                screen.click("More options for Third")
                screen.click("Remove from queue")
                titles() shouldBe listOf("Fourth", "Second")
                screen.click("Second")
                queue.current.title shouldBe "Second"
                screen.names shouldContain "Nothing comes after this track"
            }
        }
    })
