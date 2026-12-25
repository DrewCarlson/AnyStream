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
import anystream.models.api.SettingView
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val SETTINGS = "/api/settings"

class ServerSettingsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun setting(
        key: String,
        type: String,
        value: String,
        defaultValue: String = value,
        tier: String = "basic",
        constraints: String? = null,
    ) = SettingView(key, value, type, tier, key.substringBefore('.'), key, "About $key", defaultValue, constraints, 0)

    private fun check(
        vararg settings: SettingView,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.bodies[SETTINGS] = json.encodeToString(settings.toList())
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { AllServerSettingsSection() } }
            waitUntil { root.all("h3").isNotEmpty() }
            block()
        }

    private fun field(label: String) = root.querySelector("[aria-label='$label']") as HTMLInputElement

    private fun HTMLInputElement.enter(text: String) {
        value = text
        dispatchEvent(Event("input", js("({ bubbles: true })")))
    }

    private fun saveButton() = root.all("button").firstOrNull { it.textContent == "Save" } as HTMLButtonElement?

    @Test
    fun aTimeIsShownAndSavedAsTheServerStoresIt() =
        check(setting("libraries.scan_interval", "duration", "\"24h\"")) {
            val field = field("Scan interval")
            assertEquals("24h", field.value)
            assertEquals(null, saveButton())

            field.enter("12h")
            waitUntil { saveButton() != null }
            saveButton()!!.click()
            waitUntil { server.changes.isNotEmpty() }
            assertContains(server.requests, "PUT $SETTINGS/libraries.scan_interval")
            assertContains(server.changes.single(), "\\\"12h\\\"")
        }

    @Test
    fun aRefusedValueStaysInTheField() =
        check(setting("downloads.max_gb", "int", "10")) {
            server.refused = setOf("$SETTINGS/downloads.max_gb")
            field("Storage for transcoded downloads").enter("-1")
            waitUntil { saveButton() != null }
            saveButton()!!.click()
            waitUntil { root.all(".as-toast").isNotEmpty() }
            assertContains(root.textContent.orEmpty(), "Couldn't change")
            assertEquals("-1", field("Storage for transcoded downloads").value)
        }

    @Test
    fun choicesAreSavedAtOnce() =
        check(setting("subtitles.mode", "enum", "first", constraints = """{"members":["first","second"]}""")) {
            val select = root.all("select").single() as HTMLSelectElement
            select.value = "1"
            select.dispatchEvent(Event("change", js("({ bubbles: true })")))
            waitUntil { server.changes.isNotEmpty() }
            assertContains(server.changes.single(), "\"second\"")
        }

    @Test
    fun rarelyNeededSettingsAreFoundByTheSearch() =
        check(
            setting("libraries.first", "bool", "true"),
            setting("libraries.second", "bool", "true", tier = "advanced"),
        ) {
            assertContains(root.textContent.orEmpty(), "About libraries.first")
            assertFalse("About libraries.second" in root.textContent.orEmpty())

            field("Search server settings").enter("second")
            waitUntil { "About libraries.second" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "About libraries.second")
            assertFalse("About libraries.first" in root.textContent.orEmpty())
        }

    @Test
    fun everyGroupHasAName() =
        check(
            setting("dlna.enabled", "bool", "false"),
            setting("hardware.low_power", "enum", "auto", constraints = """{"members":["auto","on"]}"""),
        ) {
            assertEquals(listOf("Hardware acceleration", "DLNA"), root.all("h3").map { it.textContent })
            assertEquals(listOf("Automatic", "On"), root.all("select option").map { it.textContent })
        }

    @Test
    fun settingsWithoutAnEffectAreHidden() =
        check(setting("libraries.scan_on_add", "bool", "true"), setting("libraries.watch_filesystem", "bool", "true")) {
            assertContains(root.textContent.orEmpty(), "Watch for new files")
            assertFalse("scan_on_add" in root.textContent.orEmpty())
        }

    @Test
    fun onlyChangedSettingsCanBeRestored() =
        check(setting("downloads.max_gb", "int", "10", defaultValue = "50"), setting("libraries.trash_days", "int", "30")) {
            fun restoreButtons() = root.all("button[aria-label^='Restore default for']")
            assertEquals(1, restoreButtons().size)
            assertTrue("Storage for transcoded downloads" in restoreButtons().single().getAttribute("aria-label").orEmpty())
        }
}
