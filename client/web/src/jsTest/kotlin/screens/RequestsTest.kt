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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.SearchDropdown
import anystream.components.SearchDropdownState
import anystream.components.YourLists
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.MediaExtras
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.RequestProgress
import anystream.models.RequestState
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.CreateRequestBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.EpisodesOffer
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MediaRequest
import anystream.models.api.MovieResponse
import anystream.models.api.RequestOptions
import anystream.models.api.RequestReview
import anystream.models.api.RequestTitle
import anystream.models.api.RequestToReview
import anystream.models.api.RequestsCount
import anystream.models.api.RequestsResponse
import anystream.models.api.RequestsResult
import anystream.models.api.RequestsToReviewResponse
import anystream.models.api.SearchResponse
import anystream.models.api.SeasonOffer
import anystream.models.api.TvShowResponse
import anystream.playerMediaLinkId
import anystream.presentation.media.KnownTitle
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import anystream.presentation.releases.ReleaseListPresenter
import anystream.presentation.requests.ApproveAllModel
import anystream.presentation.requests.NewTitleScreenPresenter
import anystream.presentation.requests.NewTitleScreenProps
import anystream.presentation.requests.PlayWhenReadyModel
import anystream.presentation.requests.ReadyEpisode
import anystream.presentation.requests.RequestReleasesPresenter
import anystream.presentation.requests.RequestsScreenPresenter
import anystream.presentation.requests.RequestsScreenProps
import anystream.presentation.requests.RequestsToReviewModel
import anystream.presentation.requests.TitleProgress
import anystream.presentation.requests.TitleStatusPresenter
import anystream.presentation.requests.TitleStep
import anystream.routing.newTitleAddress
import anystream.settle
import anystream.util.RecentSearches
import anystream.util.RequestsMemory
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLTextAreaElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val REQUESTS = "/api/requests"
private const val DUNE = "wire:movie:1"
private const val BEAR = "wire:tv:5"

