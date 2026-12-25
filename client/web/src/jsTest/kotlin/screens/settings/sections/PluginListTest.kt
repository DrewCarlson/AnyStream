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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.api.PluginBody
import anystream.models.api.PluginInfo
import anystream.models.api.PluginSettingInfo
import anystream.models.api.PluginSettingType
import anystream.models.api.PluginsResponse
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val PLUGINS = "/api/admin/plugins"

class PluginListTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val confirm = window.asDynamic().confirm
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        window.asDynamic().confirm = confirm
        composition?.dispose()
        root.remove()
    }

    private fun plugin(
        isRunning: Boolean = false,
        hasToken: Boolean = true,
    ) = PluginInfo(
        id = "org.example.lights",
        fileName = "lights.jar",
        name = "Lights",
        isEnabled = isRunning,
        isRunning = isRunning,
        settings = listOf(
            PluginSettingInfo("address", "Address", value = "http://home.test"),
            PluginSettingInfo("token", "Token", type = PluginSettingType.SECRET, isRequired = true, hasValue = hasToken),
        ),
    )

    private fun check(
        plugin: PluginInfo,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.bodies[PLUGINS] = json.encodeToString(PluginsResponse("/data/plugins", listOf(plugin)))
            server.answers["PUT $PLUGINS/${plugin.id}"] = json.encodeToString(plugin)
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { PluginList() } }
            waitUntil { root.all("li").isNotEmpty() }
            block()
        }

    private fun button(text: String) = root.all("button").single { it.textContent == text } as HTMLButtonElement

    @Test
    fun aPluginIsOnlyTurnedOnAfterAWarning() =
        check(plugin()) {
            assertContains(root.textContent.orEmpty(), "full access to your server")
            assertContains(root.textContent.orEmpty(), "/data/plugins")
            var question = ""
            window.asDynamic().confirm = { text: String ->
                question = text
                false
            }
            button("Turn on").click()
            assertContains(question, "full access to your server")
            window.asDynamic().confirm = { _: String -> true }
            button("Turn on").click()
            waitUntil { server.changes.isNotEmpty() }
            assertEquals(PluginBody(isEnabled = true), json.decodeFromString(server.changes.single()))
        }

    @Test
    fun aRequiredSettingIsEnteredFirst() =
        check(plugin(hasToken = false)) {
            assertTrue(button("Turn on").disabled)
            assertContains(root.textContent.orEmpty(), "Enter \"Token\" in its settings")
        }

    @Test
    fun onlyChangedSettingsAreSent() =
        check(plugin(isRunning = true)) {
            assertFalse(root.all("button").any { it.textContent == "Turn on" })
            button("Settings").click()
            waitUntil { root.all("form").isNotEmpty() }
            val token = root.all("input[type=password]").single() as HTMLInputElement
            assertEquals("", token.value)
            token.value = "new"
            token.dispatchEvent(Event("input", js("({ bubbles: true })")))
            button("Save settings").click()
            waitUntil { server.changes.isNotEmpty() }
            assertEquals(PluginBody(true, mapOf("token" to "new")), json.decodeFromString(server.changes.single()))
            waitUntil { root.all("form").isEmpty() }
        }
}
