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

import anystream.client.AnyStreamClientException
import anystream.client.SessionManager
import anystream.client.json
import anystream.models.LibraryId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Notification
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

private const val PATH = "/api/list"
private val alice = UserPublic(UserId("alice"), "alice", "Alice")
private val bob = UserPublic(UserId("bob"), "bob", "Bob")

private class CacheFixture(
    val store: InMemoryDataStore = InMemoryDataStore(),
    user: UserPublic? = alice,
) {
    val time = TestTimeSource()
    val count = AtomicInteger()

    @Volatile
    var answer: MockRequestHandler = { respondList("a") }

    private val engine = MockEngine { request ->
        if (request.method == HttpMethod.Get) count.incrementAndGet()
        answer(request)
    }
    val core = AnyStreamApiCore(
        serverUrl = "https://test.local",
        httpClient = HttpClient(engine) { install(WebSockets) },
        sessionManager = SessionManager(store).apply { signIn(user) },
    )
    val cache = RequestCache(core, store, time)
    val request = cache.request<List<String>>(PATH, isStored = true)

    fun switchTo(user: UserPublic?) = core.sessionManager.signIn(user)
}

private fun SessionManager.signIn(user: UserPublic?) = if (user == null) clear() else replace("token-${user.id}", user, emptySet())

private fun MockRequestHandleScope.respondList(vararg items: String) = respondJson(json.encodeToString(items.toList()))

