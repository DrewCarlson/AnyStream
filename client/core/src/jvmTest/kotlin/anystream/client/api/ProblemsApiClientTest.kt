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

import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.ProblemAnswerBody
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

private const val COUNT = "/api/problems/count"

class ProblemsApiClientTest :
    FunSpec({
        val lea = UserPublic(UserId("lea"), "lea", "Lea")
        val tom = UserPublic(UserId("tom"), "tom", "Tom")

        /** Runs [block] with the number that is shown while somebody collects it. */
        suspend fun check(
            count: suspend () -> Int?,
            block: suspend (AnyStreamApiCore, ProblemsApiClient) -> Unit,
        ) {
            val (core, engine) = fakeCore { request ->
                when {
                    request.method == HttpMethod.Put -> respondJson("")
                    request.url.encodedPath != COUNT -> respondJson("", HttpStatusCode.NotFound)
                    else -> count()?.let { respondJson("""{"open":$it}""") } ?: respondJson("", HttpStatusCode.Forbidden)
                }
            }
            core.sessionManager.writeUser(lea)
            val client = ProblemsApiClient(core)
            try {
                withTimeout(10.seconds) {
                    coroutineScope {
                        val shown = launch { client.openReports.collect {} }
                        block(core, client)
                        shown.cancel()
                    }
                }
            } finally {
                core.scope.cancel()
                engine.close()
            }
        }

        suspend fun ProblemsApiClient.answer() = answer(1, ProblemAnswerBody("Fixed", isClosed = true))

        test("the number changes with an answer and stays while the connection is lost") {
            var count: () -> Int? = { 2 }
            check({ count() }) { _, client ->
                client.openReports.first { it == 2 }
                client.openCount.value shouldBe 2
                count = { throw IOException("No connection") }
                client.answer()
                client.openReports.value shouldBe 2
                count = { 1 }
                client.answer()
                client.openReports.first { it == 1 }
                // It can be taken away.
                count = { null }
                client.answer()
                client.openReports.first { it == null }
                client.openCount.value shouldBe 0
            }
        }

        test("another user never sees the number of the one before") {
            val next = CompletableDeferred<Int>()
            var isNext = false
            check({ if (isNext) next.await() else 2 }) { core, client ->
                client.openReports.first { it == 2 }
                isNext = true
                core.sessionManager.writeUser(tom)
                client.openReports.first { it == null }.shouldBeNull()
                next.complete(5)
                client.openReports.first { it != null } shouldBe 5
            }
        }

        test("nobody asks twice at the same time") {
            var requests = 0
            check({ 2.also { requests++ } }) { _, client ->
                coroutineScope {
                    repeat(3) { async { client.openReports.first { it == 2 } } }
                }
                requests shouldBe 1
            }
        }
    })
