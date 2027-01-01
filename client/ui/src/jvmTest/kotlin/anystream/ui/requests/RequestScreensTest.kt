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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.RequestFilter
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.presentation.app.AppMessage
import anystream.presentation.app.AppNotice
import anystream.presentation.app.MainMenuModel
import anystream.presentation.downloads.ServerDownloadsScreenModel
import anystream.presentation.releases.EmptyReleases
import anystream.presentation.releases.EpisodeChoiceModel
import anystream.presentation.releases.KEPT_FILE_CHOICES
import anystream.presentation.releases.ReleaseOrder
import anystream.presentation.releases.ReleaseSort
import anystream.presentation.requests.ApproveAllModel
import anystream.presentation.requests.NewTitleScreenModel
import anystream.presentation.requests.RequestAction
import anystream.presentation.requests.RequestCounts
import anystream.presentation.requests.RequestReleasesModel
import anystream.presentation.requests.RequestsScreenModel
import anystream.presentation.requests.RequestsToReviewModel
import anystream.presentation.requests.TitleStatusModel
import anystream.presentation.server.ServerFeedback
import anystream.routing.Routes
import anystream.ui.ScreenFixture
import anystream.ui.components.AppMessageBar
import anystream.ui.components.BottomNavigation
import anystream.ui.components.SideNavigation
import anystream.ui.forms.QuestionDialog
import anystream.ui.media.MediaScreen
import anystream.ui.media.NewTitleScreen
import anystream.ui.movieModel
import anystream.ui.server.ServerDownloadsScreen
import anystream.ui.settings.pages.textsOf
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private fun phone(content: @Composable () -> Unit) =
    ScreenFixture(390, 1200, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

private fun tablet(content: @Composable () -> Unit) =
    ScreenFixture(1194, 834, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

private fun ScreenFixture.isDisabled(name: String) = nodes.any { it.name == name && SemanticsProperties.Disabled in it.config }

@Composable
private fun LongQuestion() = QuestionDialog("Approve?", null, "Automatically", onDismiss = {}, onConfirm = {})

class RequestScreensTest :
    FunSpec({
        test("a title that isn't here is requested with its main button, and can be waited for then") {
            var clicks = 0
            var model by mutableStateOf(newTitle.copy(status = newTitle.status.copy(ask = ask.copy(onClick = { clicks++ }))))
            var waits = 0
            phone { NewTitleScreen(model, {}, {}, onPlayWhenReady = { waits++ }) }.use { screen ->
                screen.names shouldContain "Not in your library"
                screen.names shouldContain "Season 5"
                screen.names shouldContain "Watch trailer"
                screen.names shouldNotContain "More"
                screen.click("Request")
                clicks shouldBe 1

                model = model.copy(status = downloading)
                screen.advance(1.seconds)
                screen.names shouldContain "Downloading · 43% · 12 min left"
                screen.names shouldNotContain "Request"
                screen.click("Play when ready")
                waits shouldBe 1
            }
        }

        test("a request is only withdrawn after a question") {
            var withdrawn = 0
            val model = newTitle.copy(status = downloading.copy(onWithdraw = { withdrawn++ }))
            phone { NewTitleScreen(model, {}, {}) }.use { screen ->
                screen.click("More")
                screen.names shouldNotContain "Choose a release"
                screen.click("Withdraw request")
                withdrawn shouldBe 0
                screen.names shouldContain "Withdraw your request for \"Dune\"?"
                screen.click("Withdraw")
                withdrawn shouldBe 1
            }
        }

        test("a title that can't be shown says why") {
            var retries = 0
            phone { NewTitleScreen(NewTitleScreenModel.LoadingFailed(onRetry = { retries++ }), {}, {}) }.use { screen ->
                screen.names shouldContain "Couldn't load this title"
                screen.click("Try again")
                retries shouldBe 1
            }
            phone { NewTitleScreen(NewTitleScreenModel.NotFound(), {}, {}) }.use { screen ->
                screen.names shouldContain "This title isn't available"
            }
        }

        test("the page of a title in the library requests what is missing, and tells who has asked for it") {
            var clicks = 0
            var opened = 0
            val status = TitleStatusModel(ask = ask.copy(isMain = false, onClick = { clicks++ }), requestedBy = "Requested by Anna")
            phone { MediaScreen(movieModel.copy(status = status), {}, {}, {}, {}, onRequestsClick = { opened++ }) }.use { screen ->
                screen.names shouldNotContain "Request"
                screen.names shouldContain "Resume"
                screen.click("Requested by Anna")
                opened shouldBe 1
                screen.click("More")
                screen.click("Request episodes")
                clicks shouldBe 1
            }
            phone { MediaScreen(movieModel.copy(play = null, status = downloading), {}, {}, {}, {}) }.use { screen ->
                screen.names shouldContain "Play when ready"
                screen.names shouldContain "Downloading · 43% · 12 min left"
                screen.names shouldNotContain "Not available in your library"
            }
        }

        test("what happened to a request is told once") {
            var shown = 0
            val feedback = ServerFeedback("Requested", onShown = { shown++ })
            phone { NewTitleScreen(newTitle.copy(status = newTitle.status.copy(feedback = feedback)), {}, {}) }.use { screen ->
                screen.names shouldContain "Requested"
                screen.advance(10.seconds)
                shown shouldBe 1
            }
        }

        test("the form offers the latest season first, and nothing that is already here") {
            val selected = mutableListOf<RequestScope>()
            var sent = 0
            val (latest, all) = form.choices
            val model = form.copy(
                choices = listOf(
                    latest.copy(isSelected = false, isEnabled = false, note = "Already in your library"),
                    all.copy(isSelected = true),
                ),
                error = "You've requested a lot today. Try again tomorrow.",
                onSelect = { selected += it },
                onSend = { sent++ },
            )
            listOf(::phone, ::tablet).forEach { open ->
                selected.clear()
                sent = 0
                open { RequestForm(model) }.use { screen ->
                    screen.names shouldContain "You've requested a lot today. Try again tomorrow."
                    screen.isDisabled("Latest season").shouldBeTrue()
                    screen.click("Latest season")
                    selected.shouldBeEmpty()
                    screen.click("All episodes")
                    selected shouldBe listOf(RequestScope.ALL_EPISODES)
                    screen.click("Request")
                    sent shouldBe 1
                }
            }
            phone { RequestForm(form.copy(canSend = false, onSend = { sent = 5 })) }.use { screen ->
                screen.isDisabled("Request").shouldBeTrue()
                screen.click("Request")
                sent shouldBe 1
            }
        }

        test("own requests open their title, and can be taken back or sent again") {
            val opened = mutableListOf<Routes>()
            val calls = mutableListOf<String>()
            val model = ownRequests.copy(
                requests = ownRequests.requests?.map { item ->
                    item.copy(
                        onWithdraw = item.onWithdraw?.let { { calls += "withdraw ${item.id}" } },
                        onRequestAgain = item.onRequestAgain?.let { { calls += "again ${item.id}" } },
                    )
                },
            )
            phone { RequestsScreen(model, { opened += it }, {}, {}) }.use { screen ->
                screen.textsOf("Dune · 2021") shouldContainInOrder listOf("New", "Downloading · 43% · 12 min left", "Requested yesterday")
                screen.textsOf("The Bear · 2021") shouldContainInOrder
                    listOf(
                        "Season 5",
                        "9 of 10 episodes · Not found yet. The server keeps looking.",
                        "Requested yesterday",
                    )
                screen.textsOf("A Rather Long Title for a Movie That Nobody Knows · 2021") shouldContain "Too long for our disk"
                screen.click("Dune · 2021")
                opened shouldBe listOf(Routes.NewTitle("tmdb:1"))
                screen.click("More options for Dune")
                screen.click("Withdraw request")
                calls.shouldBeEmpty()
                screen.click("Withdraw")
                screen.click("More options for A Rather Long Title for a Movie That Nobody Knows")
                screen.click("Request again")
                calls shouldBe listOf("withdraw 1", "again 3")
            }
        }

        test("without requests the list leads to the search, and a failure isn't an empty list") {
            var searches = 0
            phone { RequestsScreen(RequestsScreenModel(emptyList()), {}, { searches++ }, {}) }.use { screen ->
                screen.names shouldContain "No requests yet. Search for a movie or show that isn't in your library."
                screen.click("Search")
                searches shouldBe 1
            }
            phone { RequestsScreen(RequestsScreenModel(failure = "Couldn't load your requests"), {}, {}, {}) }.use { screen ->
                screen.names shouldContain "Couldn't load your requests"
                screen.names shouldContain "Try again"
            }
        }

        test("the next requests are loaded at the end") {
            var loads = 0
            phone { RequestsScreen(ownRequests.copy(hasMore = true, onLoadMore = { loads++ }), {}, {}, {}) }.use {
                loads shouldBe 1
            }
        }

        test("each request has its buttons, and a busy one does nothing") {
            val actions = mutableListOf<RequestAction>()
            val filters = mutableListOf<RequestFilter>()
            var row by mutableStateOf(openRow(request(1, "Dune", RequestProgress.WAITING_FOR_APPROVAL), onAction = { actions += it }))
            phone {
                RequestsToReviewScreen(RequestsToReviewModel(requests = listOf(row), onFilter = { filters += it }), {}, {})
            }.use { screen ->
                screen.textsOf("Dune · 2021") shouldContain "Anna · yesterday"
                screen.click("In progress")
                filters shouldBe listOf(RequestFilter.ACTIVE)
                screen.click("Approve: Dune")
                screen.click("Choose a release: Dune")
                screen.click("Deny: Dune")
                screen.click("More options for Dune")
                screen.click("Library and quality…")
                actions shouldBe
                    listOf(RequestAction.APPROVE, RequestAction.CHOOSE_RELEASE, RequestAction.DENY, RequestAction.OPTIONS)
                row = row.copy(isBusy = true)
                screen.advance(1.seconds)
                screen.click("Approve: Dune")
                screen.click("Deny: Dune")
                actions.size shouldBe 4
            }
        }

        test("all requests are only approved after a question") {
            var approvals = 0
            val waiting = requestsToReview.waiting?.copy(onApprove = { approvals++ })
            phone { RequestsToReviewScreen(RequestsToReviewModel(requests = emptyList(), waiting = waiting), {}, {}) }.use { screen ->
                screen.names shouldContain "12 requests are still waiting."
                screen.click("Approve all")
                approvals shouldBe 0
                screen.names shouldContain "Approve 12 requests?"
                screen.names shouldContain "3 of them were deleted earlier."
                val buttons = screen.run { nodes.filter { it.name == "Approve all" } }
                checkNotNull(buttons.last().config[SemanticsActions.OnClick].action)()
                approvals shouldBe 1
            }
        }

        test("whoever doesn't manage downloads sees no requests of others") {
            phone { RequestsToReviewScreen(RequestsToReviewModel(isForbidden = true), {}, {}) }.use { screen ->
                screen.names shouldNotContain "To approve"
                screen.names shouldContain "You can't see these requests. Ask a server administrator for access."
            }
        }

        test("an approval says what it means, and can't be sent before that is known") {
            var approvals = 0
            var choices = 0
            var model by mutableStateOf(review.copy(onApprove = { approvals++ }, onChooseRelease = { choices++ }))
            phone { RequestReview(model) }.use { screen ->
                screen.names shouldContain "10 episodes · about 32 GB · 41 GB free"
                screen.names shouldContain "4 deleted episodes come back"
                screen.names shouldContain "Library"
                screen.names shouldNotContain "Policy"
                screen.click("Choose a release")
                screen.click("Find automatically")
                model = model.copy(canApprove = false)
                screen.advance(1.seconds)
                screen.click("Find automatically")
                approvals to choices shouldBe (1 to 1)
            }
        }

        test("a denial can have a reason") {
            var reason = ""
            var denials = 0
            phone { DenialForm(denial.copy(onReasonChanged = { reason = it }, onDeny = { denials++ })) }.use { screen ->
                screen.names shouldContain "Anna will see it."
                screen.enterText("Too long")
                reason shouldBe "Too long"
                screen.click("Deny")
                denials shouldBe 1
            }
        }

        test("the best release has a button, and the others are read before they are downloaded") {
            val downloads = mutableListOf<Pair<String, String?>>()
            val list = releaseList { release, order, _ -> downloads += release.id to order }
            phone { ReleaseListScreen(releases.copy(releases = list)) }.use { screen ->
                screen.names.count { it.startsWith("Download ") } shouldBe 1
                screen.click("Download The.Bear.S05.a.1080p.WEB-DL.H264-GROUP")
                screen.names shouldNotContain "480p DVD"
                screen.click("Not suitable (1)")
                screen.click("480p DVD")
                screen.names shouldContain "Too few seeders"
                screen.click("Download anyway")
                downloads shouldBe listOf("a" to null, "d" to null)
            }
        }

        test("the best match is named at once, also while the order stays for somebody who touches the list") {
            val (fox, lynx) = scoredReleases.suitable
            var list by mutableStateOf(releaseList(best = fox, others = listOf(lynx)))
            phone { ReleaseListScreen(releases.copy(releases = list)) }.use { screen ->
                screen.names shouldContain "FOX"
                screen.textsOf("FOX") shouldContain "93% · Best match"
                screen.drag(screen.boundsOf("3 of 4 sites finished").center, 0f, holdFor = Duration.ZERO)
                list = releaseList(best = lynx, others = listOf(fox))
                screen.advance(60.milliseconds)
                screen.textsOf("LYNX") shouldContain "61% · Best match"
                screen.textsOf("FOX") shouldContain "93%"
                (screen.boundsOf("FOX").top < screen.boundsOf("LYNX").top).shouldBeTrue()
            }
        }

        test("when the file is as good, it is said first and nothing is called the best match") {
            val asGood = release("a", refusals = listOf(Refusal(RefusalReason.FILE_AS_GOOD)))
            val list = releaseList(asGood, noneBetterText = "No release is better than your file (1080p WEB-DL).")
            phone { ReleaseListScreen(releases.copy(releases = list)) }.use { screen ->
                screen.names shouldContain "No release is better than your file (1080p WEB-DL)."
                screen.names.none { "Best match" in it } shouldBe true
                screen.names.count { it.startsWith("Download ") } shouldBe 1
            }
        }

        test("the files that a release replaces are named before it is downloaded") {
            val downloads = mutableListOf<Pair<String, Boolean>>()
            val own = release("a", replacedFiles = listOf("my recording.mkv"))
            val season = release("b", quality = "720p WEB-DL", keptFiles = listOf("mine.mkv"))
            val list = releaseList(own, listOf(season)) { release, _, replacesKept -> downloads += release.id to replacesKept }
            phone { ReleaseListScreen(releases.copy(releases = list)) }.use { screen ->
                screen.click("Download ${own.name}")
                downloads shouldBe emptyList()
                screen.names shouldContain "my recording.mkv"
                screen.click("Download and replace")
                downloads shouldBe listOf("a" to false)
            }
            phone { ReleaseListScreen(releases.copy(releases = list)) }.use { screen ->
                screen.click(screen.names.first { it.startsWith("720p WEB-DL") })
                screen.names shouldContain "mine.mkv"
                screen.click(KEPT_FILE_CHOICES.last().first)
                screen.click("Download and replace")
                downloads.last() shouldBe ("b" to true)
            }
        }

        test("releases can be sorted") {
            val orders = mutableListOf<ReleaseOrder>()
            val list = releaseList(order = ReleaseOrder(ReleaseSort.SIZE), onSort = { orders += it })
            phone { ReleaseListScreen(releases.copy(releases = list)) }.use { screen ->
                screen.click("Sort")
                screen.click("Smallest first")
                screen.click("Sort")
                screen.click("Quality")
                orders shouldBe listOf(ReleaseOrder(ReleaseSort.SIZE).reversed, ReleaseOrder(ReleaseSort.QUALITY))
            }
        }

        test("a release whose numbers aren't clear needs an answer first") {
            val downloads = mutableListOf<Pair<String, String?>>()
            val unclear = release("a", choices = listOf(EpisodeChoiceModel("dvd", "DVD order"), EpisodeChoiceModel("aired", "Aired order")))
            val list = releaseList(best = null, others = emptyList(), unsuitable = listOf(unclear)) { release, order, _ ->
                downloads += release.id to order
            }
            phone { ReleaseListScreen(releases.copy(releases = list)) }.use { screen ->
                screen.names shouldContain "No suitable releases"
                screen.click("1080p WEB-DL")
                screen.click("Download")
                downloads.shouldBeEmpty()
                screen.click("Aired order")
                screen.click("Download")
                downloads shouldBe listOf("a" to "aired")
            }
        }

        test("the seasons of a request are above the releases on phones and beside them on tablets") {
            val selected = mutableListOf<Int>()
            val model = releases.copy(onSelectSeason = { selected += it })
            phone { ReleaseListScreen(model) }.use { screen ->
                screen.click("Season 3 · 10 missing")
            }
            tablet { ReleaseListScreen(model) }.use { screen ->
                screen.click("Season 1")
                (screen.boundsOf("Season 1").right < screen.boundsOf("2160p WEB-DL HDR").left).shouldBeTrue()
            }
            selected shouldBe listOf(3, 1)
        }

        test("the list of releases ends with Done once something was added") {
            var closed = 0
            var rest = 0
            var model by mutableStateOf(RequestReleasesModel("Releases for Dune", releaseList(), onClose = { closed++ }))
            phone { ReleaseListScreen(model) }.use { screen ->
                screen.names shouldNotContain "Done"
                model = model.copy(hasAdded = true, onFindRest = { rest++ })
                screen.advance(1.seconds)
                screen.click("Find the rest automatically")
                screen.click("Done")
                closed to rest shouldBe (1 to 1)
            }
            val empty = releaseList(null, emptyList(), emptyList(), EmptyReleases("No releases found", "Try again later."))
            phone { ReleaseListScreen(RequestReleasesModel("Releases for Dune", empty)) }.use { screen ->
                screen.names shouldContain "No releases found\nTry again later."
            }
        }

        test("the list of releases leads to the file names when they are missing") {
            var opened = 0
            val model = RequestReleasesModel("Releases for Dune", failure = "Set up file names first.", onSetUpFileNames = { opened++ })
            phone { ReleaseListScreen(model) }.use { screen ->
                screen.click("Set up file names")
                opened shouldBe 1
            }
        }

        test("a message about a request is shown for some seconds, and opens what it's about") {
            var shown = 0
            var opened = 0
            val notice = AppNotice("\"Dune\" is ready to watch", "It's here", opens = Routes.Requests, until = Instant.fromEpochSeconds(1))
            val message = AppMessage(notice, onShown = { shown++ }, onOpen = { opened++ })
            phone { AppMessageBar(message, isTelevision = false) }.use { screen ->
                screen.names shouldContain "\"Dune\" is ready to watch"
                screen.click("Open")
                opened shouldBe 1
                shown shouldBe 0
                screen.advance(6.seconds)
                shown shouldBe 1
            }
            ScreenFixture(hasTabs = false) { AppMessageBar(message, isTelevision = true) }.use { screen ->
                screen.names shouldNotContain "Open"
            }
        }

        test("the badges count requests together with what else is new") {
            fun ScreenFixture.badge(name: String) = node(name).config.getOrNull(SemanticsProperties.StateDescription)
            val counts = RequestCounts(news = 1, waiting = 2)
            phone { BottomNavigation(Routes.Home, {}, newEpisodesCount = 3, attentionCount = 1, requests = counts) }.use { screen ->
                screen.badge("Library") shouldBe "New episodes: 3. Requests: 1"
                screen.badge("Settings") shouldBe "Needs attention: 1. Requests: 2"
            }

            fun side(isListBeside: Boolean) =
                ScreenFixture(
                    navigation = {
                        val menu = MainMenuModel(onServerClicked = {}, attentionCount = 1, onDownloadsClicked = {})
                        SideNavigation(Routes.Home, it, menu = menu, isListBeside = isListBeside, requests = counts)
                    },
                    screens = mapOf("screen" to {}),
                )
            side(isListBeside = true).use { screen ->
                screen.badge("Library") shouldBe "Requests: 1"
                screen.badge("Downloads") shouldBe "Requests: 2"
                screen.badge("Server") shouldBe "Needs attention: 1"
                screen.badge("Settings").shouldBeNull()
            }
            side(isListBeside = false).use { screen -> screen.badge("Settings") shouldBe "Needs attention: 1. Requests: 2" }
        }

        test("the row that leads to the requests is also there without a program that downloads") {
            var opened = 0
            val model = ServerDownloadsScreenModel(
                downloads = emptyList(),
                problems = listOf("No program is connected"),
                waitingRequests = 3,
                onRequestsClicked = { opened++ },
            )
            phone { ServerDownloadsScreen(model, {}) }.use { screen ->
                screen.textsOf("Requests") shouldContain "3"
                screen.click("Requests")
                opened shouldBe 1
            }
        }

        test("the bar only approves the requests that it counts") {
            val approved = mutableListOf<Int>()
            val model = RequestsToReviewModel(
                requests = emptyList(),
                approveAll = ApproveAllModel(3, "1 of them was deleted earlier.") { approved += 3 },
                waiting = ApproveAllModel(2) { approved += 2 },
            )
            phone { RequestsToReviewScreen(model, {}, {}) }.use { screen ->
                screen.click("Approve all")
                screen.names shouldContain "Approve 2 requests?"
                val buttons = screen.run { nodes.filter { it.name == "Approve all" } }
                checkNotNull(buttons.last().config[SemanticsActions.OnClick].action)()
                approved shouldBe listOf(2)
            }
        }

        test("a question that nobody can answer anymore doesn't come back") {
            val waiting = ApproveAllModel(1)
            var model by mutableStateOf(RequestsToReviewModel(requests = emptyList(), waiting = waiting))
            phone { RequestsToReviewScreen(model, {}, {}) }.use { screen ->
                screen.click("Approve all")
                screen.names shouldContain "Approve 1 request?"
                model = model.copy(waiting = null)
                screen.advance(1.seconds)
                model = model.copy(waiting = waiting)
                screen.advance(1.seconds)
                screen.names shouldNotContain "Approve 1 request?"
            }
            var title by mutableStateOf(newTitle.copy(status = downloading))
            phone { NewTitleScreen(title, {}, {}) }.use { screen ->
                screen.click("More")
                screen.click("Withdraw request")
                screen.names shouldContain "Withdraw your request for \"Dune\"?"
                title = title.copy(status = downloading.copy(onWithdraw = null))
                screen.advance(1.seconds)
                title = title.copy(status = downloading)
                screen.advance(1.seconds)
                screen.names shouldNotContain "Withdraw your request for \"Dune\"?"
            }
            var own by mutableStateOf(ownRequests)
            phone { RequestsScreen(own, {}, {}, {}) }.use { screen ->
                screen.click("More options for Dune")
                screen.click("Withdraw request")
                screen.names shouldContain "Withdraw your request for \"Dune\"?"
                own = ownRequests.copy(requests = ownRequests.requests?.map { it.copy(onWithdraw = null) })
                screen.advance(1.seconds)
                screen.names shouldNotContain "Withdraw your request for \"Dune\"?"
                own = ownRequests
                screen.advance(1.seconds)
                screen.names shouldNotContain "Withdraw your request for \"Dune\"?"
            }
        }

        test("buttons are below each other when their words don't fit") {
            fun large(
                scale: Float,
                content: @Composable () -> Unit,
            ) = ScreenFixture(360, 1200, Density(1f, scale), isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

            fun ScreenFixture.areBeside(
                first: String,
                second: String,
            ) = boundsOf(first).right < boundsOf(second).left
            large(1f) { RequestReview(review) }.use { it.areBeside("Choose a release", "Find automatically") shouldBe true }
            large(1.5f) { RequestReview(review) }.use { screen ->
                screen.areBeside("Choose a release", "Find automatically") shouldBe false
                screen.boundsOf("Find automatically").width shouldBe screen.boundsOf("Choose a release").width
            }
            large(1.5f) { ReleaseListScreen(releases) }.use { it.areBeside("Find the rest automatically", "Done") shouldBe false }
            large(1f) { LongQuestion() }.use { it.areBeside("Cancel", "Automatically") shouldBe true }
            large(2f) { LongQuestion() }.use { it.areBeside("Cancel", "Automatically") shouldBe false }
        }
    })
