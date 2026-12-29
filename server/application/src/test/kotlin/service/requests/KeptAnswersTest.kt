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
package anystream.service.requests

import anystream.models.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class KeptAnswersTest :
    FunSpec({
        var now = Instant.parse("2026-12-28T12:00:00Z")
        val clock = object : Clock {
            override fun now() = now
        }

        test("an answer is kept for a while") {
            val answers = KeptAnswers<String, Int>(maxSize = 2, 10.minutes, clock)
            var asked = 0
            answers.find("a") { ++asked } shouldBe 1
            now += 9.minutes
            ("a" in answers) shouldBe true
            answers.find("a") { ++asked } shouldBe 1
            now += 1.minutes
            ("a" in answers) shouldBe false
            answers.find("a") { ++asked } shouldBe 2
            // The clock was wrong before.
            now -= 1.minutes
            answers.find("a") { ++asked } shouldBe 3
        }

        test("the one that nobody has asked for the longest is forgotten first") {
            val answers = KeptAnswers<String, String>(maxSize = 2, 10.minutes, clock)
            listOf("a", "b", "a", "c").forEach { key -> answers.find(key) { key } }
            listOf("a", "b", "c").filter { it in answers } shouldBe listOf("a", "c")
        }

        test("several who ask at once share an answer, and an error isn't kept") {
            val answers = KeptAnswers<String, Int>(maxSize = 2, 10.minutes, clock)
            var asked = 0
            coroutineScope {
                (1..5)
                    .map {
                        async {
                            answers.find("a") {
                                delay(20.milliseconds)
                                ++asked
                            }
                        }
                    }.awaitAll()
                    .distinct() shouldBe listOf(1)
            }
            shouldThrow<IllegalStateException> { answers.find("b") { error("Not now") } }
            answers.find("b") { 7 } shouldBe 7
        }

        test("each user has a limit") {
            val limit = UserLimit(count = 2, 1.minutes, clock)
            val anna = UserId("anna")
            limit.take(anna) shouldBe true
            now += 30.seconds
            limit.take(anna) shouldBe true
            limit.take(anna) shouldBe false
            limit.take(UserId("ben")) shouldBe true
            now += 30.seconds
            limit.take(anna) shouldBe true
            limit.take(anna) shouldBe false
        }
    })
