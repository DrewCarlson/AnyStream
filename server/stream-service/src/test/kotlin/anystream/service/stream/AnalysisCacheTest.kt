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

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.io.IOException

class AnalysisCacheTest :
    FunSpec({
        test("callers that need the same at once share one run") {
            val cache = AnalysisCache<String, Int>(maxSize = 2)
            val result = CompletableDeferred<Int>()
            var runs = 0
            coroutineScope {
                val callers = List(3) {
                    async(start = CoroutineStart.UNDISPATCHED) {
                        cache.find("a") {
                            runs += 1
                            result.await()
                        }
                    }
                }
                // Another one doesn't have to wait.
                cache.find("b") { 2 } shouldBe 2
                result.complete(1)
                callers.awaitAll() shouldBe listOf(1, 1, 1)
            }
            runs shouldBe 1
        }

        test("the others go on when the caller that runs it is cancelled") {
            val cache = AnalysisCache<String, Int>(maxSize = 2)
            coroutineScope {
                val first = launch(start = CoroutineStart.UNDISPATCHED) { cache.find("a") { awaitCancellation() } }
                val second = async(start = CoroutineStart.UNDISPATCHED) { cache.find("a") { 1 } }
                yield()
                second.isCompleted shouldBe false
                first.cancelAndJoin()
                second.await() shouldBe 1
            }
        }

        test("failures and unusable results are not remembered") {
            val cache = AnalysisCache<String, Int>(maxSize = 2) { it > 0 }
            shouldThrow<IOException> { cache.find("a") { throw IOException("The disk is gone") } }
            cache.find("a") { 0 } shouldBe 0
            cache.find("a") { 1 } shouldBe 1
            cache.find("a") { 2 } shouldBe 1
            cache.find(null) { 3 } shouldBe 3
            cache.find(null) { 4 } shouldBe 4
        }

        test("what wasn't used for longest is forgotten") {
            val cache = AnalysisCache<String, Int>(maxSize = 2)
            cache.find("a") { 1 }
            cache.find("b") { 1 }
            cache.find("a") { 2 } shouldBe 1
            cache.find("c") { 1 }
            cache.find("a") { 2 } shouldBe 1
            cache.find("b") { 2 } shouldBe 2
        }
    })
