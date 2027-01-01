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
package anystream.client.api

import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.api.ChannelDefinition
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvGuide
import anystream.models.api.TvPlayback
import anystream.models.api.TvPreference
import anystream.models.api.TvRow
import anystream.models.api.TvTune
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val START = 1_800_000_000_000
private val HOUR = 1.hours.inWholeMilliseconds

private fun airing(
    number: Int,
    title: String = "Program $number",
) = TvAiring("$number", "one", START + number * HOUR, START + (number + 1) * HOUR, title)

/** Time only passes while something waits for it. This device is a day behind the server. */
@OptIn(ExperimentalCoroutinesApi::class)
private class Server(
    private val scope: TestScope,
) {
    val now: Long get() = START + scope.currentTime + sleptTime
    var sleptTime = 0L
    val tuned = CopyOnWriteArrayList<TvTune>()

    /** Answers instead of the schedule, which has one program every hour. */
    var failure: HttpStatusCode? = null
    var breaks = emptySet<Int>()
    var guides = emptyList<TvGuide>()

    val api: LiveTvApiClient

    init {
        val clock = object : Clock {
            override fun now() = Instant.fromEpochMilliseconds(now) - 24.hours
        }
        val (core) = fakeCore { request ->
            val path = request.url.encodedPath
            val failure = failure
            when {
                path.endsWith("/guide") -> {
                    val page = request.url.parameters["page"]?.toInt() ?: 0
                    respondJson(json.encodeToString(guides[page]))
                }

                failure != null -> {
                    respondJson("The reason", failure)
                }

                path.endsWith("/tune") -> {
                    val tune = json.decodeFromString<TvTune>(request.body.toByteArray().decodeToString())
                    tuned += tune
                    respondJson(json.encodeToString(playback(tune)))
                }

                else -> {
                    respondJson("", HttpStatusCode.NotFound)
                }
            }
        }
        api = LiveTvApiClient(core, clock)
    }

    private fun playback(tune: TvTune): TvPlayback {
        val at = tune.at ?: now
        val number = ((at - START) / HOUR).toInt()
        val channel = TvChannel(tune.channelId, "Channel ${tune.channelId}")
        if (number !in breaks) return TvPlayback(channel, airing(number), now, at - airing(number).start, MediaLinkId("$number"))
        val next = generateSequence(number + 1) { it + 1 }.first { it !in breaks }
        return TvPlayback(channel, airing(number, "Off air"), now, at - airing(number).start, next = airing(next))
    }
}

