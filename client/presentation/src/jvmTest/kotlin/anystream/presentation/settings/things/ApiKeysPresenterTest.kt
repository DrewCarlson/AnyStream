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

import anystream.models.api.ApiKeyInfo
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.presentation.FakeServer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val KEYS = "/api/api-keys"
private const val SECRET = "as_secret"

class ApiKeysPresenterTest :
    FunSpec({
        val key = ApiKeyInfo(id = "home", name = "Home", isReadOnly = true, createdAt = Clock.System.now())
        val old = ApiKeyInfo(id = "old", name = "Old", createdAt = Clock.System.now(), expiresAt = Clock.System.now() - 1.days)

        fun server(vararg keys: ApiKeyInfo) = FakeServer().apply { answer(KEYS, keys.toList()) }

        fun FakeServer.presenter() = ApiKeysPresenter(client(), StepsPresenter())

        /** The list has the same address as the new one. */
        fun FakeServer.answerCreated() {
            val list = bodies.getValue(KEYS)
            answer(KEYS, CreateApiKeyResponse(SECRET, key))
            val created = bodies.getValue(KEYS)
            bodies[KEYS] = { if (requests.last().method == HttpMethod.Post) created() else list() }
        }

        test("a key that has expired is off") {
            showThings(server(key, old).presenter()) {
                val model = await { it.items != null }
                model.item("home").state shouldBe ThingState.NORMAL
                model.item("old").state shouldBe ThingState.OFF
            }
        }

        test("a new key is only shown at the end of the steps") {
            val server = server()
            server.answerCreated()
            showThings(server.presenter()) {
                await { it.items != null }.add.shouldNotBeNull().onRun()
                answer("name", " Home ")
                awaitSteps { it.index == 1 }.form.onSave()
                answer("expiry", "30")
                val end = awaitSteps { it.end != null }.end.shouldNotBeNull()
                end.secret shouldBe SECRET
                end.toString() shouldNotContain SECRET
                await().toString() shouldNotContain SECRET
                end.onDone()
                await { it.steps == null }
                openId.shouldBeNull()
            }
            val body = server.sent<CreateApiKeyBody>(HttpMethod.Post, KEYS).single()
            body.name shouldBe "Home"
            body.isReadOnly shouldBe true
            body.expiresAt.shouldNotBeNull()
        }

        test("the reason of the server is shown and what was entered stays") {
            val server = server()
            showThings(server.presenter(), openId = NEW_THING, isOneForm = true) {
                await { it.items != null }
                fill("name", "Home")
                server.bodies[KEYS] = { "Sign in with your password to create a key." }
                server.statuses[KEYS] = HttpStatusCode.Forbidden
                awaitSteps().form.onSave()
                val steps = awaitSteps { it.problem != null }
                steps.problem?.text shouldBe "Sign in with your password to create a key."
                steps.form.hasChanges shouldBe true
            }
        }

        test("a key is revoked after a question") {
            val server = server(key)
            server.bodies["$KEYS/home"] = { "" }
            showThings(server.presenter(), openId = "home") {
                awaitPage().actions.run("revoke")
                awaitPage { it.question != null }.question?.title shouldBe "Revoke Home?"
                server.answer(KEYS, emptyList<ApiKeyInfo>())
                confirm()
                await { it.items?.isEmpty() == true && it.open == null }
                openId.shouldBeNull()
            }
            server.count(HttpMethod.Delete, "$KEYS/home") shouldBe 1
        }
    })
