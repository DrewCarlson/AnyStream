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
package anystream.screens

import anystream.FakeApp
import anystream.FakeNoPairing
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateSessionResponse
import anystream.models.api.PairingLink
import anystream.presentation.pairing.PairingScannerScreenPresenter
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.Element
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val CODE = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"
private const val PATH = "/api/users/session"

class PairScreenTest {
    private val original = window.location.pathname + window.location.search
    private val matchMedia = window.asDynamic().matchMedia
    private val router = FakeRouter("/pair")
    private val server = FakeServer().apply {
        bodies["$PATH/pairing/$CODE"] = """{"name":"<b>Living Room TV</b>","client":"Android TV"}"""
    }

    @AfterTest
    fun cleanUp() {
        window.asDynamic().matchMedia = matchMedia
        window.history.replaceState(null, "", original)
    }

    private fun usePhone(isPhone: Boolean) {
        window.asDynamic().matchMedia = { _: String -> if (isPhone) js("({ matches: true })") else js("({ matches: false })") }
    }

    private fun page(
        hash: String = "#c=$CODE",
        test: suspend (Element) -> Unit,
    ): TestResult =
        runTest {
            window.history.replaceState(null, "", "/pair$hash")
            val root = document.createElement("div").also { document.body!!.appendChild(it) }
            val presenter = PairingScannerScreenPresenter(server.client, FakeNoPairing)
            val composition = renderComposable(root) { FakeApp(server.client, router) { PairScreen(presenter) } }
            try {
                settle()
                test(root)
            } finally {
                composition.dispose()
                root.remove()
            }
        }

    private fun Element.press(label: String) = all("button").single { it.textContent == label }.click()

    @Test
    fun aPhoneChoosesBetweenTheAppAndThisBrowser(): TestResult {
        usePhone(true)
        return page { root ->
            // The code doesn't stay in the history.
            assertEquals("", window.location.hash)
            assertEquals(PairingLink(CODE, window.location.origin).toAppUrl(), root.all("a").single().getAttribute("href"))
            assertTrue(server.requests.none { "pairing" in it })

            root.press("Continue in this browser")
            waitUntil { root.all(".as-pair-device-name").isNotEmpty() }
            // It is only text.
            assertEquals("<b>Living Room TV</b>", root.all(".as-pair-device-name").single().textContent)
            assertFalse("POST $PATH" in server.requests)
            server.results[PATH] = json.encodeToString<CreateSessionResponse>(
                CreateSessionResponse.Success(UserPublic(UserId("user"), "user", "User"), emptySet()),
            )
            root.press("Sign in")
            waitUntil { "is signed in" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "is signed in")
            assertContains(server.changes.single(), CODE)
        }
    }

    @Test
    fun aRefusalLeavesThePage(): TestResult {
        usePhone(false)
        return page { root ->
            // Computers don't have the app.
            waitUntil { root.all(".as-pair-device-name").isNotEmpty() }
            root.press("Don't sign in")
            waitUntil { router.opened.isNotEmpty() }
            assertEquals(listOf("/home"), router.opened)
            assertEquals(listOf("DELETE $PATH/pairing/$CODE"), server.requests.filter { "GET" !in it })
        }
    }

    @Test
    fun withoutALoginOnlyTheAppCanContinue(): TestResult {
        usePhone(true)
        server.session.clear()
        return page { root ->
            assertEquals(1, root.all("a").size)
            assertEquals(0, root.all("button").size)
            assertTrue(server.requests.none { "pairing" in it })
        }
    }

    @Test
    fun anythingElseIsNoCode(): TestResult {
        usePhone(false)
        return page("#c=other") { root ->
            assertContains(root.textContent.orEmpty(), "Scan the code again")
            assertEquals("", window.location.hash)
            assertTrue(server.requests.none { "pairing" in it })
        }
    }

    @Test
    fun aBrokenCodeDoesNotLeaveTheLastDevice(): TestResult {
        usePhone(false)
        return page { root ->
            waitUntil { root.all(".as-pair-device-name").isNotEmpty() }
            window.history.replaceState(null, "", "/pair#c=other")
            window.dispatchEvent(Event("hashchange"))
            waitUntil { "Scan the code again" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "Scan the code again")
            assertEquals(0, root.all(".as-pair-device-name").size)
            assertEquals("", window.location.hash)
        }
    }
}
