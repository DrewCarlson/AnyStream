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
package anystream.screens.settings

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.api.TwoStepRecoveryCodes
import anystream.models.api.TwoStepSetup
import anystream.models.api.TwoStepStatus
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SignInTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    @Test
    fun twoStepLoginIsSwitchedOn() =
        runTest {
            server.bodies["/api/two-step"] = json.encodeToString(TwoStepStatus(isAvailable = true, isEnabled = false))
            server.results["/api/two-step/setup"] = json.encodeToString(TwoStepSetup("ABCDEFGH", "otpauth://totp/user?secret=ABCDEFGH"))
            server.results["/api/two-step/confirm"] = json.encodeToString(TwoStepRecoveryCodes(listOf("AAAA-BBBB", "CCCC-DDDD")))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { SettingsSlot("account.sign-in") } }

            fun button(text: String) = root.all("button").firstOrNull { it.textContent == text } as HTMLButtonElement?

            suspend fun submit(
                value: String,
                text: String,
            ) {
                waitUntil { button(text) != null }
                val field = root.all("form input:not([type=checkbox])").last() as HTMLInputElement
                field.value = value
                field.dispatchEvent(Event("input", js("({ bubbles: true })")))
                waitUntil { button(text)?.disabled == false }
                button(text)!!.click()
            }
            waitUntil { root.all("button").any { it.textContent == "Two-step loginOff" } }
            button("Two-step loginOff")!!.click()
            submit("password", "Continue")
            submit("123456", "Turn on")
            waitUntil { root.all("pre").isNotEmpty() }

            assertEquals("AAAA-BBBB\nCCCC-DDDD", root.all("pre").single().textContent)
            assertEquals(listOf("""{"password":"password"}""", """{"code":"123456"}"""), server.changes)

            server.bodies["/api/two-step"] =
                json.encodeToString(TwoStepStatus(isAvailable = true, isEnabled = true, recoveryCodesLeft = 10))
            button("I've saved them")!!.click()
            waitUntil { root.all("dialog").isEmpty() }
            waitUntil { button("Two-step loginOn") != null }
            button("Two-step loginOn")!!.click()
            waitUntil { button("Turn off") != null }
            assertContains(root.textContent.orEmpty(), "Recovery codes left: 10.")
        }

    @Test
    fun aChangedPasswordClosesTheForm() =
        runTest {
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { SettingsSlot("account.sign-in") } }
            waitUntil { root.all("button").isNotEmpty() }
            (root.all("button").first() as HTMLButtonElement).click()
            waitUntil { root.all("dialog").isNotEmpty() }
            val fields = root.all("input[type=password]").map { it as HTMLInputElement }
            fields.forEach {
                it.value = "password"
                it.dispatchEvent(Event("input", js("({ bubbles: true })")))
            }
            val submit = root.all("button[type=submit]").first() as HTMLButtonElement
            waitUntil { !submit.disabled }
            submit.click()
            waitUntil { root.all("dialog").isEmpty() }
            assertContains(server.requests, "PUT /api/users/user")
            assertContains(root.textContent.orEmpty(), "Password changed")
        }
}
