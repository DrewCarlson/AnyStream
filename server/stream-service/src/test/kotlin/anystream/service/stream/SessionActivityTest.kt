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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class SessionActivityTest :
    FunSpec({
        test("the bandwidth is an average, and the graph has every five seconds") {
            val time = TestTimeSource()
            val activity = SessionActivity(time)
            activity.addSent(1_000_000)
            activity.averageBandwidth().shouldBeNull()
            activity.toGraph().bandwidth.shouldBeEmpty()

            time += 10.seconds
            activity.averageBandwidth() shouldBe 800_000
            activity.toGraph().run { interval to bandwidth } shouldBe (5.seconds to listOf(1_600_000L, 0L))
            // Nothing is sent while it is paused.
            time += 40.seconds
            activity.averageBandwidth() shouldBe 0
            activity.toGraph().bandwidth.size shouldBe 10
        }

        test("only the last ten minutes are kept") {
            val time = TestTimeSource()
            val activity = SessionActivity(time)
            repeat(200) {
                activity.addSent(it.toLong() * 5)
                time += 5.seconds
            }
            val graph = activity.toGraph()
            graph.bandwidth shouldBe (80L..199L).map { it * 8 }
            graph.speed shouldBe List(120) { null }
            time += 60.minutes
            activity.toGraph().bandwidth shouldBe List(120) { 0L }
        }

        test("the speed only counts the time in which something was converted") {
            val time = TestTimeSource()
            val activity = SessionActivity(time)
            activity.addRunning(4.seconds)
            time += 5.seconds
            activity.addRunning(4.seconds)
            activity.addConverted(24.seconds)
            // Far enough ahead.
            time += 5.seconds
            time += 5.seconds
            activity.toGraph().speed shouldBe listOf(0f, 3f, null)
        }
    })
