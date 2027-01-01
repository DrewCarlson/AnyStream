/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.presentation.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.UserId
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvPlayback
import anystream.models.api.TvReminder
import anystream.presentation.FakeServer
import anystream.presentation.app.AppMessage
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AppUiProps
import anystream.presentation.appUiPresenter
import anystream.presentation.authed
import anystream.presentation.awaitModel
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.player.VideoPlayerModel
import anystream.presentation.present
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val REMINDERS = "/api/live-tv/reminders"

class ReminderMessageTest :
    FunSpec({
        data class Shown(
            val message: AppMessage?,
            val isSupported: Boolean?,
        )

        fun reminder(
            id: String,
            startsIn: Int,
        ): TvReminder {
            val start = (Clock.System.now() + startsIn.minutes).toEpochMilliseconds()
            return TvReminder(TvChannel("a", "Cinema"), TvAiring(id, "a", start, start + 60.minutes.inWholeMilliseconds, "Film $id"))
        }

        @Composable
        fun shown(
            client: AnyStreamClient,
            route: Routes? = Routes.Home,
            onWatch: (TvReminder) -> Unit = {},
        ): Shown {
            LaunchedEffect(Unit) { client.tvReminders.keep() }
            val message = reminderMessage(client, UserId("user"), route, onWatch)
            val isSupported by client.tvReminders.isSupported.collectAsState()
            return Shown(message, isSupported)
        }

        fun FakeServer.remindOf(vararg reminders: TvReminder) {
            val body = json.encodeToString(reminders.toList())
            bodies[REMINDERS] = { body }
        }

        test("texts tell whether a program has started") {
            val reminder = reminder("1", startsIn = 1)
            reminder.toNotice(now = reminder.airing.start - 1).text shouldBe "Starts soon on Cinema"
            reminder.toNotice(now = reminder.airing.start).text shouldBe "On now on Cinema"
        }

        test("each program is told once, also while something else plays") {
            val server = FakeServer()
            val client = server.client()
            server.remindOf(reminder("1", startsIn = -5), reminder("2", startsIn = 1), reminder("3", startsIn = 9))
            val watched = mutableListOf<String>()
            val player = Routes.Player(MediaLinkId("file"))
            present({ shown(client, player) { watched += it.airing.id } }) { models ->
                val first = models.awaitModel<Shown> { it.message != null }.message.shouldNotBeNull()
                first.notice.title shouldBe "Film 1"
                first.openLabel shouldBe "Watch"
                first.onDismiss?.invoke()
                val second = models.awaitModel<Shown> { it.message?.notice?.title == "Film 2" }.message.shouldNotBeNull()
                second.onOpen()
                watched shouldBe listOf("2")
                // The third one starts too late.
                models.awaitModel<Shown> { it.message == null }
                second.wasTold() shouldBe true
            }
            // The app was started again.
            val restarted = server.restartedClient()
            present({ shown(restarted) }) { models ->
                models.awaitModel<Shown> { it.isSupported == true }
                restarted.tvReminders.due.value
                    .shouldBeNull()
            }
        }

        test("nothing is told about the channel that plays") {
            val server = FakeServer()
            val client = server.client()
            val reminder = reminder("1", startsIn = 0)
            server.remindOf(reminder)
            val playback = TvPlayback(reminder.channel, reminder.airing, now = 0, position = 0, file = MediaLinkId("file"))
            var route by mutableStateOf<Routes?>(Routes.Player(MediaLinkId("file"), airing = playback))
            present({ shown(client, route) }) { models ->
                delay(1.minutes)
                client.tvReminders.wasTold(reminder) shouldBe true
                route = Routes.Home
                delay(1.minutes)
                (models.value as Shown).message.shouldBeNull()
            }
        }

        test("a first request that fails is soon repeated") {
            val server = FakeServer()
            val client = server.client()
            present({ shown(client) }) { models ->
                delay(1.seconds)
                client.tvReminders.isSupported.value
                    .shouldBeNull()
                server.remindOf()
                models.awaitModel<Shown> { it.isSupported == true }
            }
        }

        test("a reminder plays its channel, unless the user has gone on before the server answers") {
            for (goesOn in listOf(false, true)) {
                val server = FakeServer()
                val reminder = reminder("1", startsIn = 0)
                server.remindOf(reminder)
                val answer = CompletableDeferred<String>()
                server.bodies["/api/live-tv/tune"] = { answer.await() }
                val presenter = appUiPresenter(server)
                present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                    val home = models.awaitModel<AppUiModel> { it.message?.openLabel == "Watch" }
                    home.message.shouldNotBeNull().onOpen()
                    if (goesOn) {
                        home.navigate(Routes.History)
                        models.awaitModel<AppUiModel> { it.screen is HistoryScreenModel }
                    }
                    val playback = TvPlayback(reminder.channel, reminder.airing, now = 0, position = 0, file = MediaLinkId("file"))
                    answer.complete(json.encodeToString(playback))
                    delay(5.seconds)
                    ((models.value as AppUiModel).screen is VideoPlayerModel) shouldBe !goesOn
                }
            }
        }

        test("a server without live TV is hardly asked") {
            val server = FakeServer()
            server.missing += REMINDERS
            val client = server.client()
            present({ shown(client) }) {
                delay(30.minutes)
                client.tvReminders.isSupported.value shouldBe false
                server.requests.count { it.url.encodedPath == REMINDERS } shouldBe 1
            }
        }
    })
