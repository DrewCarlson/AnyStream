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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.core.LastLoaded
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow

private const val GONE = "This webhook no longer exists."

/** What is shown of the state. */
private data class Shown(
    val state: ThingsState<Int>,
    val content: Int?,
    val hasFailed: Boolean,
    val isForbidden: Boolean,
    val question: ThingQuestion?,
    val feedback: String?,
    val topic: String?,
    val isBusy: Boolean,
    val problem: String?,
)

class ThingsStateTest :
    FunSpec({
        var loads = 0
        var load: suspend () -> Int = { 0 }
        var openId by mutableStateOf<String?>(null)
        var lastLoaded = LastLoaded()

        beforeTest {
            loads = 0
            load = { loads }
            openId = null
            lastLoaded = LastLoaded()
        }

        fun run(block: suspend StateFlow<Any>.() -> Unit) =
            present({
                val props =
                    ThingsProps(
                        isOneForm = false,
                        openId = openId,
                        onOpen = { openId = it },
                        onClose = { openId = null },
                        lastLoaded = lastLoaded,
                    )
                val state = rememberThings(props, GONE) {
                    loads += 1
                    load()
                }
                state.run {
                    Shown(
                        this,
                        content,
                        hasFailed,
                        isForbidden,
                        question,
                        feedback?.text,
                        topic,
                        isBusy("rename"),
                        findProblem("rename"),
                    )
                }
            }) { it.block() }

        suspend fun StateFlow<Any>.await(isExpected: (Shown) -> Boolean) = awaitModel<Shown>(isExpected)

        /** Fails like a request does. */
        suspend fun fail(status: HttpStatusCode): Int {
            val server = FakeServer()
            server.bodies["/api/users/session/list"] = { "" }
            server.statuses["/api/users/session/list"] = status
            server.client().user.getDevices()
            error("It was answered")
        }

        test("a change is done once at a time and then everything is loaded again") {
            val gate = CompletableDeferred<Unit>()
            var runs = 0
            run {
                val state = await { it.content == 1 }.state
                repeat(2) {
                    state.run("rename") {
                        gate.await()
                        runs += 1
                    }
                }
                await { it.isBusy }.content shouldBe 1
                gate.complete(Unit)
                await { it.content == 2 }.isBusy shouldBe false
            }
            runs shouldBe 1
            lastLoaded.content shouldBe 2
        }

        test("a failed change tells why where it was started") {
            openId = "lights"
            run {
                val state = await { it.content == 1 }.state
                state.run("rename") { fail(HttpStatusCode.InternalServerError) }
                await { it.problem != null }.feedback.shouldBeNull()
                val gate = CompletableDeferred<Unit>()
                state.run("rename") {
                    gate.await()
                    fail(HttpStatusCode.InternalServerError)
                }
                openId = "phone"
                await { it.problem == null }
                gate.complete(Unit)
                // The page of the phone doesn't get the problem of the lights.
                await { it.feedback != null }.problem.shouldBeNull()
            }
        }

        test("what was deleted meanwhile leads back to the list") {
            openId = "lights"
            run {
                val state = await { it.content == 1 }.state
                state.topic = "name"
                state.run("rename") { fail(HttpStatusCode.NotFound) }
                await { it.feedback == GONE && it.topic == null }
                openId.shouldBeNull()
            }
        }

        test("a question stays until it is done") {
            run {
                val state = await { it.content == 1 }.state
                var isBroken = true
                state.ask("Delete it?", "It can't be undone.", "Delete") { if (isBroken) fail(HttpStatusCode.InternalServerError) }
                await { it.question != null }.question.shouldNotBeNull().onConfirm()
                val failed = await { it.question?.error != null }.question.shouldNotBeNull()
                failed.isBusy shouldBe false
                isBroken = false
                failed.onConfirm()
                await { it.question == null }
                state.ask("Delete it?", null, "Delete") {}
                await { it.question?.error == null && it.question != null }.question.shouldNotBeNull().onDismiss()
                await { it.question == null }
            }
        }

        test("the last content is there at once, but not for those who may no longer see it") {
            lastLoaded.content = 7
            val gate = CompletableDeferred<Unit>()
            load = {
                gate.await()
                fail(HttpStatusCode.InternalServerError)
            }
            run {
                val shown = await { it.content == 7 }
                gate.complete(Unit)
                await { it.hasFailed }.content shouldBe 7
                load = { fail(HttpStatusCode.Forbidden) }
                shown.state.reload()
                await { it.isForbidden }.content.shouldBeNull()
            }
            lastLoaded.content.shouldBeNull()
        }

        test("another thing that was opened meanwhile stays open") {
            openId = "lights"
            run {
                val state = await { it.content == 1 }.state
                val gate = CompletableDeferred<Unit>()
                state.ask("Delete it?", null, "Delete", busyText = "It takes long.") {
                    gate.await()
                    fail(HttpStatusCode.NotFound)
                }
                await { it.question != null }.question.shouldNotBeNull().onConfirm()
                await { it.question?.isBusy == true }.question?.busyText shouldBe "It takes long."
                openId = "phone"
                await { it.question == null }
                gate.complete(Unit)
                await { it.feedback == GONE }.question.shouldBeNull()
                openId shouldBe "phone"
            }
        }
    })
