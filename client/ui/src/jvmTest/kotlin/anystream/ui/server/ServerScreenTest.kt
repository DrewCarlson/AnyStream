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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.PlaybackSessionId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.presentation.server.ActivityCardModel
import anystream.presentation.server.PlayingModel
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.ServerScreenModel
import anystream.presentation.server.menuText
import anystream.routing.ServerPage
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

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

        val lea = UserPublic(UserId("lea"), "lea", "Lea")
        val session = PlayingSession(
            id = PlaybackSessionId("a"),
            user = lea,
            title = "Show",
            subtitle = "S1 E3 · Pilot",
            spokenTitle = "Show, season 1 episode 3",
            method = "Transcoding",
            isConverted = true,
            quality = "Bandwidth limit",
            position = 10.minutes,
            runtime = 40.minutes,
            isPaused = true,
            device = "Living room",
            artworkUrls = listOf("file:///missing/2.jpg"),
        )
        val spokenShow = "Show, season 1 episode 3. Lea on Living room. Paused. Transcoding, bandwidth limit. 30 minutes left"
        val scan = ActivityTask(
            id = "scan",
            kind = ActivityKind.SCAN,
            state = ActivityState.RUNNING,
            libraryName = "Movies",
            done = 1,
            total = 2,
            startedAt = Instant.fromEpochSeconds(0),
        )

        fun movie(id: String) = session.copy(id = PlaybackSessionId(id), title = "Movie $id", spokenTitle = "Movie $id")

        test("the cards of the overview lead to more with the remote control") {
            val cover = movie("b").copy(isCover = true, artworkUrls = emptyList())
            val opened = mutableListOf<Any>()
            ScreenFixture {
                val playing = PlayingModel(listOf(session, cover), onOpen = { opened += it })
                val activity = ActivityCardModel(ActivitySnapshot(1, listOf(scan)))
                ServerScreen(ServerScreenModel.Overview(playing, emptyList(), activity, onPageClicked = { opened += it }), {}, {})
            }.use { screen ->
                screen.names shouldContain "2 streams · 2 transcoding"
                screen.focused shouldBe spokenShow
                screen.press(Key.DirectionCenter)
                screen.moveTo("Activity. Scanning Movies, running", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(session.id, ServerPage.ACTIVITY)
            }
        }

        test("a phone only shows the first cards") {
            val model = ServerScreenModel.Overview(PlayingModel(listOf("a", "b", "c", "d").map(::movie)), emptyList())
            val content = @Composable { ServerScreen(model, {}, {}) }
            ScreenFixture(390, 844, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content)).use { screen ->
                fun shown() = screen.names.count { it.startsWith("Movie ") }
                shown() shouldBe 3
                screen.click("Show all 4")
                shown() shouldBe 4
                screen.click("Show fewer")
                shown() shouldBe 3
            }
        }

        test("it tells when nothing is playing and when that couldn't be loaded") {
            var model by mutableStateOf(PlayingModel(emptyList()))
            var retries = 0
            ScreenFixture { ServerScreen(ServerScreenModel.Overview(model, emptyList()), {}, {}) }.use { screen ->
                screen.names shouldContain "Nothing is playing"
                model = PlayingModel(hasFailed = true, onRetry = { retries++ })
                screen.advance(100.milliseconds)
                screen.click("Try again")
                retries shouldBe 1
            }
        }

        test("the menu tells about the activity while there is some") {
            var clicks = 0
            val text = ActivitySnapshot(1, listOf(scan), attentionCount = 2).menuText(hasNewProblems = true) { "" }.shouldNotBeNull()
            ScreenFixture { ActivityMenuRow(text, onClick = { clicks++ }) }.use { screen ->
                screen.click("Activity: Scanning Movies, 2 files need attention")
                clicks shouldBe 1
            }
        }
    })