/** Asking for titles, following them, and approving what others have asked for. */
class RequestsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val address = window.location.href
    private val server = FakeServer()
    private val router = FakeRouter()
    private val start = Instant.parse("2026-06-10T10:00:00Z")
    private val anna = UserPublic(UserId("anna"), "anna", "Anna")
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        RecentSearches(UserId("user")).clear()
        RequestsMemory(UserId("user")).isShown = false
        window.history.replaceState(null, "", address)
    }

    private fun request(
        id: Int = 1,
        remoteId: String = DUNE,
        metadataId: String? = null,
        kind: MediaKind = MediaKind.MOVIE,
        title: String = "Dune",
        season: Int? = null,
        progress: RequestProgress = RequestProgress.WAITING_FOR_APPROVAL,
        fraction: Float? = null,
        canPlay: Boolean = false,
        answer: String? = null,
        canWithdraw: Boolean = false,
    ) = MediaRequest(
        id = id,
        remoteId = remoteId,
        metadataId = metadataId?.let(::MetadataId),
        mediaKind = kind,
        title = title,
        year = 2021,
        season = season,
        progress = progress,
        fraction = fraction,
        canPlay = canPlay,
        answer = answer,
        createdAt = start,
        isActive = progress != RequestProgress.DENIED && progress != RequestProgress.ENDED,
        canWithdraw = canWithdraw,
    )

    private fun movie(id: String) =
        Movie(
            id = MetadataId(id),
            title = "Dune",
            overview = "",
            tmdbId = 1,
            imdbId = null,
            runtime = 90.minutes,
            releaseDate = null,
            createdAt = start,
            contentRating = null,
        )

    private fun answerTitle(
        id: String,
        page: MediaLookupResponse,
        options: RequestOptions,
    ) {
        listOf(id, id.replace(":", "%3A")).forEach { name ->
            server.bodies["$REQUESTS/titles/$name"] = json.encodeToString(page)
            server.bodies["$REQUESTS/titles/$name/options"] = json.encodeToString(options)
        }
    }

    private fun answerOwn(vararg requests: MediaRequest) {
        server.bodies[REQUESTS] = json.encodeToString(RequestsResponse(requests.toList(), canRequest = true))
    }

    private fun allow(permission: Permission = Permission.ViewCollection) = server.session.writePermissions(setOf(permission))

    private fun show(content: @Composable () -> Unit) {
        composition = renderComposable(root) { FakeApp(server.client, router) { content() } }
    }

    private fun showNewTitle(remoteId: String) {
        val client = server.client
        val releases = RequestReleasesPresenter(client, ReleaseListPresenter(client))
        val presenter = NewTitleScreenPresenter(client, TitleStatusPresenter(client), releases)
        val props = NewTitleScreenProps(remoteId)
        show { NewTitleScreen(remoteId, presenter.model(props)) }
    }

    private fun text() = root.textContent.orEmpty()

    private fun buttons(name: String) =
        root.all("button").filter { it.textContent?.trim() == name || it.getAttribute("aria-label") == name }

    private fun button(name: String) = buttons(name).single() as HTMLButtonElement

    private suspend fun choose(
        menu: String,
        entry: String,
    ) {
        button(menu).click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").single { it.textContent?.trim() == entry }.click()
        waitUntil { root.all("dialog").isNotEmpty() }
    }

    private fun dialogButton(name: String) = root.all("dialog button").single { it.textContent?.trim() == name } as HTMLButtonElement

    @Test
    fun aMovieIsRequestedWithOneClickAndFollowed() =
        runTest {
            allow()
            val extras = MediaExtras(genreNames = listOf("Science fiction"))
            answerTitle(DUNE, MovieResponse(movie(DUNE), extras = extras), RequestOptions(canRequest = true))
            showNewTitle(DUNE)
            waitUntil { buttons("Request").isNotEmpty() }
            assertContains(text(), "Not in your library")
            assertContains(text(), "Science fiction")
            assertTrue(buttons("Add to library").isEmpty())

            val sent = request(progress = RequestProgress.DOWNLOADING, fraction = 0.43f, canWithdraw = true)
            server.results[REQUESTS] = json.encodeToString(sent)
            server.bodies["$REQUESTS/1"] = json.encodeToString(sent)
            answerTitle(DUNE, MovieResponse(movie(DUNE)), RequestOptions(canRequest = true, request = sent))
            button("Request").click()
            // The message comes right after the status.
            waitUntil { "43%" in text() && "Requested" in text() }
            assertEquals("Downloading43%", root.querySelector(".as-title-progress-head")?.textContent)
            assertEquals(DUNE, json.decodeFromString<CreateRequestBody>(server.changes.first()).remoteId)
            assertContains(text(), "Requested")
            assertTrue(buttons("Request").isEmpty())
            assertEquals(1, root.all(".as-title-progress-bar").size)
            button("Play when ready").click()
            assertEquals(DUNE, waitingTitle.value?.title?.id)
            assertEquals(false, waitingTitle.value?.isStored)
            waitingTitle.value = null

            choose("More", "Withdraw request")
            assertContains(text(), "Withdraw your request for \"Dune\"?")
            answerTitle(DUNE, MovieResponse(movie(DUNE)), RequestOptions(canRequest = true))
            server.results["$REQUESTS/1"] = ""
            dialogButton("Withdraw request").click()
            waitUntil { buttons("Request").isNotEmpty() }
            assertContains(server.requests, "DELETE $REQUESTS/1")
        }

    @Test
    fun theLatestSeasonOfAShowIsTheDefault() =
        runTest {
            allow()
            val show = TvShow(MetadataId(BEAR), "The Bear", 1, "", firstAirDate = null, createdAt = start)
            val seasons = listOf("Season 1", "Blood War").mapIndexed { index, name ->
                TvSeason(MetadataId("s${index + 1}"), name, "", index + 1, airDate = null, tmdbId = null)
            }
            val options = RequestOptions(
                canRequest = true,
                latestSeason = SeasonOffer(2, episodeCount = 10, upcomingCount = 3),
                allEpisodes = EpisodesOffer(seasonCount = 2, episodeCount = 18, isHere = true),
            )
            answerTitle(BEAR, TvShowResponse(show, seasons), options)
            showNewTitle(BEAR)
            waitUntil { buttons("Request").isNotEmpty() }
            assertEquals(listOf<String?>("Season 1", "Season 2 · Blood War"), root.all(".as-new-seasons li").map { it.textContent })
            button("Request").click()
            waitUntil { root.all("dialog").isNotEmpty() }
            assertContains(text(), "Request The Bear")
            assertContains(text(), "Season 2 · 10 episodes · 3 haven't aired yet")
            val choices = root.all("dialog input[type=radio]").map { it as HTMLInputElement }
            assertEquals(listOf(true to false, false to true), choices.map { it.checked to it.disabled })

            server.failures["POST $REQUESTS"] = """{"problem":"TOO_MANY"}"""
            dialogButton("Request").click()
            waitUntil { "You've requested a lot today" in text() }
            assertEquals(1, root.all("dialog").size)

            server.failures.clear()
            val sent = request(2, BEAR, kind = MediaKind.TV, title = "The Bear", season = 2)
            server.results[REQUESTS] = json.encodeToString(sent)
            answerTitle(BEAR, TvShowResponse(show, seasons), RequestOptions(canRequest = true, request = sent))
            dialogButton("Request").click()
            waitUntil { root.all("dialog").isEmpty() }
            assertContains(text(), "Waiting for approval")
        }

    @Test
    fun whatIsNotAllowedDoesNotExist() =
        runTest {
            allow()
            listOf(DUNE, DUNE.replace(":", "%3A")).forEach {
                server.failures["GET $REQUESTS/titles/$it"] = """{"problem":"TITLE_NOT_FOUND"}"""
            }
            showNewTitle(DUNE)
            waitUntil { "This title isn't available" in text() }
            assertContains(text(), "This title isn't available")
            assertTrue(buttons("Try again").isEmpty())
        }

    @Test
    fun aMovieWithoutAFileIsRequestedOnItsPage() =
        runTest {
            allow()
            server.bodies["/api/media/dune"] = json.encodeToString<MediaLookupResponse>(MovieResponse(movie("dune")))
            answerTitle("dune", MovieResponse(movie("dune")), RequestOptions(canRequest = true))
            val presenter = MediaScreenPresenter(server.client)
            val props = MediaScreenProps(MetadataId("dune"), WatchedChanges(server.client, MainScope()))
            show { MediaScreen(presenter.model(props)) }
            waitUntil { buttons("Request").isNotEmpty() }
            assertTrue(buttons("Play").isEmpty())
            server.results[REQUESTS] = json.encodeToString(request(metadataId = "dune", progress = RequestProgress.STARTING))
            button("Request").click()
            waitUntil { "Starting the download" in text() }
            assertEquals(1, buttons("Play when ready").size)
        }

    @Test
    fun aRequestedMovieStartsByItself() =
        runTest {
            allow()
            val loading = request(metadataId = "dune", progress = RequestProgress.DOWNLOADING, fraction = 0.43f)
            answerTitle("dune", MovieResponse(movie("dune")), RequestOptions(canRequest = true, request = loading))
            server.bodies["$REQUESTS/1"] = json.encodeToString(loading)
            server.bodies["/api/media/dune"] = json.encodeToString<MediaLookupResponse>(MovieResponse(movie("dune")))
            try {
                waitingTitle.value = WaitingTitle(KnownTitle("dune", MovieResponse(movie("dune"))), isStored = true)
                show { PlayWhenReady() }
                waitUntil { "43%" in text() }
                assertEquals("Dune", root.querySelector("dialog h1")?.textContent)
                assertContains(text(), "Starts playing when it's ready")
                button("Back").click()
                waitUntil { root.all("dialog").isEmpty() }
                assertEquals(null, waitingTitle.value)

                val file = MediaLink(
                    id = MediaLinkId("file"),
                    metadataId = MetadataId("dune"),
                    directoryId = DirectoryId("movies"),
                    filePath = "/movies/Dune.mkv",
                    descriptor = Descriptor.VIDEO,
                    mediaKind = MediaKind.MOVIE,
                    type = MediaLinkType.LOCAL,
                    lifecycleState = "READY",
                    createdAt = start,
                    updatedAt = start,
                )
                val stored = MovieResponse(movie("dune"), mediaLinks = listOf(file))
                server.bodies["/api/media/dune"] = json.encodeToString<MediaLookupResponse>(stored)
                waitingTitle.value = WaitingTitle(KnownTitle("dune", MovieResponse(movie("dune"))), isStored = true)
                waitUntil { playerMediaLinkId.value != null }
                assertEquals(MediaLinkId("file"), playerMediaLinkId.value)
                waitUntil { root.all("dialog").isEmpty() }
                assertEquals(null, waitingTitle.value)
            } finally {
                waitingTitle.value = null
                playerMediaLinkId.value = null
            }
        }

    @Test
    fun anotherEpisodeThatIsReadyOnlyStartsWithItsButton() =
        runTest {
            allow()
            var plays = 0
            val waiting = PlayWhenReadyModel(
                title = "Harbor",
                episode = "S1 E1 · Low Tide",
                progress = TitleProgress(TitleStep.PROBLEM, "This episode isn't part of your request"),
                ready = ReadyEpisode("Play S1 E3 now", onPlay = { plays++ }),
            )
            show { PlayWhenReadyPage(waiting, onClose = {}) }
            waitUntil { "S1 E1 · Low Tide" in text() }
            assertContains(text(), "This episode isn't part of your request")
            assertTrue("Starts playing when it's ready" !in text())
            button("Play S1 E3 now").click()
            assertEquals(1, plays)
        }

    @Test
    fun managersSeeWhoHasAskedForATitle() =
        runTest {
            allow(Permission.ManageTorrents)
            server.bodies["/api/media/dune"] = json.encodeToString<MediaLookupResponse>(MovieResponse(movie("dune")))
            answerRows(RequestToReview(setOf(1), request(metadataId = "dune"), RequestState.OPEN, requesters = listOf(anna)))
            val presenter = MediaScreenPresenter(server.client)
            val props = MediaScreenProps(MetadataId("dune"), WatchedChanges(server.client, MainScope()))
            show { MediaScreen(presenter.model(props)) }
            waitUntil { "Requested by Anna" in text() }
            val link = root.all(".as-media-availability a").single { it.textContent == "Requested by Anna" }
            assertEquals("/downloads/requests", link.getAttribute("href"))
            // They have better ways to get it.
            assertTrue(buttons("Request").isEmpty())
        }

    private fun showOwn() {
        val presenter = RequestsScreenPresenter(server.client)
        val props = RequestsScreenProps()
        show { RequestsScreen(presenter.model(props)) }
    }

    @Test
    fun theOwnRequestsLeadToTheirTitles() =
        runTest {
            allow()
            answerOwn(
                request(1, progress = RequestProgress.DOWNLOADING, fraction = 0.5f, canWithdraw = true),
                request(2, "wire:tv:2", "show", MediaKind.TV, "Harbor", season = 5, progress = RequestProgress.READY, canPlay = true),
                request(3, "wire:movie:3", title = "Alien", progress = RequestProgress.DENIED, answer = "Too long"),
            )
            showOwn()
            waitUntil { root.all(".as-own-requests li").size == 3 }
            assertContains(text(), "Downloading · 50%")
            assertContains(text(), "Season 5 · Requested")
            assertContains(text(), "Too long")
            assertEquals("Requests", root.querySelector("h1")?.textContent)
            assertEquals(
                listOf<String?>(newTitleAddress(DUNE), "/media/show", newTitleAddress("wire:movie:3")),
                root.all("h2 a").map { it.getAttribute("href") },
            )
            // Nothing can be done about what is here.
            assertTrue(buttons("More for Harbor").isEmpty())

            choose("More for Dune", "Withdraw request")
            answerOwn()
            server.results["$REQUESTS/1"] = ""
            dialogButton("Withdraw request").click()
            waitUntil { "No requests yet" in text() }
            button("Search").click()
            assertEquals(listOf("/search"), router.opened)
        }

    @Test
    fun aFailureOfTheOwnRequestsCanBeTriedAgain() =
        runTest {
            allow()
            showOwn()
            waitUntil { "Couldn't load your requests" in text() }
            answerOwn(request())
            button("Try again").click()
            waitUntil { "Waiting for approval" in text() }
            assertContains(text(), "Waiting for approval")
        }

    private fun answerRows(vararg rows: RequestToReview) {
        server.bodies["$REQUESTS/all"] = json.encodeToString(RequestsToReviewResponse(rows.toList()))
        server.bodies["$REQUESTS/count"] = json.encodeToString(RequestsCount(rows.size))
    }

    private fun toReview(request: MediaRequest) =
        RequestToReview(setOf(request.id), request, RequestState.OPEN, requesters = listOf(anna), needsApproval = true)

    private suspend fun showRequestsToReview() {
        allow(Permission.ManageTorrents)
        server.bodies["/api/acquisitions"] = json.encodeToString(AcquisitionsResponse())
        show { DownloadsScreen(DownloadsTab.REQUESTS) }
        waitUntil { root.all(".as-download").isNotEmpty() || "No requests" in text() }
    }

    @Test
    fun aRequestIsApprovedWithAClick() =
        runTest {
            answerRows(toReview(request()))
            showRequestsToReview()
            // Also without a download client, which is said above.
            assertContains(text(), "Downloads aren't set up yet")
            assertContains(text(), "Anna · ")
            assertEquals(
                listOf<String?>("Approve", "Choose a release", "Deny"),
                root.all(".as-download-action button").map { it.textContent },
            )
            server.results["$REQUESTS/approve"] = json.encodeToString(RequestsResult())
            root.all(".as-download-action button").first().click()
            waitUntil { server.changes.isNotEmpty() }
            assertEquals(setOf(1), json.decodeFromString<ApproveRequestsBody>(server.changes.single()).ids)
        }

    @Test
    fun allEpisodesAreLookedAtFirst() =
        runTest {
            answerRows(toReview(request(kind = MediaKind.TV, title = "The Bear")))
            val review = RequestReview(toReview(request(kind = MediaKind.TV, title = "The Bear")), missingCount = 48, goneCount = 4)
            server.bodies["$REQUESTS/1/review"] = json.encodeToString(review)
            showRequestsToReview()
            root.all(".as-download-action button").first().click()
            waitUntil { "48 episodes" in text() }
            assertContains(text(), "4 deleted episodes come back")
            assertTrue(server.changes.isEmpty())
            server.results["$REQUESTS/approve"] = json.encodeToString(RequestsResult())
            dialogButton("Find automatically").click()
            waitUntil { root.all("dialog").isEmpty() }
            assertEquals(1, server.changes.size)
        }

    @Test
    fun aDenialCanHaveAReason() =
        runTest {
            answerRows(toReview(request()))
            showRequestsToReview()
            root.all(".as-download-action button").last().click()
            waitUntil { root.all("dialog").isNotEmpty() }
            assertContains(text(), "Deny \"Dune\"?")
            assertContains(text(), "Anna will see it.")
            val field = root.all("dialog textarea").single() as HTMLTextAreaElement
            field.value = "Too long"
            field.dispatchEvent(Event("input", EventInit(bubbles = true)))
            settle(50)
            server.results["$REQUESTS/deny"] = json.encodeToString(RequestsResult())
            answerRows()
            dialogButton("Deny").click()
            waitUntil { "No requests to approve" in text() }
            assertEquals("Too long", json.decodeFromString<DenyRequestsBody>(server.changes.single()).reason)
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun allAreApprovedAfterAQuestion() =
        runTest {
            answerRows(toReview(request(1)), toReview(request(2, "wire:movie:2", title = "Alien")))
            showRequestsToReview()
            waitUntil { buttons("More for requests").isNotEmpty() }
            choose("More for requests", "Approve all")
            assertContains(text(), "Approve 2 requests?")
            server.results["$REQUESTS/approve"] = json.encodeToString(RequestsResult())
            dialogButton("Approve all").click()
            waitUntil { server.changes.isNotEmpty() }
            assertEquals(setOf(1, 2), json.decodeFromString<ApproveRequestsBody>(server.changes.single()).ids)
        }

    @Test
    fun viewersFindWhatTheyCanRequest() =
        runTest {
            allow()
            server.bodies["/api/search"] = json.encodeToString(SearchResponse())
            val found = listOf(
                RequestTitle(DUNE, MediaKind.MOVIE, "Dune", year = 2021),
                RequestTitle("wire:movie:2", MediaKind.MOVIE, "Dune Two", year = 2024, request = request(2, "wire:movie:2")),
            )
            server.bodies["$REQUESTS/search"] = json.encodeToString(found)
            answerOwn(request(2, "wire:movie:2"))
            val news = MainScope().launch { server.client.requests.keepNews() }
            window.history.replaceState(null, "", "/search?q=dune")
            show { SearchScreen() }
            waitUntil { "Not in your library" in text() }
            waitUntil { "Dune Two" in text() }
            assertContains(text(), "Movie · 2021")
            assertContains(text(), "Waiting for approval")
            assertFalse("2024" in text())
            root.all("a.as-poster-link").first().click()
            assertEquals(listOf(newTitleAddress(DUNE)), router.opened)
            news.cancel()
        }

    @Test
    fun whoCanRequestIsSentToTheSearchForNewTitles() =
        runTest {
            allow()
            answerOwn(request())
            val news = MainScope().launch { server.client.requests.keepNews() }
            show {
                SearchDropdown(SearchDropdownState.Empty, "dune", {}, {})
                YourLists(canView = true) { list, badge -> Text("${list.title} ${badge.orEmpty()};") }
            }
            waitUntil { "Search for new titles" in text() }
            assertEquals("/search?q=dune", root.all(".as-search-see-all").single().getAttribute("href"))
            assertContains(text(), "Requests ;")
            news.cancel()
        }

    @Test
    fun theRequestsStayInTheMenuWhenTheyCannotBeLoaded() =
        runTest {
            allow()
            RequestsMemory(UserId("user")).isShown = true
            show { YourLists(canView = true) { list, _ -> Text("${list.title};") } }
            assertContains(text(), "Requests;")
            val news = MainScope().launch { server.client.requests.keepNews() }
            settle(200)
            assertContains(text(), "Requests;")
            news.cancel()
            server.bodies[REQUESTS] = json.encodeToString(RequestsResponse())
            val answered = MainScope().launch { server.client.requests.keepNews() }
            waitUntil { "Requests;" !in text() }
            assertFalse(RequestsMemory(UserId("user")).isShown)
            answered.cancel()
        }

    @Test
    fun theBarOnlyApprovesWhatItCounts() =
        runTest {
            val approved = mutableListOf<Int>()
            val model = RequestsToReviewModel(
                requests = emptyList(),
                approveAll = ApproveAllModel(3, "1 of them was deleted earlier.") { approved += 3 },
                waiting = ApproveAllModel(2) { approved += 2 },
            )
            show { RequestsTab(model, canConfigure = true) }
            button("Approve all").click()
            waitUntil { root.all("dialog").isNotEmpty() }
            assertContains(text(), "Approve 2 requests?")
            dialogButton("Approve all").click()
            assertEquals(listOf(2), approved)
        }

    @Test
    fun aPosterThatTheServerDoesNotHaveYetComesFromTheProvider() =
        runTest {
            allow()
            val url = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"
            show {
                Div {
                    RequestPoster(MediaRequest(1, DUNE, MetadataId("dune"), MediaKind.MOVIE, "Dune", posterUrl = url, createdAt = start))
                }
            }
            assertTrue(root.all("img").single().getAttribute("src") != url)
            waitUntil { root.all("img").singleOrNull()?.getAttribute("src") == url }
            assertEquals("no-referrer", root.all("img").single().getAttribute("referrerpolicy"))
        }
}
