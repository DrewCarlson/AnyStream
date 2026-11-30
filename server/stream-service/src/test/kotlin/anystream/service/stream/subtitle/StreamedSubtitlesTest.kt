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
package anystream.service.stream.subtitle

import anystream.models.SubtitleCue
import anystream.models.SubtitleCues
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class StreamedSubtitlesTest :
    FunSpec({
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        afterSpec { scope.cancel() }

        val cues = listOf(SubtitleCue(5.seconds, 13.seconds, "long"), SubtitleCue(12.seconds, 14.seconds, "short"))

        class Reader(
            val isComplete: Boolean,
        ) {
            val subtitles = StreamedSubtitles(scope)
            val loads = mutableListOf<Pair<String, Duration>>()

            suspend fun read(
                start: Duration,
                trackId: String = "a",
            ) = subtitles
                .getSegment(trackId, start, start + 6.seconds) {
                    loads += trackId to start
                    delay(10.milliseconds)
                    SubtitleCues(cues, isComplete)
                }.map(SubtitleCue::text)
        }

        test("a cue is in all segments that show it") {
            Reader(isComplete = true).run {
                read(0.seconds) shouldBe listOf("long")
                read(6.seconds) shouldBe listOf("long")
                read(12.seconds) shouldBe listOf("long", "short")
                read(13.seconds) shouldBe listOf("short")
                read(14.seconds) shouldBe emptyList()
                loads.size shouldBe 1
                read(0.seconds, "b") shouldBe listOf("long")
                loads.size shouldBe 2
            }
        }

        test("an incomplete part is only used for the segments after it") {
            Reader(isComplete = false).run {
                coroutineScope { listOf(60, 66, 72, 78, 84).map { async { read(it.seconds) } }.awaitAll() }
                loads shouldBe listOf("a" to 60.seconds)
                read(90.seconds)
                read(60.seconds)
                loads shouldBe listOf("a" to 60.seconds, "a" to 90.seconds, "a" to 60.seconds)
            }
        }

        test("a position doesn't wait for those that the player has left") {
            val subtitles = StreamedSubtitles(scope)
            val isBlocked = CompletableDeferred<SubtitleCues>()
            coroutineScope {
                val started = Channel<Unit>(Channel.UNLIMITED)
                val left = listOf(600, 1200, 1800, 2400).map {
                    async {
                        subtitles.getSegment("a", it.seconds, (it + 6).seconds) {
                            started.send(Unit)
                            isBlocked.await()
                        }
                    }.also { withTimeout(5.seconds) { started.receive() } }
                }
                withTimeout(5.seconds) {
                    subtitles.getSegment("a", 0.seconds, 6.seconds) { SubtitleCues(cues, isComplete = false) } shouldBe cues.take(1)
                    // Only the newest continue, others aren't needed anymore.
                    left.take(2).awaitAll() shouldBe listOf(emptyList(), emptyList())
                }
                left.drop(2).none { it.isCompleted } shouldBe true
                isBlocked.complete(SubtitleCues(cues + SubtitleCue(1800.seconds, 1801.seconds, "later")))
                left[2].await().map(SubtitleCue::text) shouldBe listOf("later")
            }
        }

        test("a position that is needed again isn't one of those that the player has left") {
            val subtitles = StreamedSubtitles(scope)
            val isBlocked = CompletableDeferred<SubtitleCues>()
            coroutineScope {
                fun request(position: Int) =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        subtitles.getSegment("a", position.seconds, (position + 6).seconds) { isBlocked.await() }
                    }
                listOf(600, 1200, 1800).forEach(::request)
                val current = request(624)
                val next = request(630)
                isBlocked.complete(SubtitleCues(listOf(SubtitleCue(625.seconds, 631.seconds, "needed")), isComplete = false))
                listOf(current, next).awaitAll().map { it.map(SubtitleCue::text) } shouldBe listOf(listOf("needed"), listOf("needed"))
            }
        }

        test("a request that is cancelled doesn't end the load that others wait for") {
            val subtitles = StreamedSubtitles(scope)
            val result = CompletableDeferred<SubtitleCues>()
            val started = CompletableDeferred<Unit>()
            coroutineScope {
                val first = async {
                    subtitles.getSegment("a", 0.seconds, 6.seconds) {
                        started.complete(Unit)
                        result.await()
                    }
                }
                started.await()
                val second = async(start = CoroutineStart.UNDISPATCHED) {
                    subtitles.getSegment("a", 6.seconds, 12.seconds) { error("Loaded again") }
                }
                first.cancelAndJoin()
                result.complete(SubtitleCues(cues, isComplete = false))
                second.await() shouldBe cues.take(1)
            }
        }

        test("a failure isn't kept") {
            val subtitles = StreamedSubtitles(scope)
            shouldThrow<IOException> { subtitles.getSegment("a", 0.seconds, 6.seconds) { throw IOException() } }
            subtitles.getSegment("a", 0.seconds, 6.seconds) { SubtitleCues(cues) } shouldBe cues.take(1)
        }
    })
