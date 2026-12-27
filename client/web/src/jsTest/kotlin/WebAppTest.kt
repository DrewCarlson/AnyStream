/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream

import androidx.compose.runtime.Composition
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.api.AnyStreamApiCore
import anystream.client.json
import anystream.di.JsAppGraph
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AuthProviderType
import anystream.models.api.CreateSessionResponse
import dev.zacsweers.metro.createGraphFactory
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.browser.sessionStorage
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import org.w3c.fetch.Headers
import org.w3c.fetch.Response
import org.w3c.fetch.ResponseInit
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The whole app in the address bar of the browser, only the server is missing. */
class WebAppTest {
    private val root = document.createElement("div").also { it.id = "root" }
    private val originalAddress = window.location.pathname + window.location.search
    private val originalFetch = window.asDynamic().fetch
    private var composition: Composition? = null

    private val fields get() = root.all("input.as-auth-field-input").map { it as HTMLInputElement }
    private val address get() = window.location.pathname

    @BeforeTest
    fun prepare() {
        document.body!!.appendChild(root)
        localStorage.clear()
        sessionStorage.clear()
        window.asDynamic().fetch = { input: dynamic, init: dynamic -> Promise.resolve(answer(input.toString(), init?.method)) }
    }

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        window.asDynamic().fetch = originalFetch
        localStorage.clear()
        sessionStorage.clear()
        window.history.replaceState(null, "", originalAddress)
    }

    private fun answer(
        url: String,
        method: String?,
    ): Response {
        val headers = Headers().apply { append("Content-Type", "application/json") }
        val body = when {
            url.endsWith("/api/users/auth-types") -> {
                json.encodeToString<List<AuthProviderType>>(listOf(AuthProviderType.Internal))
            }

            url.endsWith("/api/users/session") && method == "POST" -> {
                headers.append(AnyStreamApiCore.SESSION_KEY, "token")
                json.encodeToString<CreateSessionResponse>(
                    CreateSessionResponse.Success(UserPublic(UserId("alice"), "alice", "Alice"), setOf(Permission.ViewCollection)),
                )
            }

            else -> {
                null
            }
        }
        return Response(body.takeIf { method != "HEAD" }, ResponseInit(status = if (body == null) 500 else 200, headers = headers))
    }

    private var restarts = 0

    private fun open(address: String): JsAppGraph {
        window.history.replaceState(null, "", address)
        return createGraphFactory<JsAppGraph.Factory>().create().also { composition = webApp(it, startOver = { restarts++ }) }
    }

    @Test
    fun aLinkLeadsToTheLoginAndBack() =
        runTest {
            val app = open("/media/movie")
            waitUntil { fields.size == 2 }
            assertEquals("/login", address)
            assertEquals(listOf("text", "password"), fields.map { it.type })
            logIn()
            assertEquals("/media/movie", address)
            app.client.user.logout()
        }

    @Test
    fun nothingThatWasEnteredIsLeftForTheNextUser() =
        runTest {
            // Only the web client has this page, the app model doesn't know it.
            val app = open("/search")
            waitUntil { fields.size == 2 }
            logIn()
            assertEquals("/search", address)
            app.client.user.logout()
            waitUntil { fields.size == 2 }
            assertEquals("/login", address)
            assertEquals(listOf("" to false, "" to false), fields.map { it.value to it.disabled })
        }

    @Test
    fun theOldAddressLeadsToTheDownloads() =
        runTest {
            val app = open("/requests")
            waitUntil { fields.size == 2 }
            logIn()
            waitUntil { address == "/downloads" }
            assertEquals("/downloads", address)
            app.client.user.logout()
        }

    @Test
    fun aTabOfTheDownloadsHasAnAddress() =
        runTest {
            val app = open("/downloads/history")
            waitUntil { fields.size == 2 }
            logIn()
            assertEquals("/downloads/history", address)
            waitUntil { document.querySelector("h1")?.textContent == "Downloads" }
            assertEquals("Downloads", document.querySelector("h1")?.textContent)
            app.client.user.logout()
        }

    @Test
    fun anotherProfileStartsOverInEveryTab() =
        runTest {
            val app = open("/search")
            waitUntil { fields.size == 2 }
            logIn()
            assertEquals(0, restarts)

            // Another tab switched to it.
            val child = UserPublic(UserId("child"), "child", "Child")
            SessionManager(TabStorage).replace("child-token", child, setOf(Permission.ViewCollection))
            window.dispatchEvent(Event("storage"))
            waitUntil { restarts == 1 }
            assertEquals(1, restarts)
            assertEquals("child-token", app.client.user.token)
            assertEquals(child, app.client.user.authedUser())

            // It also signs out there.
            SessionManager(TabStorage).clear()
            window.dispatchEvent(Event("storage"))
            waitUntil { address == "/login" }
            assertEquals("/login", address)
            assertEquals(1, restarts)
        }

    private object TabStorage : SessionDataStore {
        override fun read(key: String): String? = localStorage.getItem(key)

        override fun write(
            key: String,
            value: String,
        ) = localStorage.setItem(key, value)

        override fun remove(key: String) = localStorage.removeItem(key)
    }

    private suspend fun logIn() {
        fields.zip(listOf("alice", "secret")).forEach { (field, value) ->
            field.value = value
            field.dispatchEvent(Event("input", EventInit(bubbles = true)))
        }
        settle(50)
        root.all("button.as-auth-primary").single().click()
        waitUntil { address != "/login" && fields.isEmpty() }
    }
}