private fun row(
    id: String,
    actions: Set<String> = setOf("watch"),
    isHidden: Boolean = false,
) = TvRow(TvChannel(id, id, actions = actions), preference = TvPreference(hidden = isHidden))

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvApiClientTest :
    FunSpec({
        fun withServer(block: suspend TestScope.(Server) -> Unit) = runTest { block(Server(this)) }

        fun List<ChannelStep>.played() = (last() as ChannelStep.Play).playback

        test("the next program starts when the time of the current one is over") {
            withServer { server ->
                val current = server.api.tune("one")
                server.api.now() shouldBe server.now
                val steps = server.api.follow(current, staysBehind = false).toList()
                steps.first() shouldBe ChannelStep.Wait(1.hours, null)
                steps.played().airing.title shouldBe "Program 1"
                currentTime shouldBe HOUR
                server.tuned.last() shouldBe TvTune("one")
            }
        }

        test("breaks are waited for, with what can be watched afterwards") {
            withServer { server ->
                server.breaks = setOf(1, 2)
                val steps = server.api.follow(server.api.tune("one"), staysBehind = true).toList()
                steps.dropLast(1) shouldContainExactly listOf(
                    ChannelStep.Wait(1.hours, null),
                    ChannelStep.Wait(1.hours, airing(3)),
                    ChannelStep.Wait(1.hours, airing(3)),
                )
                steps.played().airing.title shouldBe "Program 3"
                server.tuned.size shouldBe 4
            }
        }

        test("slow starts and longer files aren't kept, but whoever is behind on purpose stays behind") {
            withServer { server ->
                val current = server.api.tune("one")
                testScheduler.advanceTimeBy(HOUR + 100_000)

                suspend fun next(staysBehind: Boolean) =
                    server.api
                        .follow(current, staysBehind)
                        .toList()
                        .played()
                next(staysBehind = false).position shouldBe 100_000
                testScheduler.advanceTimeBy(HOUR)
                next(staysBehind = true).run {
                    airing.title shouldBe "Program 1"
                    position shouldBe 0
                }
                // The server has forgotten what was on before.
                testScheduler.advanceTimeBy(30 * HOUR)
                next(staysBehind = true).airing.title shouldBe "Program 32"
            }
        }

        test("a device that has slept while it waited goes on with what is live") {
            withServer { server ->
                val current = server.api.tune("one")
                val steps = server.api
                    .follow(current, staysBehind = true)
                    .onEach { if (it is ChannelStep.Wait) server.sleptTime = HOUR + HOUR / 2 }
                    .toList()
                steps.played().run {
                    airing.title shouldBe "Program 1"
                    position shouldBe HOUR / 2
                }
                (currentTime <= 5_000) shouldBe true
            }
        }

        test("only a position that is clearly earlier is behind what is live") {
            withServer { server ->
                val playback = server.api.tune("one")
                playback.isBehindLive() shouldBe false
                playback.isBehindLive(now = START + 3_000) shouldBe false
                playback.isBehindLive(now = START + 20_000) shouldBe true
                playback.isBehindLive(now = START + 20_000, tolerance = MAX_SLOW_START) shouldBe false
                playback.isBehindLive(20.minutes, START + 20 * 60_000) shouldBe false
            }
        }

        test("a server that doesn't answer is asked again, and the channel only ends after a long time") {
            withServer { server ->
                val current = server.api.tune("one")
                server.failure = HttpStatusCode.ServiceUnavailable
                val steps = server.api.live("one")
                steps.first() shouldBe ChannelStep.Reconnect
                val start = currentTime
                steps.toList().last() shouldBe ChannelStep.Closed
                (currentTime - start >= 10.minutes.inWholeMilliseconds) shouldBe true

                var count = 0
                server.api
                    .live("one")
                    .onEach { if (++count == 3) server.failure = null }
                    .toList()
                    .played()
                    .channel.id shouldBe current.channel.id
            }
        }

        test("a channel that is gone ends at once") {
            withServer { server ->
                listOf(HttpStatusCode.NotFound, HttpStatusCode.Forbidden).forEach {
                    server.failure = it
                    server.api.live("one").toList() shouldBe listOf(ChannelStep.Closed)
                }
                currentTime shouldBe 0
            }
        }

        test("after a break that was tuned to, its end is waited for") {
            withServer { server ->
                server.breaks = setOf(0)
                val waiting = server.api.tune("one")
                waiting.isPlayable shouldBe false
                val steps = server.api.awaitProgram(waiting).toList()
                steps.first() shouldBe ChannelStep.Wait(1.hours, airing(1))
                steps.played().airing.title shouldBe "Program 1"
            }
        }

        test("several steps go through all pages, without channels that can't be watched") {
            withServer { server ->
                server.guides = listOf(
                    TvGuide(START, listOf(row("one"), row("hidden", isHidden = true), row("two")), nextPage = 1),
                    TvGuide(START, listOf(row("blocked", actions = emptySet()), row("three"))),
                )
                server.api
                    .adjacent("one", 2)
                    ?.channel
                    ?.id shouldBe "three"
                server.api
                    .adjacent("one", -1)
                    ?.channel
                    ?.id shouldBe "three"
                server.api
                    .adjacent("two", 2)
                    ?.channel
                    ?.id shouldBe "one"
                server.api.adjacent("unknown", 1) shouldBe null
                server.guides = listOf(TvGuide(START, listOf(row("one"))))
                server.api.adjacent("one", 1) shouldBe null
            }
        }

        test("a refused channel tells the reason") {
            withServer { server ->
                server.failure = HttpStatusCode.UnprocessableEntity
                shouldThrow<ChannelRefusedException> { server.api.save(ChannelDefinition(name = "Cinema")) }.message shouldBe "The reason"
            }
        }
    })
