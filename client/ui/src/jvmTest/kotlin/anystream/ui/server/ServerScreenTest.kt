/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.server

import androidx.compose.ui.semantics.SemanticsProperties
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.PlaybackSessionId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.presentation.server.PlayingDetail
import anystream.presentation.server.PlayingModel
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.ServerScreenModel
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

class ServerScreenTest :
    FunSpec({
        test("an invited user only misses what was turned off") {
            val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
            val shows = Library(LibraryId("shows"), MediaKind.TV, "Shows")
            val libraries = listOf(movies, shows)
            contentAccess(libraries, hidden = emptySet(), maxAge = null, allowsUnrated = true) shouldBe ContentAccess.All
            contentAccess(libraries, hidden = setOf(shows.id), maxAge = 12, allowsUnrated = true) shouldBe
                ContentAccess(setOf(movies.id), maxAge = 12, allowsUnrated = true)
        }

        test("what is playing is shown in detail and stopped with the remote control") {
            val session = PlayingSession(
                id = PlaybackSessionId("a"),
                user = UserPublic(UserId("lea"), "lea", "Lea"),
                title = "Show",
                subtitle = "S1 E3 · Pilot",
                method = "Transcoding · Hardware (NVENC)",
                isConverted = true,
                progress = .25f,
                device = "Living room · Android TV",
                time = "10:00 of 40:00",
                timeLeft = "30 min left",
                isPaused = true,
                details = listOf(PlayingDetail("Video", "HEVC 4K HDR10 → H.264 1080p")),
                reason = "The player doesn't support this video codec",
                frameUrl = "file:///missing/1.jpg",
                artworkUrls = listOf("file:///missing/2.jpg"),
            )
            val cover = session.copy(id = PlaybackSessionId("b"), title = "Song", frameUrl = null, isCover = true)
            val stopped = mutableListOf<PlaybackSessionId>()
            ScreenFixture {
                val playing = PlayingModel(listOf(session, cover), onStop = { stopped += it.id })
                ServerScreen(ServerScreenModel.Overview(playing, pages = emptyList()), {}, {})
            }.use { screen ->
                val texts = screen.node("Show").config[SemanticsProperties.Text].map { it.text }
                listOf(
                    "S1 E3 · Pilot",
                    "Lea · Living room · Android TV",
                    "Paused · 10:00 of 40:00",
                    "30 min left",
                    "Transcoding · Hardware (NVENC)",
                    "HEVC 4K HDR10 → H.264 1080p",
                ).forEach { texts shouldContain it }
                screen.click("Stop Show for Lea")
                screen.names shouldContain "Stop Show?"
                screen.focused shouldBe "Cancel"
                stopped.shouldBeEmpty()
                screen.click("Stop")
                stopped shouldBe listOf(session.id)
            }
        }
    })
