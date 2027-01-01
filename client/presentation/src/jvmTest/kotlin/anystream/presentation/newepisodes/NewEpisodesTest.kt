/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.newepisodes

import anystream.client.json
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.MediaLookupResponse
import anystream.models.api.NewEpisode
import anystream.models.api.NewEpisodesResponse
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import anystream.models.api.SeenEpisodesBody
import anystream.models.api.TvShowResponse
import anystream.models.api.UpcomingEpisode
import anystream.models.api.UpcomingEpisodesResponse
import anystream.presentation.FakeServer
import anystream.presentation.FakeSocket
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.core.LastLoaded
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.present
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.websocket.Frame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val NEW_EPISODES = "/api/new-episodes"

@OptIn(ExperimentalCoroutinesApi::class)
class NewEpisodesTest :
    FunSpec({
        val start = Instant.parse("2026-01-10T12:00:00Z")

        fun episode(
            id: String,
            showId: String = "show",
            minute: Int = 0,
            isNew: Boolean = true,
        ) = NewEpisode(MetadataId(id), "Pilot", MetadataId(showId), "Show $showId", 1, 2, start + minute.minutes, isNew)

        fun upcoming(day: Int) = UpcomingEpisode(MetadataId("u$day"), "Pilot", MetadataId("show"), "Show", 1, 2, LocalDate(2026, 1, day))

        test("opening the list marks what it shows as seen") {
            val server = FakeServer()
            val isMarked = CompletableDeferred<Unit>()
            val presenter = NewEpisodesScreenPresenter(server.client())
            present({ presenter.model(NewEpisodesScreenProps()) }) { models ->
                val failed = models.awaitModel<NewEpisodesScreenModel> { it.failure != null }
                failed.episodes shouldBe null
                server.bodies[NEW_EPISODES] = {
                    json.encodeToString(NewEpisodesResponse(listOf(episode("b", minute = 1), episode("a", isNew = false))))
                }
                server.bodies["$NEW_EPISODES/seen"] = {
                    isMarked.complete(Unit)
                    ""
                }
                server.bodies["$NEW_EPISODES/count"] = { """{"count":0}""" }
                failed.onRetry()
                // They stay marked until the next time.
                val loaded = models.awaitModel<NewEpisodesScreenModel> { it.episodes != null && !it.isLoading }
                loaded.episodes?.map { it.isNew } shouldBe listOf(true, false)
                isMarked.await()
            }
            val body = server.requests
                .single { it.url.encodedPath == "$NEW_EPISODES/seen" }
                .body
                .toByteArray()
                .decodeToString()
            json.decodeFromString<SeenEpisodesBody>(body).until shouldBe start + 1.minutes
        }

        test("upcoming episodes are shown when the server knows them") {
            val server = FakeServer()
            server.bodies[NEW_EPISODES] = { json.encodeToString(NewEpisodesResponse()) }
            val presenter = NewEpisodesScreenPresenter(server.client())
            val lastLoaded = LastLoaded()
            present({ presenter.model(NewEpisodesScreenProps(lastLoaded)) }) { models ->
                val loaded = models.awaitModel<NewEpisodesScreenModel> { it.episodes != null && !it.isLoading }
                loaded.upcoming shouldBe emptyList()
                loaded.failure shouldBe null
                server.bodies["$NEW_EPISODES/upcoming"] = { json.encodeToString(UpcomingEpisodesResponse(listOf(upcoming(10)))) }
                loaded.onRetry()
                models.awaitModel<NewEpisodesScreenModel> { it.upcoming == listOf(upcoming(10)) }
            }
            // Returning to the screen starts from there.
            server.bodies.clear()
            present({ presenter.model(NewEpisodesScreenProps(lastLoaded)) }) { models ->
                models.awaitModel<NewEpisodesScreenModel>().upcoming shouldBe listOf(upcoming(10))
            }
        }

        test("nothing is marked when nothing is new") {
            val server = FakeServer()
            server.bodies[NEW_EPISODES] = { json.encodeToString(NewEpisodesResponse(listOf(episode("a", isNew = false)))) }
            val presenter = NewEpisodesScreenPresenter(server.client())
            present({ presenter.model(NewEpisodesScreenProps()) }) { models ->
                models.awaitModel<NewEpisodesScreenModel> { it.episodes?.size == 1 && !it.isLoading }
            }
            server.requests.none { it.method == HttpMethod.Put } shouldBe true
        }

        test("the count agrees with the list when nothing in it is new anymore") {
            val server = FakeServer()
            server.bodies["$NEW_EPISODES/count"] = { """{"count":1}""" }
            server.bodies[NEW_EPISODES] = { json.encodeToString(NewEpisodesResponse()) }
            val client = server.client()
            runTest {
                backgroundScope.launch { client.newEpisodes.keepUnseenCount() }
                client.newEpisodes.unseenCount.first { it == 1 }
                // The episode was watched in the meantime.
                server.bodies["$NEW_EPISODES/count"] = { """{"count":0}""" }
                val presenter = NewEpisodesScreenPresenter(client)
                present({ presenter.model(NewEpisodesScreenProps()) }) { models ->
                    models.awaitModel<NewEpisodesScreenModel> { it.episodes != null && !it.isLoading }
                    client.newEpisodes.unseenCount.first { it == 0 }
                }
                // It also asks again after a while.
                testScheduler.currentTime shouldBeLessThan 1.minutes.inWholeMilliseconds
            }
        }

        test("the setting returns when it can't be changed") {
            val server = FakeServer()
            server.bodies[NEW_EPISODES] = { json.encodeToString(NewEpisodesResponse()) }
            val presenter = NewEpisodesScreenPresenter(server.client())
            present({ presenter.model(NewEpisodesScreenProps()) }) { models ->
                models.awaitModel<NewEpisodesScreenModel> { it.episodes != null && !it.isLoading }.onSetFollowsWatched(false)
                val failed = models.awaitModel<NewEpisodesScreenModel> { it.hasFailedToChange }
                failed.followsWatched shouldBe true
                server.bodies["$NEW_EPISODES/settings"] = { "" }
                server.bodies[NEW_EPISODES] = { json.encodeToString(NewEpisodesResponse(followsWatched = false)) }
                failed.onSetFollowsWatched(false)
                models.awaitModel<NewEpisodesScreenModel> { !it.followsWatched && !it.isLoading }.hasFailedToChange shouldBe false
            }
        }

        test("an older server is recognized") {
            val server = FakeServer()
            server.bodies[NEW_EPISODES] = { "<html></html>" }
            server.contentTypes[NEW_EPISODES] = "text/html"
            val presenter = NewEpisodesScreenPresenter(server.client())
            present({ presenter.model(NewEpisodesScreenProps()) }) { models ->
                models
                    .awaitModel<NewEpisodesScreenModel> { it.failure != null }
                    .failure
                    .shouldNotBeNull() shouldContain "Update your server"
            }
        }

        test("a show is followed on its page, which older servers don't offer") {
            val server = FakeServer()

            fun answer(isFollowing: Boolean?) {
                val response = TvShowResponse(tvShow = show("a"), seasons = emptyList(), isFollowing = isFollowing)
                server.bodies["/api/media/a"] = { json.encodeToString<MediaLookupResponse>(response) }
            }
            answer(isFollowing = null)
            val presenter = MediaScreenPresenter(server.client())
            present({ presenter.model(MediaScreenProps(MetadataId("a"), server.changes())) }) { models ->
                models.awaitModel<MediaScreenModel.Loaded>().follow shouldBe null
            }

            answer(isFollowing = false)
            val changes = server.changes()
            present({ presenter.model(MediaScreenProps(MetadataId("a"), changes)) }) { models ->
                val loaded = models.awaitModel<MediaScreenModel.Loaded> { it.follow != null }
                loaded.follow?.isFollowing shouldBe false
                loaded.follow?.onSetFollowing(true)
                models.awaitModel<MediaScreenModel.Loaded> { it.feedback != null }.follow?.isFollowing shouldBe false

                server.bodies["$NEW_EPISODES/shows/a"] = { "" }
                models.awaitModel<MediaScreenModel.Loaded>().follow?.onSetFollowing(true)
                models.awaitModel<MediaScreenModel.Loaded> { it.follow?.isFollowing == true }
            }
        }

        test("the count belongs to the user who is signed in") {
            val server = FakeServer()
            server.bodies["$NEW_EPISODES/count"] = { """{"count":3}""" }
            val client = server.client()
            runTest {
                backgroundScope.launch { client.newEpisodes.keepUnseenCount() }
                client.newEpisodes.unseenCount.first { it == 3 }
                server.bodies.remove("$NEW_EPISODES/count")
                server.session.writeUser(UserPublic(UserId("other"), "other", "Other"))
                client.newEpisodes.unseenCount.first { it == null }
                server.bodies["$NEW_EPISODES/count"] = { """{"count":120}""" }
                client.newEpisodes.unseenCount
                    .first { it != null }
                    .toBadge() shouldBe "99+"
            }
        }

        test("the count is asked for again after changes were missed") {
            val server = FakeServer()
            val socket = FakeSocket()
            server.bodies["$NEW_EPISODES/count"] = { """{"count":1}""" }
            server.sockets["/api/ws/notifications"] = { socket }
            val client = server.client()
            val scope = CoroutineScope(Dispatchers.Default)
            try {
                scope.launch { client.newEpisodes.keepUnseenCount() }
                client.notifications.start()
                withTimeout(20.seconds) {
                    client.newEpisodes.unseenCount.first { it == 1 }
                    // Until it also listens to changes.
                    delay(500.milliseconds)
                    server.bodies["$NEW_EPISODES/count"] = { """{"count":2}""" }
                    val batch = NotificationBatch(listOf(Notification.ResyncRequired))
                    socket.incoming.trySend(Frame.Text(json.encodeToString(NotificationBatch.serializer(), batch)))
                    client.newEpisodes.unseenCount.first { it == 2 }
                }
            } finally {
                scope.cancel()
                client.notifications.close()
            }
        }

        test("a notice tells about every show that has something new") {
            val episodes = listOf(
                episode("c", showId = "a", minute = 3),
                episode("b", showId = "b", minute = 2),
                episode("a", showId = "a", minute = 1),
                episode("d", showId = "d", minute = 1),
                episode("e", showId = "b", isNew = false),
            )
            episodes.toNotices(since = start + 1.minutes) shouldBe listOf(
                NewEpisodesNotice(MetadataId("a"), "Show a", "2 new episodes", opens = MetadataId("a")),
                NewEpisodesNotice(MetadataId("b"), "Show b", "S1 · E2 · Pilot", opens = MetadataId("b")),
            )
            episodes.toNotices(since = start + 3.minutes) shouldBe emptyList()
        }
    })
