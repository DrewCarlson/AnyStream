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
import anystream.models.api.CreateWebhookResponse
import anystream.models.api.WebhookBody
import anystream.models.api.WebhookEvent
import anystream.models.api.WebhookInfo
import anystream.models.api.WebhookResult
import anystream.waitUntil
import kotlinx.browser.document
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
import kotlin.test.assertTrue
import kotlin.time.Clock

private const val WEBHOOKS = "/api/admin/webhooks"

class WebhookListTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val now = Clock.System.now()
    private val lights = WebhookInfo(
        id = "lights",
        name = "Lights",
        url = "http://home.test/lights",
        events = setOf(WebhookEvent.PLAYBACK_STARTED),
        isEnabled = false,
        hasGivenUp = true,
        lastResult = WebhookResult(now, WebhookEvent.PLAYBACK_STARTED, "The answer was 404."),
    )
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        webhooks: List<WebhookInfo>,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.bodies[WEBHOOKS] = json.encodeToString(webhooks)
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { WebhookList() } }
            waitUntil { root.all("button").any { it.textContent == "Add a webhook" } }
            block()
        }

    private fun button(text: String) = root.all("button").single { it.textContent == text } as HTMLButtonElement

    private fun type(
        field: HTMLInputElement,
        text: String,
    ) {
        field.value = text
        field.dispatchEvent(Event("input", js("({ bubbles: true })")))
    }

    @Test
    fun aWebhookThatWasGivenUpIsTurnedOn() =
        check(listOf(lights)) {
            val row = root
                .all("li")
                .single()
                .textContent
                .orEmpty()
            assertContains(row, "Turned off because too many deliveries")
            assertContains(row, "The answer was 404.")
            button("Turn on").click()
            waitUntil { server.changes.isNotEmpty() }
            assertContains(server.requests, "PUT $WEBHOOKS/lights")
            assertEquals(WebhookBody(lights.name, lights.url, lights.events), json.decodeFromString(server.changes.single()))
        }

    @Test
    fun theSecretOfANewWebhookIsShown() =
        check(emptyList()) {
            server.answers["POST $WEBHOOKS"] = json.encodeToString(CreateWebhookResponse("the-secret", lights))
            button("Add a webhook").click()
            waitUntil { root.all("form").isNotEmpty() }
            assertTrue(button("Add webhook").disabled)
            type(root.all("input[type=text]").single() as HTMLInputElement, "Lights")
            type(root.all("input[type=url]").single() as HTMLInputElement, lights.url)
            root.all("input[type=checkbox]").first().click()
            waitUntil { !button("Add webhook").disabled }
            button("Add webhook").click()
            waitUntil { root.all("input[readonly]").isNotEmpty() }
            assertEquals("the-secret", (root.all("input[readonly]").single() as HTMLInputElement).value)
            assertEquals(WebhookBody(lights.name, lights.url, lights.events), json.decodeFromString(server.changes.single()))
            assertTrue(root.all("form").isEmpty())
        }

    @Test
    fun aTestTellsWhyItDidNotArrive() =
        check(listOf(lights)) {
            server.answers["POST $WEBHOOKS/lights/test"] = json.encodeToString(WebhookResult(now, problem = "The address was not found."))
            button("Test").click()
            waitUntil { "The address was not found." in document.body!!.textContent.orEmpty() }
            assertContains(document.body!!.textContent.orEmpty(), "The address was not found.")
        }
}
