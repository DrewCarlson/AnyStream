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
package anystream.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.minutes

class WebsocketAuthorizationTest :
    FunSpec({
        test("a session is seen while its socket is open") {
            runTest {
                val seen = mutableListOf<String>()
                val authorization = WebsocketAuthorization().apply { markSeen { seen += it } }

                val socket = backgroundScope.launch { authorization.keepSeen("token") }
                testScheduler.advanceTimeBy(1.minutes)
                seen shouldBe listOf("token")
                testScheduler.advanceTimeBy(12.minutes)
                seen.size shouldBe 3

                socket.cancel()
                testScheduler.advanceTimeBy(12.minutes)
                seen.size shouldBe 3
            }
        }
    })
