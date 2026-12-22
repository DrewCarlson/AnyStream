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
package anystream.client

import anystream.client.api.InMemoryDataStore
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class SessionManagerTest :
    FunSpec({
        val first = UserPublic(UserId("first"), "first", "First")
        val second = UserPublic(UserId("second"), "second", "Second")
        val viewer = setOf(Permission.ViewCollection)

        fun SessionManager.stored() = Triple(fetchToken(), fetchUser(), fetchPermissions())

        test("a session of an older version is taken over") {
            val store = InMemoryDataStore()
            store.write("SESSION_TOKEN", "token")
            store.write("USER_KEY", """{"id":"first","username":"first","displayName":"First"}""")
            store.write("PERMISSIONS_KEY", """[{"type":"anystream.models.Permission.ViewCollection"}]""")

            repeat(2) { SessionManager(store).stored() shouldBe Triple("token", first, viewer) }
            store.read("SESSION_TOKEN") shouldBe null

            SessionManager(store).clear()
            SessionManager(store).stored() shouldBe Triple(null, null, null)
        }

        test("a stored value that can't be read is no session") {
            val store = InMemoryDataStore().apply { write("SESSION", "{") }
            SessionManager(store).stored() shouldBe Triple(null, null, null)
        }

        test("a session that was never finished doesn't keep the user from signing in") {
            val store = InMemoryDataStore()
            SessionManager(store).writeToken("token")
            SessionManager(store).stored() shouldBe Triple(null, null, null)
        }

        test("another user replaces the token, user and permissions in one step") {
            val store = InMemoryDataStore()
            val session = SessionManager(store).apply { replace("first", first, setOf(Permission.Global)) }
            val seen = mutableListOf<Triple<String?, UserPublic?, Set<Permission>?>>()
            runBlocking {
                val jobs = listOf(session.tokenFlow, session.userFlow, session.permissionsFlow).map { flow ->
                    launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { flow.collect { seen += session.stored() } }
                }
                session.replace("second", second, viewer)
                jobs.forEach { it.cancelAndJoin() }
            }

            seen.distinct() shouldBe listOf(Triple("first", first, setOf(Permission.Global)), Triple("second", second, viewer))
            SessionManager(store).stored() shouldBe Triple("second", second, viewer)
        }

        test("the session of another tab is used instead of ending it") {
            val store = InMemoryDataStore()
            val session = SessionManager(store).apply { replace("first", first, viewer) }
            val otherTab = SessionManager(store)
            otherTab.replace("second", second, viewer)

            session.expire("first")
            session.stored() shouldBe Triple("second", second, viewer)
            session.expire("first")
            session.fetchToken() shouldBe "second"

            otherTab.clear()
            session.reload()
            session.userFlow.first() shouldBe null
        }

        test("another tab doesn't end the session while it is replaced, but signs out when that failed") {
            listOf(true, false).forEach { isReplaced ->
                val store = InMemoryDataStore()
                val session = SessionManager(store).apply { replace("first", first, viewer) }
                val otherTab = SessionManager(store)
                session.replacing {
                    otherTab.expire("first")
                    otherTab.fetchToken() shouldBe "first"
                    session.reload()
                    session.fetchToken() shouldBe "first"
                    if (isReplaced) session.replace("second", second, viewer)
                }
                otherTab.reload()
                otherTab.fetchToken() shouldBe if (isReplaced) "second" else null
                SessionManager(store).fetchToken() shouldBe otherTab.fetchToken()
            }
        }

        test("a replacement that was never finished doesn't keep a session that has ended") {
            val store = InMemoryDataStore()
            val session = SessionManager(store).apply { replace("first", first, viewer) }
            store.write("REPLACING_SINCE", "${(Clock.System.now() - 2.minutes).toEpochMilliseconds()}")
            session.expire("first")
            session.fetchToken() shouldBe null
        }

        test("what is stored is the last session when several threads change it") {
            repeat(200) {
                val store = InMemoryDataStore()
                val session = SessionManager(store).apply { replace("first", first, viewer) }
                listOf(
                    { session.replace("second", second, viewer) },
                    { session.replaceToken("first", "late") },
                    { session.updateUser(UserPublic(first.id, "first", "Renamed")) },
                ).map { thread(block = it) }.forEach { it.join() }

                session.stored() shouldBe Triple("second", second, viewer)
                SessionManager(store).stored() shouldBe session.stored()
            }
        }
    })
