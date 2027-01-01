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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.json
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.MediaExtras
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RequestNews
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.models.ShowStatus
import anystream.models.WantedState
import anystream.models.api.AwaitedEpisode
import anystream.models.api.AwaitedState
import anystream.models.api.CreateRequestBody
import anystream.models.api.EpisodesOffer
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.RequestError
import anystream.models.api.RequestOptions
import anystream.models.api.SeasonOffer
import anystream.models.api.SeenRequestsBody
import anystream.models.api.ShowWanted
import anystream.models.api.TitleAcquisition
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedCount
import anystream.models.api.WantedStatus
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.episode
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.present
import anystream.presentation.season
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val SHOW = "wire:show:1"
private const val OPTIONS = "$REQUESTS/titles/$SHOW/options"

class TitleStatusPresenterTest :
    FunSpec({
        val theShow = TvShowResponse(show("The Bear"), listOf(season(1)))

        fun FakeRequests.show(
            vararg permissions: Permission,
            props: TitleStatusProps = TitleStatusProps(SHOW, theShow, canPlay = false),
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val presenter = TitleStatusPresenter(client(*permissions))
            present({ presenter.model(props) }, block)
        }

        fun FakeServer.offers(
            latest: SeasonOffer? = SeasonOffer(5, episodeCount = 10, upcomingCount = 3),
            all: EpisodesOffer? = EpisodesOffer(5, 48),
            canRequest: Boolean = true,
        ) = answer(OPTIONS, RequestOptions(canRequest, latestSeason = latest, allEpisodes = all))

        test("the page of a stored title starts with what the page before has shown") {
            val requests = FakeRequests()
            val known = request(7, SHOW, kind = MediaKind.TV, season = 5)
            val props = TitleStatusProps(SHOW, theShow, canPlay = false, knownRequest = known)
            requests.show(props = props) { models ->
                (models.value as TitleStatusModel).isPlayExpected shouldBe true
                requests.server.answer(
                    OPTIONS,
                    RequestOptions(true, allEpisodes = EpisodesOffer(5, 48), request = known),
                )
                // Also what else can be requested.
                models.awaitModel<TitleStatusModel> { it.ask != null }.request shouldBe known
            }
        }

        test("the latest season of a show is requested unless the user wants all of it") {
            val requests = FakeRequests()
            requests.server.offers()
            requests.created = request(7, SHOW, kind = MediaKind.TV, season = 5)
            var sent = 0
            val props = TitleStatusProps(SHOW, theShow, canPlay = false, onRequestSent = { sent++ })
            requests.show(props = props) { models ->
                val ask = models.awaitModel<TitleStatusModel> { it.ask != null }.ask.shouldNotBeNull()
                ask.label shouldBe "Request"
                ask.menuLabel shouldBe "Request episodes"
                ask.isMain shouldBe true
                ask.onClick()
                val form = models.awaitModel<TitleStatusModel> { it.form != null }.form.shouldNotBeNull()
                form.heading shouldBe "Request The Bear"
                form.confirmLabel shouldBe "Request"
                form.choices.map { listOf(it.label, it.text, it.note, it.isSelected) } shouldBe listOf(
                    listOf("Latest season", "Season 5 · 10 episodes", "3 haven't aired yet", true),
                    listOf("All episodes", "5 seasons · 48 episodes · new ones too", null, false),
                )
                val asked = request(7, SHOW, kind = MediaKind.TV, season = 5)
                requests.server.answer(
                    OPTIONS,
                    RequestOptions(
                        true,
                        latestSeason = SeasonOffer(5, 10, 3, request = asked),
                        allEpisodes = EpisodesOffer(5, 48),
                        request = asked,
                    ),
                )
                form.onSend()
                val after = models.awaitModel<TitleStatusModel> { it.form == null && it.request != null && it.feedback.message != null }
                after.feedback.message shouldBe "Requested"
                after.text shouldBe "Waiting for approval"
                after.isPlayExpected shouldBe true
                // The other episodes can still be requested, but the button is for playing now.
                models
                    .awaitModel<TitleStatusModel> { it.ask?.isMain == false }
                    .ask
                    ?.onClick
                    ?.invoke()
                val again = models.awaitModel<TitleStatusModel> { it.form != null }.form.shouldNotBeNull()
                again.choices.first().run {
                    isEnabled shouldBe false
                    note shouldBe "Waiting for approval"
                }
                again.choices.last().isSelected shouldBe true
            }
            sent shouldBe 1
            requests.server.sent<CreateRequestBody>(HttpMethod.Post, REQUESTS) shouldBe
                listOf(CreateRequestBody(SHOW, RequestScope.LATEST_SEASON))
        }

        test("an ended show gets no new episodes") {
            val requests = FakeRequests()
            requests.server.offers()
            val ended = TvShowResponse(show("The Bear"), listOf(season(1)), extras = MediaExtras(showStatus = ShowStatus.ENDED))
            requests.show(props = TitleStatusProps(SHOW, ended, canPlay = false)) { models ->
                models
                    .awaitModel<TitleStatusModel> { it.ask != null }
                    .ask
                    ?.onClick
                    ?.invoke()
                val form = models.awaitModel<TitleStatusModel> { it.form != null }.form.shouldNotBeNull()
                form.choices.last().text shouldBe "5 seasons · 48 episodes"
            }
        }

        test("all episodes are selected when the latest season is here") {
            val requests = FakeRequests()
            requests.server.offers(latest = SeasonOffer(5, 10, isHere = true))
            requests.show(props = TitleStatusProps(SHOW, theShow, canPlay = true)) { models ->
                val ask = models.awaitModel<TitleStatusModel> { it.ask != null }.ask.shouldNotBeNull()
                ask.isMain shouldBe false
                ask.onClick()
                val form = models.awaitModel<TitleStatusModel> { it.form != null }.form.shouldNotBeNull()
                form.choices.map { Triple(it.isEnabled, it.isSelected, it.note) } shouldBe
                    listOf(Triple(false, false, "Already in your library"), Triple(true, true, null))
            }
        }

        test("an open form doesn't change to all episodes by itself") {
            val requests = FakeRequests()
            val server = requests.server
            val former = request(6, SHOW, kind = MediaKind.TV, season = 4, progress = RequestProgress.SEARCHING)
            val all = EpisodesOffer(5, 48)
            server.answer(OPTIONS, RequestOptions(true, latestSeason = SeasonOffer(5, 10), allEpisodes = all, request = former))
            server.answer("$REQUESTS/6", former)
            requests.show { models ->
                models
                    .awaitModel<TitleStatusModel> { it.ask != null }
                    .ask
                    ?.onClick
                    ?.invoke()
                val form = models.awaitModel<TitleStatusModel> { it.form != null }.form.shouldNotBeNull()
                form.choices.map { it.isSelected } shouldBe listOf(true, false)
                form.canSend shouldBe true

                // What can be requested is loaded again once the request has ended.
                server.offers(latest = SeasonOffer(5, 10, isHere = true))
                server.answer(
                    "$REQUESTS/6",
                    request(6, SHOW, kind = MediaKind.TV, season = 4, progress = RequestProgress.ENDED),
                )
                val changed = models.awaitModel<TitleStatusModel> { it.form?.canSend == false }.form.shouldNotBeNull()
                changed.choices.map { it.isSelected } shouldBe listOf(false, false)
                changed.onSend()
                delay(1.seconds)
                server.count(HttpMethod.Post, REQUESTS) shouldBe 0
                changed.onSelect(RequestScope.ALL_EPISODES)
                val chosen = models.awaitModel<TitleStatusModel> { it.form?.canSend == true }.form.shouldNotBeNull()
                chosen.choices.map { it.isSelected } shouldBe listOf(false, true)
            }
        }

        test("nothing is offered when everything is here or the server can't download") {
            val here = FakeRequests()
            here.server.offers(SeasonOffer(5, 10, isHere = true), EpisodesOffer(5, 48, isHere = true))
            here.show { models ->
                delay(1.seconds)
                models.awaitModel<TitleStatusModel>().ask.shouldBeNull()
            }
            val without = FakeRequests()
            without.server.offers(canRequest = false)
            without.show { models ->
                delay(1.seconds)
                models.awaitModel<TitleStatusModel>().run {
                    ask.shouldBeNull()
                    text shouldBe "Not in your library"
                }
            }
        }

        test("a season that hasn't started says so") {
            RequestOptions(true, latestSeason = SeasonOffer(1, 8, upcomingCount = 8)).toChoices().single().run {
                text shouldBe "Season 1 · not aired yet"
                note.shouldBeNull()
            }
        }

        test("the form stays open when it couldn't be sent") {
            val requests = FakeRequests()
            val server = requests.server
            server.offers()
            requests.show { models ->
                models
                    .awaitModel<TitleStatusModel> { it.ask != null }
                    .ask
                    ?.onClick
                    ?.invoke()
                val form = models.awaitModel<TitleStatusModel> { it.form != null }.form.shouldNotBeNull()
                server.answer(REQUESTS, RequestError(RequestProblem.TOO_MANY))
                server.statuses[REQUESTS] = HttpStatusCode.TooManyRequests
                form.onSend()
                models
                    .awaitModel<TitleStatusModel> { it.form?.error != null }
                    .form
                    ?.error shouldBe "You've requested a lot today. Try again tomorrow."
            }
        }

        test("a show that can be played can also be waited for while its next episode loads") {
            suspend fun canWait(awaited: AwaitedEpisode?): Boolean {
                val requests = FakeRequests()
                requests.server.offers()
                val response = TvShowResponse(show("The Bear"), listOf(season(1)), awaited = awaited)
                var isExpected = false
                requests.show(props = TitleStatusProps(SHOW, response, canPlay = true)) { models ->
                    isExpected = models.awaitModel<TitleStatusModel> { it.ask != null }.isPlayExpected
                }
                return isExpected
            }
            canWait(AwaitedEpisode(episode(1, 1), state = AwaitedState.LOADING)) shouldBe true
            canWait(AwaitedEpisode(episode(1, 1), state = AwaitedState.SEARCHING)) shouldBe false
            canWait(AwaitedEpisode(episode(1, 1), MediaLinkId("e1"))) shouldBe false
            canWait(null) shouldBe false
        }

        test("a movie is requested at once and can be taken back") {
            val requests = FakeRequests()
            val path = "$REQUESTS/titles/wire:movie:1/options"
            requests.server.answer(path, RequestOptions(true))
            requests.created = request(canWithdraw = true)
            requests.show(props = TitleStatusProps("wire:movie:1", movie("wire:movie:1"), canPlay = false)) { models ->
                models
                    .awaitModel<TitleStatusModel> { it.ask != null }
                    .ask
                    ?.onClick
                    ?.invoke()
                val asked = models.awaitModel<TitleStatusModel> { it.onWithdraw != null }
                asked.ask.shouldBeNull()
                asked.form.shouldBeNull()
                requests.server.bodies["$REQUESTS/1"] = { "" }
                asked.onWithdraw?.invoke()
                val after = models.awaitModel<TitleStatusModel> { it.request == null && it.ask != null }
                after.isPlayExpected shouldBe false
            }
            requests.server.count(HttpMethod.Delete, "$REQUESTS/1") shouldBe 1
        }

        test("who manages downloads downloads it, and sees who else has asked") {
            val requests = FakeRequests()
            val path = "$REQUESTS/titles/wire:movie:1/options"
            requests.server.answer(path, RequestOptions(true, needsApproval = false))
            requests.rows = mapOf("OPEN" to listOf(toReview(request(), requesters = listOf(anna, ben)), toReview(request(2))))
            val props = TitleStatusProps("wire:movie:1", movie("wire:movie:1"), canPlay = false)
            requests.show(Permission.ManageTorrents, props = props) { models ->
                val model = models.awaitModel<TitleStatusModel> { it.ask != null && it.requestedBy != null }
                model.ask?.label shouldBe "Download"
                model.requestedBy shouldBe "Requested by Anna and Ben"
            }
            // Where the page has its own way.
            requests.show(Permission.ManageTorrents, props = props.copy(hasOwnDownloads = true)) { models ->
                models.awaitModel<TitleStatusModel> { it.requestedBy != null }
                delay(1.seconds)
                models.awaitModel<TitleStatusModel>().ask.shouldBeNull()
            }
        }

        test("it only asks while somebody looks, faster while something loads") {
            val requests = FakeRequests()
            val waiting = request(progress = RequestProgress.SEARCHING)
            requests.server.answer("$REQUESTS/titles/wire:movie:1/options", RequestOptions(true, request = waiting))
            requests.server.answer("$REQUESTS/1", waiting)
            var props by mutableStateOf(TitleStatusProps("wire:movie:1", movie("wire:movie:1"), canPlay = false))
            val client = requests.client()
            val presenter = TitleStatusPresenter(client)

            fun asked() = requests.server.count(HttpMethod.Get, "$REQUESTS/1")
            present({ presenter.model(props) }) { models ->
                models.awaitModel<TitleStatusModel> { it.request != null }
                delay(31.seconds)
                asked() shouldBe 2
                requests.server.answer("$REQUESTS/1", request(progress = RequestProgress.DOWNLOADING, fraction = 0.5f))
                models.awaitModel<TitleStatusModel> { it.progress?.fraction == 0.5f }.text shouldBe "Downloading · 50%"
                val before = asked()
                delay(10.seconds)
                asked() shouldBe before + 3
                props = props.copy(isVisible = false)
                delay(1.minutes)
                asked() shouldBe before + 3
                props = props.copy(isVisible = true)
                delay(1.seconds)
                asked() shouldBe before + 4
                client.notifications.stop()
                delay(1.minutes)
                asked() shouldBe before + 4
            }
        }

        test("a movie can be played while its page is open") {
            val requests = FakeRequests()
            val server = requests.server
            server.answer<MediaLookupResponse>("/api/media/m", movie("m"))
            val loading = request(metadataId = "m", progress = RequestProgress.DOWNLOADING, fraction = 0.9f)
            server.answer("$REQUESTS/titles/m/options", RequestOptions(true, request = loading))
            server.answer("$REQUESTS/1", loading)
            val presenter = MediaScreenPresenter(requests.client())
            present({ presenter.model(MediaScreenProps(MetadataId("m"), server.changes())) }) { models ->
                val waiting = models.awaitModel<MediaScreenModel.Loaded> { it.status?.request != null }
                waiting.play.shouldBeNull()
                waiting.status?.isPlayExpected shouldBe true
                val ready = request(
                    metadataId = "m",
                    progress = RequestProgress.READY,
                    canPlay = true,
                    news = RequestNews.READY,
                    newsAt = start,
                )
                server.answer<MediaLookupResponse>("/api/media/m", movie("m", listOf(movieFile)))
                server.answer("$REQUESTS/titles/m/options", RequestOptions(true, request = ready))
                server.answer("$REQUESTS/1", ready)
                // Never back to a spinner.
                val next = models.awaitModel<Any> { it !is MediaScreenModel.Loaded || it.play != null }
                (next as MediaScreenModel.Loaded).run {
                    play?.mediaLinkId shouldBe movieFile.id
                    status?.text.shouldBeNull()
                    status?.isPlayExpected shouldBe false
                }
                delay(1.seconds)
            }
            server.sent<SeenRequestsBody>(HttpMethod.Put, "$REQUESTS/seen").first() shouldBe SeenRequestsBody(setOf(1), start)
        }

        test("whoever manages downloads can wait for one without a request") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/titles/m/options", RequestOptions(true))

            fun props(state: AcquisitionState) =
                TitleStatusProps(
                    "m",
                    MovieResponse(movie("m").movie, acquisition = TitleAcquisition(state, 0.5f, acquisitionId = AcquisitionId("a"))),
                    canPlay = false,
                    hasOwnDownloads = true,
                )
            requests.show(Permission.ManageTorrents, props = props(AcquisitionState.DOWNLOADING)) { models ->
                models.awaitModel<TitleStatusModel>().run {
                    isPlayExpected shouldBe true
                    progress?.percent shouldBe "50%"
                }
            }
            requests.show(Permission.ManageTorrents, props = props(AcquisitionState.NEEDS_ATTENTION)) { models ->
                models.awaitModel<TitleStatusModel>().isPlayExpected shouldBe false
            }
        }

        test("whoever manages downloads is told that a problem also stops the search") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/titles/m/options", RequestOptions(true))

            fun props(id: AcquisitionId?) =
                TitleStatusProps(
                    "m",
                    MovieResponse(
                        movie("m").movie,
                        acquisition = TitleAcquisition(AcquisitionState.NEEDS_ATTENTION, acquisitionId = id, isComplete = true),
                        wanted = WantedStatus(WantedState.NEEDS_ATTENTION, isSearchPaused = true),
                    ),
                    canPlay = false,
                    hasOwnDownloads = true,
                )
            requests.show(Permission.ManageTorrents, props = props(AcquisitionId("a"))) { models ->
                models.awaitModel<TitleStatusModel>().progress?.note shouldBe "The search is paused until it's fixed"
            }
            requests.show(props = props(null)) { models ->
                models
                    .awaitModel<TitleStatusModel>()
                    .progress
                    ?.note
                    .shouldBeNull()
            }
        }

        for (state in listOf(WantedState.NEEDS_ATTENTION, WantedState.NOT_MONITORED)) {
            test("a show also tells that the search is paused, with an episode that is $state") {
                val requests = FakeRequests()
                requests.server.answer("$REQUESTS/titles/s/options", RequestOptions(true))
                val download = TitleAcquisition(AcquisitionState.NEEDS_ATTENTION, acquisitionId = AcquisitionId("a"), isComplete = true)
                val wanted = ShowWanted(listOf(WantedCount(state, 1)))
                val page = TvShowResponse(show("s"), seasons = emptyList(), acquisition = download, wanted = wanted)
                val props = TitleStatusProps("s", page, canPlay = true, hasOwnDownloads = true)
                requests.show(Permission.ManageTorrents, props = props) { models ->
                    models
                        .awaitModel<TitleStatusModel>()
                        .progress
                        .shouldNotBeNull()
                        .note shouldBe
                        "The search is paused until it's fixed".takeIf { state == WantedState.NEEDS_ATTENTION }
                }
            }
        }

        test("nobody waits for a title that isn't released") {
            val requests = FakeRequests()
            val waiting = request(progress = RequestProgress.NOT_RELEASED)
            requests.server.answer("$REQUESTS/titles/wire:movie:1/options", RequestOptions(true, request = waiting))
            requests.show(props = TitleStatusProps("wire:movie:1", movie("wire:movie:1"), canPlay = false)) { models ->
                models.awaitModel<TitleStatusModel> { it.request != null }.run {
                    isPlayExpected shouldBe false
                    progress?.label shouldBe "Not released yet"
                }
            }
        }

        test("the open season is loaded again, and what is shown stays meanwhile") {
            val requests = FakeRequests()
            val server = requests.server
            val theSeason = season(1)
            server.answer<MediaLookupResponse>("/api/media/show", TvShowResponse(show("show"), listOf(theSeason)))
            var here = 1
            server.bodies["/api/media/s1"] = {
                json.encodeToString<MediaLookupResponse>(anystream.presentation.seasonResponse(1, available = 1..here))
            }

            fun loading(count: Int) =
                request(
                    kind = MediaKind.TV,
                    season = 1,
                    metadataId = "show",
                    progress = RequestProgress.DOWNLOADING,
                    due = 3,
                    here = count,
                    canPlay = true,
                )
            server.answer("$REQUESTS/titles/show/options", RequestOptions(true, request = loading(1)))
            server.answer("$REQUESTS/1", loading(1))
            val presenter = MediaScreenPresenter(requests.client())
            present({ presenter.model(MediaScreenProps(MetadataId("show"), server.changes())) }) { models ->
                fun MediaScreenModel.Loaded.playable() = seasonEpisodes?.episodes?.count { it.mediaLinkId != null }
                models
                    .awaitModel<MediaScreenModel.Loaded>()
                    .seasonEpisodes
                    ?.onShown
                    ?.invoke()
                models.awaitModel<MediaScreenModel.Loaded> { it.playable() == 1 }
                here = 2
                server.answer("$REQUESTS/1", loading(2))
                val next = models.awaitModel<Any> { it !is MediaScreenModel.Loaded || it.playable() != 1 }
                (next as MediaScreenModel.Loaded).playable() shouldBe 2
            }
        }

        test("whoever downloads a deleted title is told that it comes back") {
            val requests = FakeRequests()
            val path = "$REQUESTS/titles/wire:movie:1/options"
            requests.server.answer(path, RequestOptions(true, needsApproval = false, deletedCount = 1))
            requests.show(props = TitleStatusProps("wire:movie:1", movie("wire:movie:1"), canPlay = false)) { models ->
                models
                    .awaitModel<TitleStatusModel> { it.ask != null }
                    .ask
                    ?.onClick
                    ?.invoke()
                val question = models.awaitModel<TitleStatusModel> { it.question != null }.question.shouldNotBeNull()
                question.text shouldBe "It was deleted earlier."
                delay(1.seconds)
                requests.server.count(HttpMethod.Post, REQUESTS) shouldBe 0
                question.onConfirm()
                models.awaitModel<TitleStatusModel> { it.request != null }.question.shouldBeNull()
            }
            requests.server.count(HttpMethod.Post, REQUESTS) shouldBe 1

            RequestOptions(
                canRequest = true,
                latestSeason = SeasonOffer(5, 10, upcomingCount = 3, deletedCount = 1),
                allEpisodes = EpisodesOffer(5, 48, deletedCount = 4),
            ).toChoices().map { it.note } shouldBe
                listOf("3 haven't aired yet · 1 deleted episode comes back", "4 deleted episodes come back")
        }

        test("a denial stays new until the user has read it") {
            val requests = FakeRequests()
            val denied = request(
                7,
                SHOW,
                kind = MediaKind.TV,
                season = 5,
                progress = RequestProgress.DENIED,
                answer = "Too long",
                news = RequestNews.DENIED,
                newsAt = start,
            )
            requests.server.answer(OPTIONS, RequestOptions(true, latestSeason = SeasonOffer(5, 10), request = denied))
            // Another season is here, so the page has nothing about the request.
            requests.show(props = TitleStatusProps(SHOW, theShow, canPlay = true)) { models ->
                models.awaitModel<TitleStatusModel> { it.request != null }.text.shouldBeNull()
                delay(5.seconds)
            }
            requests.server.count(HttpMethod.Put, "$REQUESTS/seen") shouldBe 0
            requests.show(props = TitleStatusProps(SHOW, theShow, canPlay = false)) { models ->
                models.awaitModel<TitleStatusModel> { it.request != null }.detail shouldBe "Too long"
                delay(5.seconds)
            }
            requests.server.count(HttpMethod.Put, "$REQUESTS/seen") shouldBe 1
        }
    })
