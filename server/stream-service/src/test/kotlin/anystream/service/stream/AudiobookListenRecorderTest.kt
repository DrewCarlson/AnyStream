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
package anystream.service.stream

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class AudiobookListenRecorderTest :
    FunSpec({
        class Listen(
            val startedAt: Instant,
            var endedAt: Instant,
            var listened: Duration,
        )

        class Setup {
            val listens = mutableListOf<Listen>()
            var isDeleted = false
            var onInsert: suspend () -> Unit = {}
            var time = Instant.parse("2026-01-01T20:00:00Z")
            val queries = mockk<StreamServiceQueries> {
                coEvery { insertAudiobookListen(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                    listens += Listen(thirdArg(), arg(3), arg(4))
                    onInsert()
                    listens.size
                }
                coEvery { hasAudiobookListen(any()) } answers { !isDeleted }
                coEvery { updateAudiobookListen(any(), any(), any()) } answers {
                    listens[firstArg<Int>() - 1].run {
                        endedAt = secondArg()
                        listened = thirdArg()
                    }
                    !isDeleted
                }
            }
            val recorder = AudiobookListenRecorder(
                queries,
                object : Clock {
                    override fun now() = time
                },
            )

            fun state(
                file: String = "file",
                position: Duration = 10.minutes,
            ) = PlaybackState(PlaybackStateId("s"), MediaLinkId(file), MetadataId("book"), UserId("user"), position, 60.minutes, time, time)

            suspend fun play(
                listening: AudiobookListening,
                length: Duration,
            ) = repeat((length / 5.seconds).toInt()) {
                time += 5.seconds
                recorder.update(listening, state(position = listening.position + 5.seconds), "Phone", "Android")
            }
        }

        test("a listen goes on after a short break and in the next file") {
            Setup().run {
                val started = time
                val first = recorder.start(state(), null, emptyList())
                play(first, 55.seconds)
                listens.size shouldBe 0
                play(first, 5.minutes)
                time += 10.minutes
                val second = recorder.start(state("next", Duration.ZERO), null, emptyList())
                play(second, 1.minutes)
                listens.single().run {
                    startedAt shouldBe started
                    listened shouldBe 6.minutes + 55.seconds
                    endedAt shouldBe time
                }

                // A pause isn't part of it.
                val end = time
                time += 40.minutes
                recorder.update(second, state(position = second.position), "Phone", null)
                listens.single().endedAt shouldBe end
                time += 31.minutes
                play(recorder.start(state(), null, emptyList()), 2.minutes)
                listens.size shouldBe 2
            }
        }

        test("going on after a long pause of an open player is another listen") {
            Setup().run {
                val listening = recorder.start(state(), null, emptyList())
                play(listening, 2.minutes)
                time += 3.hours
                val again = time
                play(listening, 2.minutes)
                listens.map { it.listened } shouldBe listOf(2.minutes, 2.minutes)
                listens.last().startedAt shouldBe again
            }
        }

        test("what is played after the listen was removed is a new one") {
            Setup().run {
                play(recorder.start(state(), null, emptyList()), 2.minutes)
                isDeleted = true
                val next = recorder.start(state(), null, emptyList())
                isDeleted = false
                play(next, 2.minutes)
                listens.map { it.listened } shouldBe listOf(2.minutes, 2.minutes)
            }
        }

        test("a player that is closed while it is stored doesn't add the listen twice") {
            Setup().run {
                val listening = recorder.start(state(), null, emptyList())
                play(listening, 55.seconds)
                coroutineScope {
                    launch {
                        onInsert = {
                            this@launch.cancel()
                            yield()
                        }
                        play(listening, 5.seconds)
                    }
                }
                onInsert = {}
                play(listening, 1.minutes)
                listens.single().listened shouldBe 2.minutes
            }
        }

        test("two players at the same time are two listens, and what was removed stays away") {
            Setup().run {
                val first = recorder.start(state(), null, emptyList())
                val second = recorder.start(state(), null, listOf(first))
                second shouldNotBe first
                recorder.start(state(), replaced = second, inUse = listOf(first)) shouldBe second
                play(first, 1.minutes)
                isDeleted = true
                play(first, 1.minutes)
                val listened = listens.single().listened
                play(first, 1.minutes)
                listens.single().listened shouldBe listened
            }
        }
    })
