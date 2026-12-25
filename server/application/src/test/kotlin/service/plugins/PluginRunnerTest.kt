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
package anystream.service.plugins

import anystream.plugin.api.UserMessageException
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import java.util.concurrent.CountDownLatch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PluginRunnerTest :
    FunSpec({
        suspend fun use(
            timeout: Duration = 10.seconds,
            block: suspend (PluginRunner) -> Unit,
        ) = PluginRunner("org.example.test", "Test", PluginRunnerTest::class.java.classLoader, timeout).use { block(it) }

        test("whatever is thrown becomes the same exception") {
            use { runner ->
                runner.call("Nothing") { 1 } shouldBe 1
                runner.call<String?>("Nothing") { null }.shouldBeNull()
                runner.lastFailure.shouldBeNull()
                val errors = listOf(IllegalStateException("a"), NoClassDefFoundError("b"), StackOverflowError(), CancellationException("c"))
                errors.forEach { error ->
                    shouldThrow<PluginException> { runner.call<Unit>("The work") { throw error } }.isForUsers shouldBe false
                    runner.lastFailure?.message.orEmpty() shouldContain error.javaClass.simpleName
                }
                currentCoroutineContext().isActive shouldBe true
            }
        }

        test("a message for users is no failure") {
            use { runner ->
                val exception = shouldThrow<PluginException> { runner.call<Unit>("The work") { throw UserMessageException("Tomorrow") } }
                exception.message shouldBe "Tomorrow"
                exception.isForUsers shouldBe true
                runner.lastFailure.shouldBeNull()
            }
        }

        test("a plugin that blocks its threads is left alone after some calls") {
            val latch = CountDownLatch(1)
            use(timeout = 50.milliseconds) { runner ->
                repeat(TIMEOUT_LIMIT) {
                    shouldThrow<PluginException> { runner.call("The work") { latch.await() } }.message shouldContain "took longer"
                }
                var wasCalled = false
                shouldThrow<PluginException> { runner.call("The work") { wasCalled = true } }.message shouldContain "isn't responding"
                wasCalled shouldBe false
                // Long work has its own limit.
                runner.callAlways("The task", 10.seconds) { "done" } shouldBe "done"
            }
            latch.countDown()
        }

        test("a caller that is cancelled also cancels the plugin") {
            use { runner ->
                val started = CompletableDeferred<Unit>()
                val ended = CompletableDeferred<Unit>()
                coroutineScope {
                    val call = launch {
                        runner.call("The work") {
                            started.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                ended.complete(Unit)
                            }
                        }
                    }
                    started.await()
                    call.cancelAndJoin()
                }
                ended.await()
                runner.lastFailure.shouldBeNull()
            }
        }

        test("calls end when the plugin stops") {
            use { runner ->
                val started = CompletableDeferred<Unit>()
                supervisorScope {
                    val call = async {
                        runner.call("The work") {
                            started.complete(Unit)
                            awaitCancellation()
                        }
                    }
                    started.await()
                    runner.close()
                    shouldThrow<PluginException> { call.await() }.message shouldContain "stopped"
                }
                shouldThrow<PluginException> { runner.call("The work") { } }
            }
        }

        test("failed background work of a plugin is noted") {
            use { runner ->
                runner.pluginScope.launch { error("in the background") }
                eventually(5.seconds) { runner.lastFailure.shouldNotBeNull().message shouldContain "in the background" }
                runner.call("The work") { 1 } shouldBe 1
            }
        }
    })
