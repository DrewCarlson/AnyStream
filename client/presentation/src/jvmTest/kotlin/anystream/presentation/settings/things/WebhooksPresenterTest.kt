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
package anystream.presentation.settings.things

import anystream.models.api.CreateWebhookResponse
import anystream.models.api.WebhookBody
import anystream.models.api.WebhookEvent
import anystream.models.api.WebhookInfo
import anystream.models.api.WebhookResult
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingFormPresenter
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.time.Clock

private const val WEBHOOKS = "/api/admin/webhooks"
private const val HOME = "$WEBHOOKS/home"
private const val ADDRESS = "http://home.test/hook"

class WebhooksPresenterTest :
    FunSpec({
        fun webhook(
            isEnabled: Boolean = true,
            hasGivenUp: Boolean = false,
            lastResult: WebhookResult? = null,
        ) = WebhookInfo(
            id = "home",
            name = "Home",
            url = ADDRESS,
            events = setOf(WebhookEvent.TITLES_ADDED, WebhookEvent.JOB_FAILED),
            isEnabled = isEnabled,
            hasGivenUp = hasGivenUp,
            lastResult = lastResult,
        )

        fun server(vararg webhooks: WebhookInfo) = FakeServer().apply { answer(WEBHOOKS, webhooks.toList()) }

        fun FakeServer.presenter() = WebhooksPresenter(client(), SettingFormPresenter(), StepsPresenter())

        test("the list says what was sent last, and what doesn't work") {
            val sent = WebhookResult(Clock.System.now(), WebhookEvent.TITLES_ADDED, problem = null)
            showThings(server(webhook(lastResult = sent)).presenter()) {
                val item = await { it.items != null }.item("home")
                item.text.orEmpty() shouldStartWith "Last sent today"
                item.state shouldBe ThingState.NORMAL
            }
            showThings(server(webhook(isEnabled = false, hasGivenUp = true)).presenter(), openId = "home") {
                val page = awaitPage()
                page.text shouldBe "Turned off"
                page.warning shouldBe "Turned off because too many deliveries in a row failed."
            }
        }

        test("a webhook whose name was changed is saved without its events") {
            val server = server(webhook())
            server.bodies[HOME] = { "" }
            showThings(server.presenter(), openId = "home") {
                awaitPage().topic("name").onOpen()
                awaitForm().rows.map { it.id } shouldContainExactly listOf("name")
                enter("name", "Lights")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            val body = server.sent<WebhookBody>(HttpMethod.Put, HOME).single()
            body.name shouldBe "Lights"
            body.url shouldBe ADDRESS
            body.events.shouldBeNull()
        }

        test("an older server gets the events that it sent") {
            val server = server(webhook())
            server.bodies[HOME] = {
                val hasEvents = server.sent<WebhookBody>(HttpMethod.Put, HOME).last().events != null
                server.statuses[HOME] = if (hasEvents) HttpStatusCode.OK else HttpStatusCode.UnprocessableEntity
                if (hasEvents) "" else "Choose at least one event"
            }
            showThings(server.presenter(), openId = "home") {
                awaitPage().switch("on").onChange(false)
                await { server.count(HttpMethod.Put, HOME) == 2 && it.open?.switch("on")?.isSaving == false }
                awaitPage().switch("on").error.shouldBeNull()
            }
            val bodies = server.sent<WebhookBody>(HttpMethod.Put, HOME)
            bodies.map { it.events } shouldContainExactly listOf(null, setOf(WebhookEvent.TITLES_ADDED, WebhookEvent.JOB_FAILED))
            bodies.last().isEnabled shouldBe false
        }

        test("at least one event is needed") {
            val server = server(webhook())
            showThings(server.presenter(), openId = "home") {
                awaitPage().topic("events").onOpen()
                enter("events")
                awaitForm().onSave()
                awaitForm { it.errorCount == 1 }.row("events").error shouldBe "Choose at least one event"
            }
            server.sent<WebhookBody>(HttpMethod.Put, HOME).shouldBeEmpty()
        }

        test("what the server refuses is shown at the field") {
            val server = server(webhook())
            server.bodies[HOME] = { "The address must start with http:// or https://" }
            server.statuses[HOME] = HttpStatusCode.UnprocessableEntity
            showThings(server.presenter(), openId = "home", isOneForm = true) {
                enter("url", "http://other.test")
                awaitForm().onSave()
                val form = awaitForm { it.row("url").error != null }
                form.hasChanges shouldBe true
                form.isBusy shouldBe false
            }
        }

        test("a new one is named after its address, and its secret is only shown at the end") {
            val server = server()
            val created = webhook()
            val list = server.bodies.getValue(WEBHOOKS)
            server.answer(WEBHOOKS, CreateWebhookResponse("s3cret", created))
            val answer = server.bodies.getValue(WEBHOOKS)
            server.bodies[WEBHOOKS] = { if (server.requests.last().method == HttpMethod.Post) answer() else list() }
            showThings(server.presenter(), openId = NEW_THING) {
                await { it.items != null }
                answer("url", "home.test")
                awaitSteps { it.form.errorCount == 1 }.form.row("url").error shouldBe
                    "Enter an address that starts with http:// or https://"
                answer("url", ADDRESS)
                awaitSteps { it.index == 1 }.form.onSave()
                awaitSteps { it.index == 2 }.form.onSave()
                val end = awaitSteps { it.end != null }.end.shouldNotBeNull()
                end.secret shouldBe "s3cret"
                await().toString() shouldNotContain "s3cret"
            }
            val body = server.sent<WebhookBody>(HttpMethod.Post, WEBHOOKS).single()
            body.name shouldBe "home.test"
            body.events shouldBe setOf(WebhookEvent.TITLES_ADDED)
        }

        test("a test tells what went wrong") {
            val server = server(webhook())
            server.answer("$HOME/test", WebhookResult(Clock.System.now(), event = null, problem = "It answered with 404."))
            showThings(server.presenter(), openId = "home") {
                awaitPage().actions.run("test")
                val page = awaitPage { page -> page.rows.any { it is ThingRow.Run && it.result != null } }
                page.rows
                    .filterIsInstance<ThingRow.Run>()
                    .first { it.action.id == "test" }
                    .result
                    ?.text shouldBe "It answered with 404."
            }
        }

        test("one that is gone leads back to the list") {
            val server = server(webhook())
            server.missing += HOME
            showThings(server.presenter(), openId = "home") {
                awaitPage().switch("on").onChange(false)
                await { it.feedback != null }.feedback?.text shouldBe "This webhook no longer exists."
                openId.shouldBeNull()
            }
        }

        test("deleting asks first") {
            val server = server(webhook())
            server.bodies[HOME] = { "" }
            showThings(server.presenter(), openId = "home") {
                awaitPage().actions.run("delete")
                awaitPage { it.question != null }
                server.count(HttpMethod.Delete, HOME) shouldBe 0
                server.answer(WEBHOOKS, emptyList<WebhookInfo>())
                confirm()
                await { it.items?.isEmpty() == true }
                openId.shouldBeNull()
            }
        }
    })
