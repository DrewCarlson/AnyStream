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

import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.LibraryId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicInteger

class ActivityStoreTest :
    FunSpec({
        test("subscribers share a snapshot and only affected libraries refresh") {
            val (core, _) = fakeCore { respondJson("{}") }
            val store = ActivityStore(core, NotificationsClient(core))
            val aRequests = AtomicInteger()
            val bRequests = AtomicInteger()
            val ready = Channel<CursorPager<Int, Unit>>(Channel.UNLIMITED)
            val observers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val fetchA: suspend (Unit?) -> CursorPage<Int, Unit> = { CursorPage(listOf(aRequests.incrementAndGet()), null) }
                val first = observers.launch { store.observe(listOf("a"), LibraryId("a"), fetchA) { ready.trySend(it) } }
                val a = withTimeout(5_000) { ready.receive() }
                withTimeout(5_000) { a.state.first { it.items == listOf(1) } }
                val second = observers.launch { store.observe(listOf("a"), LibraryId("a"), fetchA) { ready.trySend(it) } }
                withTimeout(5_000) { ready.receive() } shouldBe a
                val other = observers.launch {
                    store.observe<Int, Unit>(
                        listOf("b"),
                        LibraryId("b"),
                        { CursorPage(listOf(bRequests.incrementAndGet()), null) },
                    ) { ready.trySend(it) }
                }
                val b = withTimeout(5_000) { ready.receive() }
                withTimeout(5_000) { b.state.first { it.items == listOf(1) } }
                store.invalidate(LibraryId("a"))
                aRequests.get() shouldBe 2
                bRequests.get() shouldBe 1
                first.cancelAndJoin()
                store.invalidate(LibraryId("a"))
                aRequests.get() shouldBe 3
                second.cancelAndJoin()
                other.cancelAndJoin()
                store.invalidate()
                aRequests.get() shouldBe 3
                bRequests.get() shouldBe 1
            } finally {
                observers.cancel()
                core.http.close()
                core.scope.cancel()
            }
        }
    })