class RequestCacheTest :
    FunSpec({
        test("an answer is used again until it is old") {
            with(CacheFixture()) {
                request.value.shouldBeNull()
                request.get() shouldBe listOf("a")
                answer = { respondList("b") }
                request.get() shouldBe listOf("a")
                count.get() shouldBe 1

                time += 1.minutes
                request.value shouldBe listOf("a")
                request.get() shouldBe listOf("b")
                count.get() shouldBe 2
            }
        }

        test("the same request is shared by all screens and only sent once at a time") {
            with(CacheFixture()) {
                val isReady = CompletableDeferred<Unit>()
                answer = {
                    isReady.await()
                    respondList("a")
                }
                coroutineScope {
                    val answers = List(5) { async { cache.request<List<String>>(PATH).get() } }
                    eventually(5.seconds) { count.get() shouldBe 1 }
                    isReady.complete(Unit)
                    answers.forEach { it.await() shouldBe listOf("a") }
                }
                count.get() shouldBe 1
            }
        }

        test("an unchanged answer isn't sent again and changes nothing") {
            with(CacheFixture()) {
                answer = { request ->
                    if (request.headers[HttpHeaders.IfNoneMatch] == "\"1\"") {
                        respond("", HttpStatusCode.NotModified)
                    } else {
                        respond("[\"a\"]", headers = headersOf("Content-Type" to listOf("application/json"), "ETag" to listOf("\"1\"")))
                    }
                }
                val first = request.get()
                request.refresh() shouldBeSameInstanceAs first
                count.get() shouldBe 2
                // An older server sends the same again.
                answer = { respondList("a") }
                request.refresh() shouldBeSameInstanceAs first
            }
        }

        test("those who watch it only see what is different") {
            with(CacheFixture()) {
                val seen = CopyOnWriteArrayList<List<String>?>()
                coroutineScope {
                    val watching = launch { request.updates.collect { seen += it } }
                    eventually(5.seconds) { seen.lastOrNull() shouldBe listOf("a") }
                    request.invalidate()
                    eventually(5.seconds) { count.get() shouldBe 2 }
                    answer = { respondList("b") }
                    cache.invalidate("/api/li")
                    eventually(5.seconds) { seen.last() shouldBe listOf("b") }
                    watching.cancel()
                }
                seen.filterNotNull() shouldContainExactly listOf(listOf("a"), listOf("b"))
            }
        }

        test("a change of the user or the server is asked for at once") {
            with(CacheFixture()) {
                val filters = cache.request<List<String>>("/api/library/movies/filters")
                val others = cache.request<List<String>>("/api/library/shows/filters")
                val playlists = cache.request<List<String>>("/api/playlists")
                val all = listOf(filters, others, playlists)

                suspend fun countRequests(): Int {
                    count.set(0)
                    all.forEach { it.get() }
                    return count.get()
                }
                countRequests() shouldBe 3
                countRequests() shouldBe 0
                shouldThrow<IllegalStateException> { cache.changing("/api/playlists") { error("The answer was lost") } }
                countRequests() shouldBe 1

                val notifications = MutableSharedFlow<Notification>()
                cache.follow(notifications)
                notifications.subscriptionCount.first { it > 0 }
                notifications.emit(Notification.MediaChanged(LibraryId("movies")))
                // Emitting waits until the one before was handled.
                notifications.emit(Notification.MediaChanged(LibraryId("unknown")))
                countRequests() shouldBe 1
                notifications.emit(Notification.ResyncRequired)
                notifications.emit(Notification.MediaChanged(LibraryId("unknown")))
                countRequests() shouldBe 3
            }
        }

        test("the last answer is kept when the server can't be reached, but not when it is hidden") {
            with(CacheFixture()) {
                request.get()
                answer = { respondJson("", HttpStatusCode.InternalServerError) }
                shouldThrow<AnyStreamClientException> { request.refresh() }
                request.value shouldBe listOf("a")

                answer = { respondJson("", HttpStatusCode.Forbidden) }
                shouldThrow<AnyStreamClientException> { request.refresh() }
                request.value.shouldBeNull()
                CacheFixture(store).request.value.shouldBeNull()
            }
        }

        test("nobody sees the answers for somebody else") {
            with(CacheFixture()) {
                request.get()
                switchTo(bob)
                request.value.shouldBeNull()
                answer = { respondList("bob") }
                request.get() shouldBe listOf("bob")
                switchTo(alice)
                request.value.shouldBeNull()
                request.get()
                switchTo(null)
                request.value.shouldBeNull()
                eventually(5.seconds) { store.read("CACHED:$PATH").shouldBeNull() }
            }
        }

        test("nothing of another server is shown") {
            with(CacheFixture()) {
                request.get()
                core.verifyAndSetServerUrl("https://other.local")
                request.value.shouldBeNull()
            }
        }

        test("a late answer for the user before is dropped") {
            with(CacheFixture()) {
                val isAsked = CompletableDeferred<Unit>()
                val isReady = CompletableDeferred<Unit>()
                answer = {
                    isAsked.complete(Unit)
                    isReady.await()
                    respondList("alice")
                }
                coroutineScope {
                    val late = async { request.get() }
                    isAsked.await()
                    switchTo(bob)
                    isReady.complete(Unit)
                    late.await()
                }
                request.value.shouldBeNull()
                CacheFixture(store, bob).request.value.shouldBeNull()
            }
        }

        test("an answer from before a change doesn't replace a newer one") {
            with(CacheFixture()) {
                val isAsked = CompletableDeferred<Unit>()
                val isReady = CompletableDeferred<Unit>()
                answer = {
                    isAsked.complete(Unit)
                    isReady.await()
                    respondList("old")
                }
                coroutineScope {
                    val late = async { request.get() }
                    isAsked.await()
                    request.invalidate()
                    answer = { respondList("new") }
                    request.get() shouldBe listOf("new")
                    isReady.complete(Unit)
                    late.await()
                }
                request.value shouldBe listOf("new")
            }
        }

        test("a stored answer is shown after a restart until there is a new one") {
            val store = InMemoryDataStore()
            CacheFixture(store).request.get()
            with(CacheFixture(store)) {
                request.value shouldBe listOf("a")
                cache.request<List<String>>("/api/other").value.shouldBeNull()
                answer = { respondList("b") }
                request.get() shouldBe listOf("b")
            }
            CacheFixture(store, bob).request.value.shouldBeNull()
        }
    })
