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
package anystream.presentation.requests

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MediaExtras
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RequestNews
import anystream.models.RequestProgress
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AcquisitionTarget
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.RequestError
import anystream.models.api.RequestOptions
import anystream.models.api.RequestTarget
import anystream.models.api.RequestTitle
import anystream.models.api.RequestedSeason
import anystream.models.api.RequestsCount
import anystream.models.api.RequestsResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.app.AppMessage
import anystream.presentation.awaitModel
import anystream.presentation.library.LibrariesScreenModel
import anystream.presentation.library.LibrariesScreenPresenter
import anystream.presentation.library.LibrariesScreenProps
import anystream.presentation.library.LibraryList
import anystream.presentation.media.KnownTitle
import anystream.presentation.present
import anystream.presentation.releases.NewTitlesModel
import anystream.presentation.releases.NewTitlesPresenter
import anystream.presentation.releases.NewTitlesProps
import anystream.presentation.releases.NewTitlesSession
import anystream.presentation.releases.NewTitlesSource
import anystream.presentation.releases.ReleaseListPresenter
import anystream.presentation.season
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.show
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val TITLE = "wire:movie:1"

class RequestMessagesTest :
    FunSpec({
        data class Shown(
            val counts: RequestCounts,
            val message: AppMessage?,
        )

        @Composable
        fun shown(
            client: AnyStreamClient,
            route: Routes? = Routes.Home,
            onOpen: (Routes) -> Unit = {},
        ): Shown {
            LaunchedEffect(Unit) { client.requests.keepNews() }
            return Shown(requestCounts(client, anna.id), requestMessage(client, anna.id, route, onOpen))
        }

        fun ready(
            id: Int,
            minute: Int = id,
        ) = request(id, metadataId = "m$id", progress = RequestProgress.READY, news = RequestNews.READY, newsAt = start + minute.minutes)

        test("news are told once on each device, and not what was there before") {
            val requests = FakeRequests()
            requests.own = listOf(ready(1))
            val client = requests.client()
            requests.server.session.writeUser(anna)
            var route by mutableStateOf<Routes?>(Routes.Home)
            val opened = mutableListOf<Routes>()
            present({ shown(client, route, opened::add) }) { models ->
                // A new device only counts it.
                models.awaitModel<Shown> { it.counts.news == 1 }
                delay(1.seconds)
                models.awaitModel<Shown>().message.shouldBeNull()

                requests.own = listOf(ready(2), ready(1))
                client.requests.markSeen(setOf(1), start)
                val message = models.awaitModel<Shown> { it.message != null }.message.shouldNotBeNull()
                message.notice.title shouldBe "\"Dune\" is ready to watch"
                // Nothing disturbs what is played, or repeats what the page says.
                route = Routes.Player(movieFile.id)
                models.awaitModel<Shown> { it.message == null }
                route = Routes.Details(MetadataId("m2"))
                delay(1.seconds)
                models.awaitModel<Shown>().message.shouldBeNull()
                // Another page is over the one of the route.
                route = null
                models
                    .awaitModel<Shown> { it.message != null }
                    .message
                    ?.onOpen
                    ?.invoke()
                models.awaitModel<Shown> { it.message == null }.counts.news shouldBe 2
                opened shouldBe listOf(Routes.Details(MetadataId("m2")))
            }
            // Not after a restart either.
            present({ shown(client) }) { models ->
                models.awaitModel<Shown> { it.counts.news == 2 }
                delay(1.seconds)
                models.awaitModel<Shown>().message.shouldBeNull()
            }
        }

        test("what the system has told isn't told again by the app, also when it's open") {
            val requests = FakeRequests()
            requests.own = listOf(ready(1))
            val client = requests.client()
            requests.server.session.writeUser(anna)
            // The first time only finds out what is there.
            findRequestNotice(client, anna.id).shouldBeNull()
            client.shownRequestNews.read(anna.id) shouldBe ready(1).newsAt
            present({ shown(client) }) { models ->
                requests.own = listOf(ready(2), ready(1))
                val notice = findRequestNotice(client, anna.id).shouldNotBeNull()
                notice.title shouldBe "\"Dune\" is ready to watch"
                notice.opens shouldBe Routes.Details(MetadataId("m2"))
                client.shownRequestNews.write(anna.id, notice.until)
                client.requests.markSeen(setOf(1), start)
                models.awaitModel<Shown> { it.counts.news == 2 }
                delay(1.seconds)
                models.awaitModel<Shown>().message.shouldBeNull()
                findRequestNotice(client, anna.id).shouldBeNull()
            }
            requests.server.session.writeUser(UserPublic(UserId("ben"), "ben", "Ben"))
            requests.own = listOf(ready(3))
            findRequestNotice(client, anna.id).shouldBeNull()
        }

        test("the notification goes away once everything was seen on another device") {
            val requests = FakeRequests()
            requests.own = listOf(ready(1))
            val client = requests.client()
            requests.server.session.writeUser(anna)
            var count = 0
            findRequestNotice(client, anna.id) { count += 1 }
            requests.own = listOf(ready(2), ready(1))
            findRequestNotice(client, anna.id) { count += 1 }.shouldNotBeNull()
            count shouldBe 0
            requests.own = emptyList()
            findRequestNotice(client, anna.id) { count += 1 }.shouldBeNull()
            count shouldBe 1
        }

        test("only those who manage downloads count the requests that wait") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/count", RequestsCount(4))
            val manager = requests.client(Permission.ManageTorrents)
            requests.server.session.writeUser(anna)
            present({ shown(manager) }) { models -> models.awaitModel<Shown> { it.counts.waiting == 4 } }
            val asked = requests.server.count(HttpMethod.Get, "$REQUESTS/count")
            requests.server.session.writePermissions(setOf(Permission.ViewCollection))
            present({ shown(manager) }) { models ->
                delay(5.seconds)
                models.awaitModel<Shown>().counts.waiting shouldBe 0
            }
            requests.server.count(HttpMethod.Get, "$REQUESTS/count") shouldBe asked
        }

        test("the libraries list requests for those who have some or can have some") {
            val requests = FakeRequests()
            requests.own = listOf(ready(1))
            val client = requests.client()
            requests.server.session.writeUser(anna)

            fun LibrariesScreenModel.requests() = lists.find { it.list == LibraryList.REQUESTS }
            present({
                LaunchedEffect(Unit) { client.requests.keepNews() }
                LibrariesScreenPresenter(client).model(LibrariesScreenProps())
            }) { models ->
                models.awaitModel<LibrariesScreenModel> { it.requests()?.badge == "1" }
                requests.own = emptyList()
                client.requests.markSeen(setOf(1), start)
                models.awaitModel<LibrariesScreenModel> { it.requests() != null && it.requests()?.badge == null }
                requests.server.session.writePermissions(setOf(Permission.ManageTorrents))
                models.awaitModel<LibrariesScreenModel> { it.requests() == null }
            }
        }

        fun newTitle(
            id: String,
            metadataId: String? = null,
            hasFiles: Boolean = false,
        ) = RequestTitle(id, MediaKind.MOVIE, id, metadataId = metadataId?.let(::MetadataId), hasFiles = hasFiles)

        val source = NewTitlesSource.REQUESTS

        test("titles to request come some time after the last letter, and are kept for the way back") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/search", listOf(newTitle("a"), newTitle("b", "m"), newTitle("c", hasFiles = true)))
            val client = requests.client()
            val presenter = NewTitlesPresenter(client)
            val session = NewTitlesSession()

            @Composable
            fun model(props: NewTitlesProps): Any {
                LaunchedEffect(Unit) { client.requests.keepNews() }
                return presenter.model(props)
            }

            fun asked() = requests.server.count(HttpMethod.Get, "$REQUESTS/search")
            var props by mutableStateOf(NewTitlesProps("du", emptySet(), source, session))
            present({ model(props) }) { models ->
                delay(5.seconds)
                asked() shouldBe 0
                props = props.copy(query = "dun")
                delay(0.3.seconds)
                props = props.copy(query = "dune")
                models.awaitModel<NewTitlesModel> { it.titles != null }.titles?.map { it.title } shouldBe listOf("a", "b")
                asked() shouldBe 1
                props = props.copy(foundIds = setOf(MetadataId("m")))
                models.awaitModel<NewTitlesModel> { it.titles?.size == 1 }
            }
            present({ model(props) }) { models -> models.awaitModel<NewTitlesModel>().titles?.size shouldBe 1 }
            asked() shouldBe 1
        }

        test("too many searches wait, and who can't request finds nothing") {
            val requests = FakeRequests()
            val path = "$REQUESTS/search"
            requests.server.answer(path, listOf(newTitle("a")))
            requests.server.statuses[path] = HttpStatusCode.TooManyRequests
            val client = requests.client()
            val presenter = NewTitlesPresenter(client)

            @Composable
            fun model(): Any {
                LaunchedEffect(Unit) { client.requests.keepNews() }
                return presenter.model(NewTitlesProps("dune", emptySet(), source))
            }
            present({ model() }) { models ->
                delay(5.seconds)
                models.awaitModel<NewTitlesModel>().run {
                    failure.shouldBeNull()
                    isSearching shouldBe true
                }
                requests.server.statuses -= path
                models.awaitModel<NewTitlesModel> { it.titles?.size == 1 }
            }
            requests.server.statuses[path] = HttpStatusCode.Forbidden
            present({ model() }) { models ->
                models.awaitModel<NewTitlesModel> { it.titles != null }.run {
                    isEmpty shouldBe true
                    failure.shouldBeNull()
                }
            }
        }

        test("the search doesn't look for new titles when nothing can be requested") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/search", listOf(newTitle("a")))
            requests.server.answer(REQUESTS, RequestsResponse(canRequest = false))
            val client = requests.client()
            val presenter = NewTitlesPresenter(client)
            present({
                LaunchedEffect(Unit) { client.requests.keepNews() }
                presenter.model(NewTitlesProps("dune", emptySet(), source))
            }) { models ->
                repeat(20) {
                    models.awaitModel<NewTitlesModel>().isEmpty shouldBe true
                    delay(0.1.seconds)
                }
            }
            requests.server.count(HttpMethod.Get, "$REQUESTS/search") shouldBe 0
        }

        test("a request that was withdrawn is gone from the search") {
            val requests = FakeRequests()
            val asked = request(1, "a")
            requests.own = listOf(asked)
            val found = RequestTitle("a", MediaKind.MOVIE, "a", request = asked)
            requests.server.answer("$REQUESTS/search", listOf(found))
            requests.server.answer("$REQUESTS/1", "")
            val client = requests.client()
            val presenter = NewTitlesPresenter(client)
            present({
                LaunchedEffect(Unit) { client.requests.keepNews() }
                presenter.model(NewTitlesProps("dune", emptySet(), source))
            }) { models ->
                models.awaitModel<NewTitlesModel> { it.titles?.single()?.status == "Waiting for approval" }
                requests.own = emptyList()
                client.requests.withdraw(1)
                models.awaitModel<NewTitlesModel> { it.titles?.single()?.status == null }
            }
        }

        fun FakeRequests.presenter(): NewTitleScreenPresenter {
            val client = client()
            return NewTitleScreenPresenter(
                client,
                TitleStatusPresenter(client),
                RequestReleasesPresenter(client, ReleaseListPresenter(client)),
            )
        }

        test("the page of a new title is replaced as soon as the server has it") {
            val requests = FakeRequests()
            val server = requests.server
            val waiting = request(progress = RequestProgress.SEARCHING)
            val extras = MediaExtras(genreNames = listOf("Drama"), posterUrl = "https://pictures/poster")
            server.answer<MediaLookupResponse>("$REQUESTS/titles/$TITLE", MovieResponse(movie(TITLE).movie, extras = extras))
            server.answer("$REQUESTS/titles/$TITLE/options", RequestOptions(true, request = waiting))
            server.answer("$REQUESTS/1", waiting)
            val stored = mutableListOf<KnownTitle>()
            val presenter = requests.presenter()
            present({ presenter.model(NewTitleScreenProps(TITLE, onStored = { stored += it })) }) { models ->
                val page = models.awaitModel<NewTitleScreenModel.Loaded> { it.status.request != null }
                page.status.text shouldBe "Looking for a download"
                page.genres shouldBe listOf("Drama")
                page.onChooseRelease.shouldBeNull()
                stored.size shouldBe 0
                server.answer<MediaLookupResponse>("/api/media/m", movie("m"))
                server.answer("$REQUESTS/1", request(metadataId = "m", progress = RequestProgress.DOWNLOADING))
                models.awaitModel<NewTitleScreenModel.Loaded> { stored.isNotEmpty() || it.status.request?.metadataId != null }
                delay(1.seconds)
            }
            stored.first().run {
                mediaId shouldBe MetadataId("m")
                response shouldBe movie("m")
                // Those of the server come later.
                pictures?.posterUrl shouldBe "https://pictures/poster"
            }
        }

        test("a title that doesn't exist or may not be seen has a page that says so") {
            val requests = FakeRequests()
            val path = "$REQUESTS/titles/$TITLE"
            requests.server.answer(path, RequestError(anystream.models.RequestProblem.TITLE_NOT_FOUND))
            requests.server.statuses[path] = HttpStatusCode.NotFound
            val presenter = requests.presenter()
            present({ presenter.model(NewTitleScreenProps(TITLE)) }) { models ->
                models.awaitModel<NewTitleScreenModel.NotFound>()
            }
            requests.server.statuses[path] = HttpStatusCode.BadGateway
            requests.server.bodies[path] = { "" }
            present({ presenter.model(NewTitleScreenProps(TITLE)) }) { models ->
                val failed = models.awaitModel<NewTitleScreenModel.LoadingFailed>()
                requests.server.statuses -= path
                requests.server.answer<MediaLookupResponse>(path, TvShowResponse(show(TITLE), listOf(season(2, "Blood War"), season(1))))
                failed.onRetry()
                models.awaitModel<NewTitleScreenModel.Loaded>().seasons.map { it.name } shouldBe
                    listOf("Season 1", "Season 2 · Blood War")
            }
        }

        test("a page behind another one isn't replaced before the user is back") {
            val requests = FakeRequests()
            val server = requests.server
            val here = request(metadataId = "m", progress = RequestProgress.DOWNLOADING)
            server.answer<MediaLookupResponse>("$REQUESTS/titles/$TITLE", movie(TITLE))
            server.answer("$REQUESTS/titles/$TITLE/options", RequestOptions(true, request = here))
            server.answer<MediaLookupResponse>("/api/media/m", movie("m"))
            val stored = mutableListOf<MediaLookupResponse>()
            var props by mutableStateOf(NewTitleScreenProps(TITLE, isVisible = false, onStored = { stored += it.response }))
            val presenter = requests.presenter()
            present({ presenter.model(props) }) { models ->
                models.awaitModel<NewTitleScreenModel.Loaded> { it.status.request != null }
                delay(5.seconds)
                stored.size shouldBe 0
                props = props.copy(isVisible = true)
                delay(1.seconds)
                stored.size shouldBe 1
            }
        }

        test("the releases of a title stay open until they are closed, and don't open by themselves") {
            val requests = FakeRequests()
            val server = requests.server
            server.answer<MediaLookupResponse>("$REQUESTS/titles/$TITLE", TvShowResponse(show(TITLE), listOf(season(1), season(2))))
            server.answer<MediaLookupResponse>("/api/media/m", movie("m"))
            val target = AcquisitionTarget(MetadataId("m"))
            server.answer("$REQUESTS/target", RequestTarget(target, listOf(RequestedSeason(1, 8), RequestedSeason(2, 10))))

            fun answer(
                progress: RequestProgress,
                id: String? = null,
            ) {
                val current = request(kind = MediaKind.TV, metadataId = id, progress = progress)
                server.answer("$REQUESTS/titles/$TITLE/options", RequestOptions(true, request = current))
                server.answer("$REQUESTS/1", current)
            }
            answer(RequestProgress.NOT_FOUND_YET)
            val client = requests.client(Permission.ManageTorrents)
            val releases = RequestReleasesPresenter(client, ReleaseListPresenter(client))
            val presenter = NewTitleScreenPresenter(client, TitleStatusPresenter(client), releases)
            val stored = mutableListOf<MediaLookupResponse>()
            present({ presenter.model(NewTitleScreenProps(TITLE, onStored = { stored += it.response })) }) { models ->
                models
                    .awaitModel<NewTitleScreenModel.Loaded> { it.onChooseRelease != null }
                    .onChooseRelease
                    ?.invoke()
                models.awaitModel<NewTitleScreenModel.Loaded> { it.releases?.seasons?.size == 2 }
                answer(RequestProgress.DOWNLOADING, "m")
                models.awaitModel<NewTitleScreenModel.Loaded> { it.onChooseRelease == null }
                delay(5.seconds)
                val open = models.awaitModel<NewTitleScreenModel.Loaded>()
                open.releases.shouldNotBeNull().onClose()
                stored.size shouldBe 0
                models.awaitModel<NewTitleScreenModel.Loaded> { it.releases == null }
                delay(1.seconds)
                stored.size shouldBe 1
                answer(RequestProgress.NOT_FOUND_YET, "m")
                models.awaitModel<NewTitleScreenModel.Loaded> { it.onChooseRelease != null }.releases.shouldBeNull()
            }
        }
    })
