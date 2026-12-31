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
package anystream.ui.requests

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.RequestIssue
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.models.api.RequestToReview
import anystream.presentation.app.AppMessage
import anystream.presentation.app.AppNotice
import anystream.presentation.releases.ReleaseFileChoiceModel
import anystream.presentation.requests.ReadyEpisode
import anystream.presentation.requests.RequestAction
import anystream.presentation.requests.RequestsScreenModel
import anystream.presentation.requests.RequestsToReviewModel
import anystream.presentation.requests.TitleStatusModel
import anystream.presentation.settings.things.FakeSites
import anystream.routing.Routes
import anystream.ui.ScreenFixture
import anystream.ui.components.AppMessageBar
import anystream.ui.media.MediaScreen
import anystream.ui.media.NewTitleScreen
import anystream.ui.movieModel
import anystream.ui.settings.pages.textsOf
import anystream.ui.util.keepsFocus
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** With the remote control of a TV. */
class RequestTelevisionTest :
    FunSpec({
        test("own requests are posters, and a long press opens what can be done with one") {
            val opened = mutableListOf<Routes>()
            var withdrawn = 0
            val model = ownRequests.copy(
                requests = ownRequests.requests?.map { item -> item.copy(onWithdraw = item.onWithdraw?.let { { withdrawn++ } }) },
            )
            ScreenFixture { RequestsScreen(model, { opened += it }, {}, {}) }.use { screen ->
                screen.focused shouldBe "Dune"
                screen.focusedNode
                    ?.config
                    ?.getOrNull(SemanticsProperties.StateDescription)
                    .shouldNotBeNull() shouldContain "Downloading · 43%"
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(Routes.NewTitle("tmdb:1"))
                screen.press(Key.DirectionCenter, holdFor = 800.milliseconds)
                opened.size shouldBe 1
                screen.focused shouldBe "Withdraw request"
                screen.press(Key.DirectionCenter)
                withdrawn shouldBe 0
                screen.names shouldContain "Withdraw your request for \"Dune\"?"
                screen.focused shouldBe "Cancel"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                withdrawn shouldBe 1
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "The Bear, Season 5"
            }
        }

        test("the focus of own requests stays among them when one is gone") {
            var model by mutableStateOf(ownRequests)
            ScreenFixture { RequestsScreen(model, {}, {}, {}) }.use { screen ->
                screen.press(Key.DirectionRight)
                model = model.copy(requests = model.requests?.filter { it.id != 2 })
                screen.advance(1.seconds)
                screen.focused shouldBe "Dune"
            }
        }

        test("own requests start at the search when there are none, and load the next ones at the end") {
            ScreenFixture { RequestsScreen(RequestsScreenModel(emptyList()), {}, {}, {}) }.use { it.focused shouldBe "Search" }
            var loads = 0
            ScreenFixture { RequestsScreen(ownRequests.copy(hasMore = true, onLoadMore = { loads++ }), {}, {}, {}) }.use {
                loads shouldBe 1
            }
        }

        test("Up and Down lead from one approval to the next, and to the next one when one is gone") {
            val actions = mutableListOf<Pair<Int, RequestAction>>()

            fun row(
                id: Int,
                title: String,
            ) = openRow(request(id, title, RequestProgress.WAITING_FOR_APPROVAL), onAction = { actions += id to it })
            var rows by mutableStateOf(listOf(row(1, "Dune"), row(2, "Alien"), row(3, "Heat")))
            val opened = mutableListOf<Routes>()
            ScreenFixture { RequestsToReviewScreen(RequestsToReviewModel(requests = rows), { opened += it }, {}) }.use { screen ->
                screen.focused shouldBe "Approve: Dune"
                screen.names shouldNotContain "Choose a release: Dune"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Approve: Alien"
                screen.press(Key.DirectionUp)
                screen.press(Key.DirectionCenter)
                rows = rows.drop(1)
                screen.advance(1.seconds)
                screen.focused shouldBe "Approve: Alien"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                // The form comes first, as a press can be a mistake.
                actions shouldBe listOf(1 to RequestAction.OPTIONS, 2 to RequestAction.DENY)
                screen.press(Key.DirectionLeft, times = 2)
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(Routes.NewTitle("tmdb:2"))
                screen.press(Key.DirectionUp)
                listOf("To approve", "In progress", "Done") shouldContain screen.focused
            }
        }

        test("a request in progress has one button, and the others are in its menu") {
            val item = openRow(request(1, "Dune", RequestProgress.PROBLEM))
            val row = item.copy(
                item = RequestToReview(setOf(1), item.request, issue = RequestIssue.NEEDS_CHOICE),
                issue = "The server isn't sure about this one. Choose a release.",
                buttons = listOf(RequestAction.TRY_AGAIN, RequestAction.CHOOSE_RELEASE, RequestAction.SHOW_DOWNLOAD),
                menu = listOf(RequestAction.DENY),
            )
            ScreenFixture { RequestsToReviewScreen(RequestsToReviewModel(requests = listOf(row)), {}, {}) }.use { screen ->
                screen.focused shouldBe "Try again: Dune"
                screen.textsOf("Dune · 2021") shouldContain RequestsToReviewModel.CHOOSE_ELSEWHERE
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "More options for Dune"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Show download"
                screen.names shouldContain "Deny"
                screen.names shouldNotContain "Choose a release"
            }
        }

        test("a denial is a question without a field") {
            var denials = 0
            var isClosed = false
            ScreenFixture { DenialForm(denial.copy(onDeny = { denials++ }, onClose = { isClosed = true })) }.use { screen ->
                screen.fields.shouldBeEmpty()
                screen.focused shouldBe "Cancel"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                denials shouldBe 1
                screen.goBack()
                isClosed shouldBe true
            }
        }

        test("forms start at a choice or their main button") {
            var sent = 0
            val selected = mutableListOf<RequestScope>()
            ScreenFixture { RequestForm(form.copy(onSelect = { selected += it }, onSend = { sent++ })) }.use { screen ->
                screen.focused.shouldNotBeNull() shouldStartWith "Latest season"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                selected shouldBe listOf(RequestScope.ALL_EPISODES)
                screen.moveTo("Request", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                sent shouldBe 1
            }
            ScreenFixture { RequestReview(review.copy(library = null)) }.use { screen ->
                screen.focused shouldBe "Find automatically"
                screen.names shouldNotContain "Choose a release"
                screen.names shouldContain RequestsToReviewModel.CHOOSE_ELSEWHERE
            }
        }

        test("a title is requested with the first press, and the focus stays at what waits for it") {
            var model by mutableStateOf(newTitle)
            model = newTitle.copy(status = newTitle.status.copy(ask = ask.copy(onClick = { model = model.copy(status = downloading) })))
            ScreenFixture { NewTitleScreen(model, {}, {}) }.use { screen ->
                screen.focused shouldBe "Request"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Play when ready"
            }
        }

        test("the screen that waits for a title only has a way back") {
            var backs = 0
            ScreenFixture(hasTabs = false) { PlayWhenReadyScreen(waiting, { backs++ }) }.use { screen ->
                screen.names shouldContain "Downloading · 43% · Season 2 · Episodes 3–5 · 12 min left · 2 of 10 episodes are here"
                screen.focused shouldBe "Back"
                screen.press(Key.DirectionCenter)
                backs shouldBe 1
            }
        }

        test("another episode that is ready can be started with the remote") {
            var plays = 0
            var model by mutableStateOf(waiting.copy(episode = "S2 E3 · Low Tide"))
            ScreenFixture(hasTabs = false) { PlayWhenReadyScreen(model, {}) }.use { screen ->
                screen.names shouldContain "S2 E3 · Low Tide"
                screen.focused shouldBe "Back"
                model = model.copy(ready = ReadyEpisode("Play S2 E5 now", onPlay = { plays++ }))
                screen.advance(1.seconds)
                screen.focused shouldBe "Back"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Play S2 E5 now"
                screen.press(Key.DirectionCenter)
                plays shouldBe 1
            }
        }

        test("a show can be waited for while something else of it can be played") {
            var waits = 0
            val status = TitleStatusModel(isPlayExpected = true)
            ScreenFixture { MediaScreen(movieModel.copy(status = status), {}, {}, {}, {}, onPlayWhenReady = { waits++ }) }.use { screen ->
                screen.focused shouldBe "Resume"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Play when ready"
                screen.press(Key.DirectionCenter)
                waits shouldBe 1
            }
        }

        fun watchable(hasMoved: Boolean) {
            var model by mutableStateOf(movieModel.copy(play = null, status = downloading))
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                val start = screen.focused.shouldNotBeNull()
                if (hasMoved) screen.press(Key.DirectionRight)
                val focused = screen.focused
                if (hasMoved) focused shouldNotBe start
                model = movieModel.copy(status = TitleStatusModel())
                screen.advance(1.seconds)
                screen.focused shouldBe if (hasMoved) focused else "Resume"
            }
        }

        test("the focus goes on to Play once a title can be watched") { watchable(hasMoved = false) }

        test("the focus stays where the user has moved it when a title can be watched") { watchable(hasMoved = true) }

        test("a message doesn't take the focus") {
            var message by mutableStateOf<AppMessage?>(null)
            ScreenFixture {
                Box {
                    Text("Movie", Modifier.keepsFocus(isFirst = true).clickable {})
                    AppMessageBar(message, isTelevision = true)
                }
            }.use { screen ->
                message = AppMessage(AppNotice("\"Dune\" was approved", opens = Routes.Requests, until = Instant.fromEpochSeconds(1)))
                screen.advance(1.seconds)
                screen.names shouldContain "\"Dune\" was approved"
                screen.focused shouldBe "Movie"
            }
        }

        test("the focus stays at the request that was approved") {
            fun row(
                id: Int,
                title: String,
            ) = openRow(request(id, title, RequestProgress.WAITING_FOR_APPROVAL))
            var rows by mutableStateOf(listOf(row(1, "Dune"), row(2, "Alien"), row(3, "Heat")))
            ScreenFixture { RequestsToReviewScreen(RequestsToReviewModel(requests = rows), {}, {}) }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Approve: Alien"
                screen.press(Key.DirectionCenter)
                rows = rows.map { if (it.key == 2) it.copy(buttons = emptyList(), menu = emptyList()) else it }
                screen.advance(1.seconds)
                screen.focused shouldBe "Alien · 2021"
            }
        }

        test("the focus doesn't go to a button that requests or downloads when it appears later") {
            var model by mutableStateOf(newTitle.copy(status = newTitle.status.copy(ask = null)))
            ScreenFixture { NewTitleScreen(model, {}, {}) }.use { screen ->
                screen.focused shouldBe "Watch trailer"
                model = newTitle
                screen.advance(1.seconds)
                screen.names shouldContain "Request"
                screen.focused shouldBe "Watch trailer"
            }
        }

        listOf(true, false).forEach { hasDetails ->
            test("one of several files is chosen ${if (hasDetails) "above the details" else "from the list"}") {
                val chosen = mutableListOf<String>()
                var choice by mutableStateOf<ReleaseFileChoiceModel?>(null)
                val open = FakeSites.fileChoice({ chosen += it }, { chosen += "none" })
                ScreenFixture { ReleaseListScreen(releases.copy(releases = releaseList(fileChoice = choice))) }.use { screen ->
                    if (hasDetails) screen.click("1080p WEB-DL")
                    val before = screen.focused
                    choice = open
                    screen.advance(1.seconds)
                    screen.focused shouldBe breakableReleaseName(open.files.first().name)
                    screen.press(Key.DirectionDown)
                    screen.press(Key.DirectionCenter)
                    chosen shouldBe listOf("b")
                    screen.goBack()
                    chosen shouldBe listOf("b", "none")
                    choice = null
                    screen.advance(1.seconds)
                    screen.names shouldNotContain "Which file?"
                    screen.focused shouldBe before
                }
            }
        }
    })
