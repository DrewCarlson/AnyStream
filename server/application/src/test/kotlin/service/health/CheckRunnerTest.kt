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
package anystream.service.health

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CheckRunnerTest :
    FunSpec({
        test("a check that hangs is started once, doesn't hold up others and recovers") {
            val scope = CoroutineScope(Dispatchers.IO)
            val runner = CheckRunner(scope, 100.milliseconds)
            val latch = CountDownLatch(1)
            val starts = AtomicInteger()

            // Blocks its thread, like reading from a network drive that is gone.
            suspend fun check() =
                runner.run("drive") {
                    starts.incrementAndGet()
                    latch.await()
                }
            coroutineScope { List(100) { async { check() } }.awaitAll() }.filterNotNull().size shouldBe 0
            check().shouldBeNull()
            starts.get() shouldBe 1
            runner.run("other") { 1 }?.getOrNull() shouldBe 1

            latch.countDown()
            while (check() == null) Unit
            check()?.isSuccess shouldBe true
            (starts.get() > 1) shouldBe true
            scope.cancel()
        }

        test("a failed check doesn't end the others") {
            val scope = CoroutineScope(Dispatchers.IO)
            val runner = CheckRunner(scope, 5.seconds)
            runner.run("broken") { error("Broken") }?.exceptionOrNull()?.message shouldBe "Broken"
            runner.run("broken") { 2 }?.getOrNull() shouldBe 2
            scope.cancel()
        }
    })
