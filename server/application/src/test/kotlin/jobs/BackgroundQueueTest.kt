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
package anystream.jobs

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

class BackgroundQueueTest :
    FunSpec({
        test("what changes while it is processed is processed again, without waiting for the other workers") {
            val pending = CopyOnWriteArrayList(listOf("slow", "changed"))
            val processed = CopyOnWriteArrayList<String>()
            val canFinishSlow = CompletableDeferred<Unit>()
            val canFinishChanged = CompletableDeferred<Unit>()
            val queue = BackgroundQueue(
                name = "test",
                idOf = { item: String -> item },
                findAll = { pending.toList() },
                isEnabled = { true },
                isPending = { it in pending },
            ).apply { minListInterval = 0.seconds }
            coroutineScope {
                val job = launch(Dispatchers.IO) {
                    queue.run(workers = 3) {
                        queue.processNext { item ->
                            pending -= item
                            processed += item
                            when (item) {
                                "slow" -> canFinishSlow.await()
                                "changed" -> canFinishChanged.await()
                            }
                        }
                    }
                }
                eventually(5.seconds) { processed.sorted() shouldContainExactly listOf("changed", "slow") }
                pending += listOf("changed", "new")
                queue.wakeUp()
                // The third worker passes over the changed one.
                eventually(5.seconds) { processed.drop(2) shouldContainExactly listOf("new") }
                canFinishChanged.complete(Unit)
                eventually(5.seconds) { processed.drop(2) shouldContainExactly listOf("new", "changed") }
                job.cancelAndJoin()
            }
        }
    })
