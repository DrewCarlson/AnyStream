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
package anystream.presentation.server

import anystream.client.json
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackSession
import anystream.models.PlaybackSessionId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.PlaybackSessions
import anystream.models.api.SessionCommand
import anystream.models.api.SessionGraph
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.episode
import anystream.presentation.present
import anystream.presentation.watched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val SESSIONS = "/api/admin/playback-sessions"
private const val STOP = "/api/stream/stop"

class PlayingDetailsPresenterTest :
    FunSpec({
        val lea = UserPublic(UserId("lea"), "lea", "Lea")
        val tom = UserPublic(UserId("tom"), "tom", "Tom")
        val id = PlaybackSessionId("a")
        val stream = PlaybackSession(
            id = id,
            state = watched(episode(1, 2), 10.minutes).copy(userId = lea.id),
            method = PlaybackMethod.HLS_FULL,
            reasons = setOf(PlaybackReason.BANDWIDTH_LIMIT),
            isRemote = true,
            canControl = true,
        )

        fun FakeServer.plays(vararg sessions: PlaybackSession) {
            bodies[SESSIONS] = { json.encodeToString(PlaybackSessions(sessions.toList(), users = mapOf(lea.id to lea, tom.id to tom))) }
        }

        fun FakeServer.commands(id: PlaybackSessionId): List<SessionCommand> =
            requests
                .filter { it.method == HttpMethod.Post && it.url.encodedPath == "$SESSIONS/${id.value}/command" }
                .map { json.decodeFromString((it.body as TextContent).text) }

        test("a stream is paused and gets a message") {
            val server = FakeServer()
            server.plays(stream)
            server.bodies["$SESSIONS/a/graph"] = { json.encodeToString(SessionGraph(5.seconds, listOf(8_000_000), listOf(2.5f))) }
            val presenter = PlayingDetailsPresenter(server.client())
            var changedLimits = 0
            val props = PlayingDetailsProps(id, onRemoteLimitClicked = { changedLimits++ })
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<PlayingDetailsModel> { it.bandwidth != null && it.speed != null }
                loaded.session.shouldNotBeNull().isPaused shouldBe false
                loaded.bandwidth?.latest shouldBe "8 Mbps"
                loaded.speed?.latest shouldBe "2.5×"
                loaded.onChangeLimit.shouldNotBeNull().invoke()

                loaded.onPause()
                val refused = models.awaitModel<PlayingDetailsModel> { it.feedback.message != null }
                refused.feedback.message shouldBe "Couldn't pause playback. Try again."
                refused.feedback.isError shouldBe true
                refused.session?.isPaused shouldBe false
                refused.feedback.onShown()

                server.bodies["$SESSIONS/a/command"] = { "" }
                refused.onPause()
                // The button changes before the player answers, and back when it never does.
                models.awaitModel<PlayingDetailsModel> { it.session?.isPaused == true }
                val going = models.awaitModel<PlayingDetailsModel> { it.session?.isPaused == false && !it.isBusy }
                going.onSendMessage(" Dinner is ready ")
                val sent = models.awaitModel<PlayingDetailsModel> { it.feedback.message != null }
                sent.feedback.message shouldBe "Message sent"
                sent.feedback.isError shouldBe false
            }
            changedLimits shouldBe 1
            server.commands(id) shouldBe
                listOf(SessionCommand.Pause, SessionCommand.Pause, SessionCommand.Message("Dinner is ready"))
        }

        test("a stream is stopped with a message, and stays as it was last") {
            val server = FakeServer()
            server.plays(stream)
            val presenter = PlayingDetailsPresenter(server.client())
            val props = PlayingDetailsProps(id)
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<PlayingDetailsModel> { it.session != null }
                loaded.onChangeLimit.shouldBeNull()
                loaded.onStop(null)
                val refused = models.awaitModel<PlayingDetailsModel> { it.feedback.message != null && !it.isBusy }
                refused.feedback.message shouldBe "Couldn't stop playback. Try again."
                refused.feedback.onShown()

                server.bodies["$STOP/a"] = { "" }
                server.plays()
                refused.onStop("Good night")
                val ended = models.awaitModel<PlayingDetailsModel> { it.hasEnded }
                ended.session.shouldNotBeNull().user shouldBe lea
                ended.others shouldBe emptyList()
            }
            server.requests
                .last { it.method == HttpMethod.Delete }
                .url
                .parameters["message"] shouldBe "Good night"
        }

        test("another quality starts a new stream, which is followed") {
            val server = FakeServer()
            server.plays(stream)
            val presenter = PlayingDetailsPresenter(server.client())
            val props = PlayingDetailsProps(id)
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<PlayingDetailsModel> { it.session != null }
                server.plays(stream.copy(id = PlaybackSessionId("b"), replaces = id))
                loaded.onRetry()
                models.awaitModel<PlayingDetailsModel> { it.session?.id?.value == "b" }.hasEnded shouldBe false
                server.plays(stream.copy(id = PlaybackSessionId("b")))
                loaded.onRetry()
                server.bodies["$SESSIONS/b/command"] = { "" }
                models.awaitModel<PlayingDetailsModel> { it.session?.replaces == null }.onPause()
                models.awaitModel<PlayingDetailsModel> { it.session?.isPaused == true }.hasEnded shouldBe false
            }
            server.commands(PlaybackSessionId("b")) shouldBe listOf(SessionCommand.Pause)
        }

        test("who watches together has a stream each, and older servers have no graphs") {
            val server = FakeServer()
            val group = listOf(lea.id, tom.id)
            val other = stream.copy(id = PlaybackSessionId("b"), state = stream.state.copy(userId = tom.id), group = group)
            server.plays(stream.copy(group = group), other, stream.copy(id = PlaybackSessionId("c")))
            server.missing += "$SESSIONS/a/graph"
            val presenter = PlayingDetailsPresenter(server.client())
            val props = PlayingDetailsProps(id)
            present({ presenter.model(props) }) { models ->
                val model = models.awaitModel<PlayingDetailsModel> { it.session != null }
                model.others.map { it.id.value } shouldBe listOf("b")
                model.others.single().user shouldBe tom
                model.bandwidth.shouldBeNull()
            }
        }

        test("a failure can be tried again, and what isn't there has ended") {
            val server = FakeServer()
            val presenter = PlayingDetailsPresenter(server.client())
            val props = PlayingDetailsProps(id)
            present({ presenter.model(props) }) { models ->
                val failed = models.awaitModel<PlayingDetailsModel> { it.hasFailed }
                failed.hasEnded shouldBe false
                server.plays()
                failed.onRetry()
                models.awaitModel<PlayingDetailsModel> { it.hasEnded }.session.shouldBeNull()
            }
        }
    })
