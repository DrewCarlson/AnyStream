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
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RequestProgress
import anystream.models.UserMediaState
import anystream.models.api.AwaitedEpisode
import anystream.models.api.AwaitedState
import anystream.models.api.LoadingEpisodes
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.RequestOptions
import anystream.models.api.TitleAcquisition
import anystream.models.api.TvShowResponse
import anystream.models.api.UpNext
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.episode
import anystream.presentation.media.KnownTitle
import anystream.presentation.media.TitlePictures
import anystream.presentation.media.pictureDelay
import anystream.presentation.present
import anystream.presentation.season
import anystream.presentation.settings.things.answer
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val TITLE = "wire:movie:1"

class PlayWhenReadyPresenterTest :
    FunSpec({
        fun FakeRequests.presenter(vararg permissions: Permission) =
            client(*permissions).let { PlayWhenReadyPresenter(it, TitleStatusPresenter(it)) }

        fun FakeServer.answerRequest(
            progress: RequestProgress,
            fraction: Float? = null,
            id: String? = null,
            reply: String? = null,
        ) {
            val request = request(metadataId = id, progress = progress, fraction = fraction, answer = reply)
            answer("$REQUESTS/titles/$TITLE/options", RequestOptions(true, request = request))
            answer("$REQUESTS/1", request)
        }

        fun FakeServer.answerMovie(movie: MovieResponse = movie("m")) = answer<MediaLookupResponse>("/api/media/m", movie)

        test("a requested movie is followed until it plays by itself") {
            val requests = FakeRequests()
            val server = requests.server
            server.answerRequest(RequestProgress.SEARCHING)
            val pictures = TitlePictures("https://pictures/poster", "https://pictures/backdrop")
            var props by mutableStateOf(PlayWhenReadyProps(TITLE, isStored = false, KnownTitle(TITLE, movie(TITLE), pictures)))
            val played = mutableListOf<MediaLinkId>()
            props = props.copy(onPlay = { played += it })
            val presenter = requests.presenter()
            present({ presenter.model(props) }) { models ->
                val searching = models.awaitModel<PlayWhenReadyModel> { it.progress != null }
                searching.title shouldBe "Dune"
                searching.pictures shouldBe pictures
                searching.storedId.shouldBeNull()
                searching.progress shouldBe TitleProgress(TitleStep.SEARCHING, "Looking for a download")

                server.answerMovie()
                server.answerRequest(RequestProgress.DOWNLOADING, 0.42f, id = "m")
                val loading = models.awaitModel<PlayWhenReadyModel> { it.progress?.fraction != null && it.storedId != null }
                loading.progress?.percent shouldBe "42%"
                loading.storedId shouldBe MetadataId("m")
                loading.pictures shouldBe pictures

                server.answerRequest(RequestProgress.IMPORTING, id = "m")
                models.awaitModel<PlayWhenReadyModel> { it.progress?.step == TitleStep.IMPORTING }
                // Ready a moment before the page knows the file.
                server.answerRequest(RequestProgress.READY, id = "m")
                delay(10.seconds)
                models
                    .awaitModel<PlayWhenReadyModel>()
                    .progress
                    ?.step shouldBe TitleStep.IMPORTING
                props = props.copy(isVisible = false)
                server.answerMovie(movie("m", listOf(movieFile)))
                delay(1.minutes)
                played.shouldBeEmpty()
                props = props.copy(isVisible = true)
                delay(1.seconds)
                played shouldBe listOf(movieFile.id)
                delay(1.minutes)
                played.size shouldBe 1
            }
        }

        test("an administrator waits for a download without a request") {
            val requests = FakeRequests()
            val server = requests.server
            server.answer("$REQUESTS/titles/m/options", RequestOptions(true))
            val download = TitleAcquisition(AcquisitionState.DOWNLOADING, 0.5f, 120, AcquisitionId("a"))
            server.answerMovie(MovieResponse(movie("m").movie, acquisition = download))
            val presenter = requests.presenter(Permission.ManageTorrents)
            present({ presenter.model(PlayWhenReadyProps("m", isStored = true)) }) { models ->
                val loading = models.awaitModel<PlayWhenReadyModel> { it.progress != null }.progress.shouldNotBeNull()
                loading.run { listOf(label, percent, facts) } shouldBe listOf("Downloading", "50%", "2 min left")
                val problem = TitleAcquisition(
                    AcquisitionState.NEEDS_ATTENTION,
                    acquisitionId = AcquisitionId("a"),
                    reason = AcquisitionReason.NO_SOUND,
                )
                server.answerMovie(MovieResponse(movie("m").movie, acquisition = problem))
                models.awaitModel<PlayWhenReadyModel> { it.progress?.step == TitleStep.PROBLEM }.progress?.run {
                    listOf(
                        label,
                        facts,
                    )
                } shouldBe
                    listOf("The download needs attention", "The video has no sound")
                // Somebody has removed it.
                server.answerMovie()
                models.awaitModel<PlayWhenReadyModel> { it.progress?.label == "Nothing is downloading at the moment" }
            }
        }

        /** Season 1 has been requested, and [ready] is here. */
        fun FakeServer.answerShow(
            awaited: AwaitedEpisode?,
            ready: Int? = null,
            isReadyWatched: Boolean = false,
            progress: RequestProgress = RequestProgress.DOWNLOADING,
        ) {
            val request = request(
                kind = MediaKind.TV,
                metadataId = "show",
                progress = progress,
                fraction = 0.3f.takeIf { progress == RequestProgress.DOWNLOADING },
                due = 10,
                here = if (ready == null) 0 else 1,
            )
            answer("$REQUESTS/titles/show/options", RequestOptions(true, request = request))
            answer("$REQUESTS/1", request)
            val upNext = ready?.let { UpNext(episode(1, it), MediaLinkId("e$it")) }
            answer<MediaLookupResponse>(
                "/api/media/show",
                TvShowResponse(
                    show("show"),
                    listOf(season(1)),
                    upNext = upNext,
                    userStates = upNext
                        ?.let {
                            mapOf(
                                it.episode.id to UserMediaState(watchedAt = start.takeIf { isReadyWatched }),
                            )
                        }.orEmpty(),
                    awaited = awaited,
                ),
            )
        }

        test("a show waits for the next episode that wasn't seen, others only start when the user wants it") {
            val requests = FakeRequests()
            val server = requests.server
            val loading = AwaitedEpisode(
                episode(1, 1),
                state = AwaitedState.LOADING,
                acquisition = TitleAcquisition(AcquisitionState.DOWNLOADING, 0.5f, 120),
            )
            server.answerShow(loading, ready = 3)
            val played = mutableListOf<MediaLinkId>()
            val presenter = requests.presenter()
            val props = PlayWhenReadyProps("show", isStored = true, onPlay = { played += it })
            present({ presenter.model(props) }) { models ->
                val model = models.awaitModel<PlayWhenReadyModel> { it.progress?.note != null }
                model.episode shouldBe "S1 E1 · ${episode(1, 1).name}"
                // Of this episode, not of the whole season.
                model.progress shouldBe
                    TitleProgress(TitleStep.DOWNLOADING, "Downloading", 0.5f, "2 min left", "1 of 10 episodes are here")
                model.ready?.label shouldBe "Play S1 E3 now"
                delay(1.minutes)
                played.shouldBeEmpty()
                server.answerShow(AwaitedEpisode(episode(1, 1), MediaLinkId("e1")), ready = 1)
                delay(5.seconds)
                played shouldBe listOf(MediaLinkId("e1"))
            }
            played.clear()
            server.answerShow(loading, ready = 3)
            present({ presenter.model(props) }) { models ->
                models
                    .awaitModel<PlayWhenReadyModel> { it.ready != null }
                    .ready
                    .shouldNotBeNull()
                    .onPlay()
                server.answerShow(AwaitedEpisode(episode(1, 1), MediaLinkId("e1")), ready = 1)
                delay(10.seconds)
                played shouldBe listOf(MediaLinkId("e3"))
            }
        }

        test("an episode that doesn't come is told plainly, and one that was seen isn't offered") {
            val requests = FakeRequests()
            val server = requests.server
            val played = mutableListOf<MediaLinkId>()
            val presenter = requests.presenter()

            suspend fun find(
                state: AwaitedState,
                isReadyWatched: Boolean = false,
            ): PlayWhenReadyModel {
                server.answerShow(AwaitedEpisode(episode(1, 4), state = state), ready = 1, isReadyWatched = isReadyWatched)
                var found: PlayWhenReadyModel? = null
                present({ presenter.model(PlayWhenReadyProps("show", isStored = true, onPlay = { played += it })) }) { models ->
                    found = models.awaitModel<PlayWhenReadyModel> { it.progress != null }
                    delay(1.minutes)
                }
                return found.shouldNotBeNull()
            }
            find(AwaitedState.NOT_WANTED).run {
                progress shouldBe TitleProgress(
                    TitleStep.PROBLEM,
                    "This episode isn't part of your request",
                    note = "Downloading",
                )
                ready?.label shouldBe "Play S1 E1 now"
            }
            find(AwaitedState.PROBLEM).progress?.run { listOf(label, facts) } shouldBe
                listOf("This episode couldn't be downloaded", "An administrator needs to look into it.")
            find(AwaitedState.NOT_FOUND_YET).progress?.run { listOf(label, facts) } shouldBe
                listOf("Not found yet", "The server keeps looking.")
            find(AwaitedState.NOT_RELEASED).progress?.run { listOf(label, facts) } shouldBe listOf("Not released yet", "No air date yet")
            find(AwaitedState.SEARCHING, isReadyWatched = true).ready.shouldBeNull()
            played.shouldBeEmpty()
        }

        test("from older servers the first episode that arrives is played, but not one that was watched before") {
            val requests = FakeRequests()
            val server = requests.server
            server.answer("$REQUESTS/titles/show/options", RequestOptions(true))
            val loading = TitleAcquisition(AcquisitionState.DOWNLOADING, 0.1f, episodes = listOf(LoadingEpisodes(1, listOf(1, 2, 3))))

            fun answerShow(
                upNext: UpNext? = null,
                unwatched: Int = 0,
                acquisition: TitleAcquisition? = loading,
            ) = server.answer<MediaLookupResponse>(
                "/api/media/show",
                TvShowResponse(
                    show("show"),
                    listOf(season(1)),
                    upNext = upNext,
                    userStates = mapOf(MetadataId("show") to UserMediaState(unwatchedCount = unwatched)),
                    acquisition = acquisition,
                ),
            )
            answerShow()
            val played = mutableListOf<MediaLinkId>()
            val presenter = requests.presenter()
            present({ presenter.model(PlayWhenReadyProps("show", isStored = true, onPlay = { played += it })) }) { models ->
                models.awaitModel<PlayWhenReadyModel> { it.progress != null }.progress?.facts shouldBe "Season 1 · Episodes 1–3"
                answerShow(UpNext(episode(1, 1), MediaLinkId("watched")))
                delay(10.seconds)
                played.shouldBeEmpty()
                answerShow(UpNext(episode(1, 2), MediaLinkId("new")), unwatched = 1)
                delay(5.seconds)
                played shouldBe listOf(MediaLinkId("new"))
            }
        }

        test("a short loss of the connection isn't the end") {
            val requests = FakeRequests()
            val server = requests.server
            server.answerRequest(RequestProgress.DOWNLOADING, 0.5f, id = "m")
            server.answerMovie()
            val played = mutableListOf<MediaLinkId>()
            val presenter = requests.presenter()
            val props = PlayWhenReadyProps(TITLE, isStored = false, KnownTitle(TITLE, movie(TITLE)), onPlay = { played += it })
            present({ presenter.model(props) }) { models ->
                models.awaitModel<PlayWhenReadyModel> { it.progress?.fraction == 0.5f }
                server.statuses["/api/media/m"] = HttpStatusCode.BadGateway
                val lost = models.awaitModel<PlayWhenReadyModel> { it.progress?.label == "No connection to your server" }
                lost.title shouldBe "Dune"
                lost.progress?.fraction shouldBe 0.5f
                delay(1.minutes)
                server.statuses -= "/api/media/m"
                models.awaitModel<PlayWhenReadyModel> { it.progress?.label == "Downloading" }
                server.answerMovie(movie("m", listOf(movieFile)))
                delay(5.seconds)
                played shouldBe listOf(movieFile.id)
            }
        }

        test("it says plainly when nothing comes") {
            val requests = FakeRequests()
            val server = requests.server
            val presenter = requests.presenter()
            val props = PlayWhenReadyProps(TITLE, isStored = false, KnownTitle(TITLE, movie(TITLE)))
            server.answerRequest(RequestProgress.DENIED, reply = "Too long")
            present({ presenter.model(props) }) { models ->
                models.awaitModel<PlayWhenReadyModel> { it.progress != null }.progress shouldBe
                    TitleProgress(TitleStep.PROBLEM, "Denied", facts = "Too long")
            }
            server.answerRequest(RequestProgress.PROBLEM)
            present({ presenter.model(props) }) { models ->
                models.awaitModel<PlayWhenReadyModel> { it.progress != null }.progress?.facts shouldBe
                    "An administrator needs to look into it."
            }
            server.answer("$REQUESTS/titles/gone/options", RequestOptions(false))
            server.missing += "/api/media/gone"
            present({ presenter.model(PlayWhenReadyProps("gone", isStored = true)) }) { models ->
                models.awaitModel<PlayWhenReadyModel> { it.progress != null }.progress?.label shouldBe "This title isn't available"
            }
        }

        test("the parts of a status") {
            val show = request(
                kind = MediaKind.TV,
                progress = RequestProgress.DOWNLOADING,
                fraction = 0.256f,
                secondsLeft = 600,
                due = 10,
                here = 3,
            )
            show.toTitleProgress().shouldNotBeNull().run {
                percent shouldBe "26%"
                facts shouldBe "10 min left"
                note shouldBe "3 of 10 episodes are here"
                isBusy shouldBe true
            }
            request(progress = RequestProgress.NOT_FOUND_YET).toTitleProgress().shouldNotBeNull().run {
                isBusy shouldBe false
                facts shouldBe "The server keeps looking."
            }
            request(progress = RequestProgress.READY).toTitleProgress().shouldBeNull()
            // Others can't do anything about a file that stands in the way.
            TitleAcquisition(AcquisitionState.NEEDS_ATTENTION, isComplete = true).run {
                toTitleProgress()?.facts shouldBe "An administrator needs to look into it."
                toTitleProgress(canPlay = true).shouldBeNull()
            }
        }

        test("a missing picture is asked for less and less often") {
            (1..4).map(::pictureDelay) shouldBe listOf(2.seconds, 4.seconds, 8.seconds, 16.seconds)
            pictureDelay(50) shouldBe 5.minutes
        }
    })
