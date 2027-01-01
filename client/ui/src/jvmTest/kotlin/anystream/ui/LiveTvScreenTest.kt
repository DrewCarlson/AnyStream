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
package anystream.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.dp
import anystream.client.AnyStreamClient
import anystream.client.SessionManager
import anystream.client.json
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvGuide
import anystream.models.api.TvPreference
import anystream.models.api.TvRow
import anystream.presentation.app.AppMessage
import anystream.presentation.app.AppNotice
import anystream.presentation.livetv.GuideCell
import anystream.presentation.livetv.LiveTvScreenModel
import anystream.presentation.livetv.Television
import anystream.routing.Routes
import anystream.ui.components.AppMessageBar
import anystream.ui.components.AppMessageDialog
import anystream.ui.music.NoStorage
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val MINUTE = 60_000L

private fun airing(
    channel: String,
    start: Int,
    end: Int,
    title: String,
) = TvAiring("$channel:$start", channel, start * MINUTE, end * MINUTE, title)

private val TvRow.cells: List<GuideCell> get() = programs.map { GuideCell(it.start, it.end, it.title, it) }

/** Like "First, t0 to t30, Cinema". */
private val clock: (Instant) -> String = { "t${it.toEpochMilliseconds() / MINUTE}" }

class LiveTvScreenTest :
    FunSpec({
        val movies = TvRow(
            TvChannel("library-1", "Cinema", number = "8"),
            listOf(
                airing("library-1", 0, 30, "First"),
                airing("library-1", 30, 60, "Second"),
                airing("library-1", 60, 90, "Third"),
            ),
            TvPreference(favorite = true),
        )
        val tuner = TvRow(
            TvChannel("local-1", "Broadcast", number = "9", kind = "tuner"),
            listOf(airing("local-1", 0, 90, "Evening news")),
        )
        val second = "Second, t30 to t60, on now, Cinema"
        val news = "Evening news, t0 to t90, on now, Broadcast"

        fun guide(onSelect: (GuideCell?) -> Unit = {}) =
            ScreenFixture {
                val focus = remember { GuideFocus() }
                val scroll = rememberScrollState()
                Column {
                    listOf(movies, tuner).forEachIndexed { index, row ->
                        GuideRow(
                            row = row,
                            cells = row.cells,
                            now = 35 * MINUTE,
                            clock = clock,
                            channelWidth = 168.dp,
                            minuteWidth = 6.dp,
                            scroll = scroll,
                            focus = focus,
                            index = index,
                            isFirst = index == 0,
                            onSelect = onSelect,
                        )
                    }
                }
            }

        test("the focus starts at what is on now and returns to the same time after a long program") {
            var selected: String? = null
            guide { selected = it?.program?.id }.use { screen ->
                screen.moveTo(second, Key.DirectionRight)
                screen.press(Key.DirectionDown)
                screen.focused shouldBe news
                screen.press(Key.DirectionCenter)
                selected shouldBe "local-1:0"
                screen.press(Key.DirectionUp)
                screen.focused shouldBe second
                screen.press(Key.DirectionCenter)
                selected shouldBe "library-1:30"
            }
        }

        test("screen readers get the number of a channel and whether it is a favorite") {
            guide().use { screen ->
                screen.names shouldContain "Cinema, channel 8, favorite"
                screen.names shouldContain "Broadcast, channel 9"
            }
        }

        test("a cell that is too narrow has no text, but can be read aloud") {
            ScreenFixture(isTelevision = false) {
                GuideRow(
                    row = movies,
                    cells = movies.cells,
                    now = 35 * MINUTE,
                    clock = clock,
                    channelWidth = 84.dp,
                    minuteWidth = 1.dp,
                    scroll = rememberScrollState(),
                    focus = remember { GuideFocus() },
                    index = 0,
                    onSelect = {},
                )
            }.use { screen ->
                screen.names shouldContain second
                screen.names shouldNotContain "Second"
            }
        }

        test("Now leads back to what is on, and a server that doesn't answer is told") {
            val start = 1_000_000 * 30L
            val film = TvAiring("film", "a", start * MINUTE, (start + 30) * MINUTE, "Film")
            val guide = TvGuide(start * MINUTE, listOf(TvRow(TvChannel("a", "Cinema"), listOf(film))))
            val status = AtomicReference(HttpStatusCode.OK)
            val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
                routing {
                    get("/api/live-tv/guide") { call.respondText(json.encodeToString(guide), ContentType.Application.Json, status.get()) }
                }
            }.start()
            val scope = CoroutineScope(Dispatchers.Unconfined)
            try {
                val port = server.engine
                    .resolvedConnectors()
                    .first()
                    .port
                val client = AnyStreamClient(
                    serverUrl = "http://127.0.0.1:$port",
                    httpClient = HttpClient { install(WebSockets) },
                    sessionManager = SessionManager(NoStorage),
                    dataStore = NoStorage,
                )
                val tv = Television(client.liveTv, scope, onPlay = {}, onOpenTitle = {})
                tv.retry()
                eventually(15.seconds) { tv.isLoaded shouldBe true }
                ScreenFixture(
                    width = 400,
                    height = 800,
                    isTelevision = false,
                    hasTabs = false,
                    screens = mapOf("guide" to { LiveTvScreen(LiveTvScreenModel(tv), onBackClick = {}) }),
                ).use { screen ->
                    val name = screen.names.first { it.startsWith("Film, ") }
                    val place = screen.boundsOf(name).center
                    screen.swipe(from = place.copy(x = 380f), to = place.copy(x = 20f))
                    screen.boundsOf(name).isEmpty shouldBe true
                    screen.click("Now")
                    screen.advance(1.seconds)
                    screen.boundsOf(name).isEmpty shouldBe false

                    status.set(HttpStatusCode.ServiceUnavailable)
                    tv.retry()
                    eventually(15.seconds) { tv.isOutdated shouldBe true }
                    screen.advance(1.seconds)
                    screen.names shouldContain "Couldn't update the guide."
                }
            } finally {
                scope.cancel()
                server.stop(0, 0)
            }
        }

        val notice = AppNotice("Film", "Starts soon on Cinema", Routes.LiveTv, Instant.fromEpochSeconds(0))

        test("a reminder on a TV has the focus and closes by itself") {
            var opened = 0
            val message = mutableStateOf<AppMessage?>(null)
            val reminder = AppMessage(
                notice = notice,
                onShown = { message.value = null },
                onOpen = { opened++ },
                openLabel = "Watch",
                onDismiss = { message.value = null },
            )
            ScreenFixture { AppMessageDialog(message.value) }.use { screen ->
                message.value = reminder
                screen.advance(1.seconds)
                screen.names shouldContain "Film"
                screen.press(Key.DirectionCenter)
                opened shouldBe 1
                screen.advance(31.seconds)
                screen.names shouldNotContain "Film"
            }
        }

        test("a reminder elsewhere can be dismissed") {
            var dismissed = 0
            val message = AppMessage(notice, openLabel = "Watch", onDismiss = { dismissed++ })
            ScreenFixture(isTelevision = false) { AppMessageBar(message, isTelevision = false) }.use { screen ->
                screen.names shouldContain "Watch"
                screen.click("Dismiss")
                dismissed shouldBe 1
            }
        }
    })
