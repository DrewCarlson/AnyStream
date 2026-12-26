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
package anystream.metadata.providers.wire

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.ranges.shouldBeIn
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import wire.client.WireApiClient
import java.io.IOException
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Always the smallest number, so that nothing is added to the delays. */
private object NoRandom : Random() {
    override fun nextBits(bitCount: Int): Int = 0
}

class WireWaitsTest :
    FunSpec({
        var now = Instant.fromEpochSeconds(1_800_000_000)
        var status = HttpStatusCode.OK
        var retryAfter: String? = null
        var requests = 0
        val wire = WireApiClient(
            HttpClient(
                MockEngine {
                    requests++
                    val headers = retryAfter?.let { headersOf(HttpHeaders.RetryAfter, it) } ?: headersOf()
                    respond("{}", status, headers)
                },
            ) {
                expectSuccess = true
                defaultRequest { url("http://wire.test/") }
            },
        )

        beforeTest {
            status = HttpStatusCode.OK
            retryAfter = null
            requests = 0
        }

        fun createWaits(random: Random = NoRandom) = WireWaits(random) { now }

        /** Asks as soon as it is allowed and returns how long the next question has to wait. */
        suspend fun WireWaits.delayAfter(
            key: String = "movie/1",
            question: suspend () -> Unit = { wire.getMovie(1) },
        ): Duration {
            val e = shouldThrow<WireWaitingException> { ask(key, question = question) }
            return (e.retryAt - now).also { now = e.retryAt }
        }

        test("the time that Wire asks for is respected, otherwise the delays grow to a maximum") {
            status = HttpStatusCode.Accepted
            retryAfter = "20"
            val waits = createWaits()
            List(4) { waits.delayAfter() } shouldBe listOf(20.seconds, 20.seconds, 20.seconds, 40.seconds)
            retryAfter = "600"
            waits.delayAfter() shouldBe 10.minutes

            val failing = createWaits()
            val delays = List(9) { failing.delayAfter { throw IOException("No connection") } }
            delays shouldBe listOf(5, 10, 20, 40, 80, 160, 300, 300, 300).map { it.seconds }
        }

        test("a date is a time to wait for as well, and nobody waits for weeks") {
            status = HttpStatusCode.ServiceUnavailable
            retryAfter = "Fri, 15 Jan 2027 09:00:00 GMT"
            now = Instant.parse("2027-01-15T08:00:00Z")
            createWaits().delayAfter() shouldBe 1.hours
            retryAfter = "99999999"
            createWaits().delayAfter() shouldBe 1.days
            retryAfter = "soon"
            createWaits().delayAfter() shouldBe 5.seconds
        }

        test("not everything is asked for at the same time, but nothing too early") {
            repeat(50) { seed ->
                createWaits(Random(seed)).delayAfter { throw IOException("No connection") } shouldBeIn 5.seconds..6.seconds
            }
        }

        test("nothing else waits for what titles can do without") {
            val waits = createWaits()
            repeat(10) { number ->
                shouldThrow<WireWaitingException> {
                    waits.ask("orders/$number", isOptional = true) { throw IOException("No connection") }
                }
            }
            waits.ask("show/1") { "Show" } shouldBe "Show"
        }

        test("files of one title send one request, also when they ask together") {
            coroutineScope {
                val waits = createWaits()
                var asked = 0
                val answers = List(200) {
                    async {
                        runCatching {
                            waits.ask("show/1") {
                                asked++
                                delay(10)
                                throw IOException("No connection")
                            }
                        }.exceptionOrNull() is WireWaitingException
                    }
                }.awaitAll()
                answers.all { it } shouldBe true
                asked shouldBe 1
                now += 5.seconds
                waits.ask("show/1") { "Show" } shouldBe "Show"
            }
        }

        test("other titles aren't delayed by one that is still loading") {
            status = HttpStatusCode.Accepted
            val waits = createWaits()
            waits.ask("show/2") { "Before" } shouldBe "Before"
            shouldThrow<WireWaitingException> { waits.ask("movie/1") { wire.getMovie(1) } }.isLoading shouldBe true
            waits.ask("show/2") { "After" } shouldBe "After"
        }

        test("nobody asks for anything while Wire can't take more requests, but users don't wait") {
            status = HttpStatusCode.TooManyRequests
            retryAfter = "30"
            val waits = createWaits()
            shouldThrow<WireWaitingException> { waits.ask("movie/1") { wire.getMovie(1) } }.isLoading shouldBe false
            repeat(300) { shouldThrow<WireWaitingException> { waits.ask("movie/$it") { wire.getMovie(it) } } }
            requests shouldBe 1

            waits.ask("movies?Dune", ignoresPause = true) { "Dune" } shouldBe "Dune"
            // It works again.
            waits.ask("movie/2") { "Movie" } shouldBe "Movie"
        }

        test("a failing title only stops the others when all of them fail") {
            status = HttpStatusCode.BadGateway
            val waits = createWaits()
            repeat(100) { runCatching { waits.ask("movie/$it") { wire.getMovie(it) } } }
            requests shouldBeLessThanOrEqualTo 5
            now += 1.minutes
            waits.ask("movie/200") { "Movie" } shouldBe "Movie"
            runCatching { waits.ask("movie/201") { wire.getMovie(201) } }
            waits.ask("movie/202") { "Movie" } shouldBe "Movie"
        }

        test("real errors aren't waited for") {
            val waits = createWaits()
            for (error in listOf(HttpStatusCode.NotFound, HttpStatusCode.BadRequest)) {
                status = error
                repeat(2) { shouldThrow<ResponseException> { waits.ask("movie/1") { wire.getMovie(1) } } }
            }
            requests shouldBe 4
            shouldThrow<IllegalArgumentException> { waits.ask("movie/1") { throw IllegalArgumentException("Not JSON") } }
        }
    })
