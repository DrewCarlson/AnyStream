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
import anystream.models.api.Profile
import anystream.models.api.SettingGroup
import anystream.models.api.SettingPage
import anystream.models.api.SettingPages
import anystream.models.api.SettingSection
import anystream.models.api.SwitchProfileResponse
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
import kotlin.test.assertTrue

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
        forgetOpened()
        window.asDynamic().fetch = { input: dynamic, init: dynamic ->
            requests += input.toString()
            Promise.resolve(answer(input.toString(), init?.method))
        }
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

    /** Like closing the browser. */
    private fun forgetOpened() {
        document.cookie = "as-opened-${window.location.port}=; Path=/; Max-Age=0"
    }

    private val ownSettings = SettingSection(
        id = "own",
        title = "You",
        pages = listOf("account" to "Account", "help" to "Help").map { (id, title) ->
            SettingPage(id, title, groups = listOf(SettingGroup(id, screen = "help")))
        },
    )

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

            url.endsWith("/api/household/profiles") -> {
                profiles?.let { json.encodeToString(it) }
            }

            url.endsWith("/api/household/switch") -> {
                json.encodeToString(SwitchProfileResponse("next", switchedTo, setOf(Permission.ViewCollection)))
            }

            url.endsWith("/api/settings/pages") -> {
                json.encodeToString(SettingPages(listOf(ownSettings)))
            }

            else -> {
                null
            }
        }
        return Response(body.takeIf { method != "HEAD" }, ResponseInit(status = if (body == null) 500 else 200, headers = headers))
    }

    private val requests = mutableListOf<String>()
    private var restarts = 0
    private var reloads = 0
    private var profiles: List<Profile>? = null

    private fun open(address: String): JsAppGraph {
        window.history.replaceState(null, "", address)
        return createGraphFactory<JsAppGraph.Factory>().create().also {
            composition =
                webApp(it, startOver = { restarts++ }, reload = { reloads++ })
        }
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
    fun theCodeOfAnotherDeviceDoesNotNeedALogin() =
        runTest {
            open("/pair#c=0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0")
            waitUntil { root.all(".as-auth-headline").isNotEmpty() }
            settle(100)
            assertEquals("Sign in a device", root.all(".as-auth-headline").single().textContent)
            assertEquals("/pair", address)
            assertEquals(emptyList(), requests)
        }

    @Test
    fun nothingIsLoadedBeforeTheLogin() =
        runTest {
            val app = open("/home")
            waitUntil { fields.size == 2 }
            settle(100)
            val early = requests.filter { url -> listOf("/api/home", "/api/library").any { it in url } }
            assertEquals(emptyList(), early)
            logIn()
            waitUntil { requests.any { "/api/home" in it } }
            assertTrue(requests.any { "/api/home" in it })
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
    fun theOwnRequestsHaveAnAddress() =
        runTest {
            val app = open("/requests")
            waitUntil { fields.size == 2 }
            logIn()
            assertEquals("/requests", address)
            waitUntil { document.querySelector("h1")?.textContent == "Requests" }
            assertEquals("Requests", document.querySelector("h1")?.textContent)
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
    fun theSettingsReplaceTheMenuAndLeadBack() =
        runTest {
            val width = WindowWidth(1440)
            try {
                val app = open("/settings/history")
                waitUntil { fields.size == 2 }
                logIn()
                waitUntil { address == "/history" && root.all(".as-menu-settings").isNotEmpty() }
                assertEquals("/history", address)

                root.all(".as-menu-settings").single().click()
                waitUntil { address == "/settings/account" && root.all(".as-sidebar").isEmpty() }
                assertEquals("/settings/account", address)
                assertTrue(root.all(".as-sidebar").isEmpty())
                assertEquals(listOf("Account"), root.all(".as-settings-menu [aria-current=page]").map { it.textContent })
                assertEquals("Account", document.querySelector("h1")?.textContent)

                val back = root.all(".as-settings-menu-back").single()
                assertEquals("Back to History", back.textContent)
                back.click()
                waitUntil { address == "/history" && root.all(".as-settings-menu").isEmpty() }
                assertEquals("/history", address)
                assertTrue(root.all(".as-settings-menu").isEmpty())
                app.client.user.logout()
            } finally {
                width.restore()
            }
        }

    @Test
    fun anotherProfileStartsOverInEveryTab() =
        runTest {
            val app = open("/search")
            waitUntil { fields.size == 2 }
            logIn()
            assertEquals(0, restarts)

            // Another tab switched to it.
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

    private val alice = UserPublic(UserId("alice"), "alice", "Alice")
    private val child = UserPublic(UserId("child"), "child", "Child")
    private var switchedTo = alice

    /** Somebody was signed in when the browser was closed. */
    private fun openAgain(
        address: String,
        vararg profiles: Profile,
    ): JsAppGraph {
        this.profiles = profiles.toList()
        SessionManager(TabStorage).replace("token", alice, setOf(Permission.ViewCollection))
        return open(address)
    }

    private fun button(text: String) = root.all("button").first { text in it.textContent.orEmpty() }

    @Test
    fun nothingIsThereBeforeThePinWasEntered() =
        runTest {
            val app = openAgain("/search", Profile(alice, hasPin = true))
            waitUntil { root.all("dialog input").isNotEmpty() }
            settle(100)
            assertEquals("Who's watching?", root.all("h1").single().textContent)
            assertTrue(root.all(".as-sidebar").isEmpty())
            // The client loads the names of the libraries by itself.
            assertEquals(emptyList(), requests.filterNot { it.endsWith("/api/household/profiles") || it.endsWith("/api/library") })
            assertTrue(root.all("dialog button").any { it.textContent == "Sign out" })

            (root.all("dialog input").single() as HTMLInputElement).enter("1234")
            settle(50)
            button("Continue").click()
            waitUntil { document.querySelector("h1")?.textContent == "Search" }
            assertEquals("Search", document.querySelector("h1")?.textContent)
            assertEquals("/search", address)
            assertEquals(0 to 0, restarts to reloads)
            composition?.dispose()

            // A reload doesn't ask again.
            val next = open("/search")
            waitUntil { document.querySelector("h1")?.textContent == "Search" }
            assertEquals("Search", document.querySelector("h1")?.textContent)
            next.client.user.logout()
            app.client.user.logout()
        }

    @Test
    fun signingInAnotherDeviceWaitsForThePin() =
        runTest {
            val app = openAgain("/pair#c=0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0", Profile(alice, hasPin = true))
            waitUntil { root.all("dialog input").isNotEmpty() }
            settle(100)
            assertEquals("Who's watching?", root.all("h1").single().textContent)
            assertTrue(requests.none { "pair" in it })

            (root.all("dialog input").single() as HTMLInputElement).enter("1234")
            settle(50)
            button("Continue").click()
            waitUntil { requests.any { "pair" in it } }
            assertTrue(requests.any { "pair" in it })
            assertEquals("Sign in a device", root.all(".as-auth-headline").single().textContent)
            assertEquals("/pair", address)
            assertEquals("", window.location.hash)
            app.client.user.logout()
        }

    @Test
    fun whoeverIsChosenAtTheStartOpensTheSameAddress() =
        runTest {
            switchedTo = child
            val app = openAgain("/search", Profile(alice, hasPin = true), Profile(child, hasPin = false))
            waitUntil { root.all(".as-profiles button").size == 2 }
            button("Child").click()
            waitUntil { reloads == 1 }
            assertEquals(0 to 1, restarts to reloads)
            assertEquals(child, app.client.user.authedUser())
            app.client.user.logout()
        }

    private object TabStorage : SessionDataStore {
        override fun read(key: String): String? = localStorage.getItem(key)

        override fun write(
            key: String,
            value: String,
        ) = localStorage.setItem(key, value)

        override fun remove(key: String) = localStorage.removeItem(key)
    }

    private fun HTMLInputElement.enter(text: String) {
        value = text
        dispatchEvent(Event("input", EventInit(bubbles = true)))
    }

    private suspend fun logIn() {
        fields.zip(listOf("alice", "secret")).forEach { (field, value) ->
            field.enter(value)
        }
        settle(50)
        root.all("button.as-auth-primary").single().click()
        waitUntil { address != "/login" && fields.isEmpty() }
    }
}
