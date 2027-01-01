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
package anystream.presentation

import anystream.client.json
import anystream.models.api.TwoStepError
import anystream.models.api.TwoStepError.Reason
import anystream.models.api.TwoStepRecoveryCodes
import anystream.models.api.TwoStepSetup
import anystream.models.api.TwoStepStatus
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.AccountScreenPresenter
import anystream.presentation.account.AccountScreenProps
import anystream.presentation.account.TwoStepState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private const val STATUS = "/api/two-step"
private const val SETUP = "/api/two-step/setup"
private const val CONFIRM = "/api/two-step/confirm"
private const val RECOVERY_CODES = "/api/two-step/recovery-codes"
private const val DISABLE = "/api/two-step/disable"

class TwoStepPresenterTest :
    FunSpec({
        val off = json.encodeToString(TwoStepStatus(isAvailable = true, isEnabled = false))
        val on = json.encodeToString(TwoStepStatus(isAvailable = true, isEnabled = true, recoveryCodesLeft = 10))
        val recoveryCodes = listOf("AAAA-BBBB", "CCCC-DDDD")

        fun FakeServer.refuse(
            path: String,
            reason: Reason,
        ) {
            bodies[path] = { json.encodeToString(TwoStepError(reason)) }
            statuses[path] = HttpStatusCode.Conflict
        }

        fun FakeServer.accept(
            path: String,
            body: String = "",
        ) {
            bodies[path] = { body }
            statuses.remove(path)
        }

        test("it is switched on with a code and off with the password") {
            val server = FakeServer()
            server.bodies[STATUS] = { off }
            server.refuse(SETUP, Reason.WRONG_PASSWORD)
            val presenter = AccountScreenPresenter(server.client())
            present({ presenter.model(AccountScreenProps) }) { models ->
                suspend fun await(predicate: (AccountScreenModel) -> Boolean) =
                    models.awaitModel<AccountScreenModel> { !it.twoStep.isBusy && predicate(it) }.twoStep

                await { it.twoStep.state == TwoStepState.Off }.onStartSetup("wrong")
                val refused = await { it.twoStep.error != null }
                refused.error shouldBe "Incorrect password."
                refused.state shouldBe TwoStepState.Off

                server.accept(SETUP, json.encodeToString(TwoStepSetup("ABC", "otpauth://totp")))
                refused.onStartSetup("password")
                val confirming = await { it.twoStep.state is TwoStepState.Confirming }
                confirming.state shouldBe TwoStepState.Confirming("ABC", "otpauth://totp")
                confirming.error shouldBe null

                server.refuse(CONFIRM, Reason.WRONG_CODE)
                confirming.onConfirmSetup("000000")
                await { it.twoStep.error != null }.state shouldBe confirming.state

                server.accept(CONFIRM, json.encodeToString(TwoStepRecoveryCodes(recoveryCodes)))
                server.bodies[STATUS] = { on }
                confirming.onConfirmSetup("123456")
                await { it.twoStep.state == TwoStepState.RecoveryCodes(recoveryCodes) }.onClose()
                val enabled = await { it.twoStep.state == TwoStepState.On(10) }

                server.accept(RECOVERY_CODES, json.encodeToString(TwoStepRecoveryCodes(recoveryCodes)))
                enabled.onReplaceRecoveryCodes("password")
                await { it.twoStep.state is TwoStepState.RecoveryCodes }.onClose()
                await { it.twoStep.state is TwoStepState.On }

                server.accept(DISABLE)
                server.bodies[STATUS] = { off }
                enabled.onDisable("password")
                await { it.twoStep.state == TwoStepState.Off }.error shouldBe null
            }
        }

        test("a setup that took too long starts again") {
            val server = FakeServer()
            server.bodies[STATUS] = { off }
            server.accept(SETUP, json.encodeToString(TwoStepSetup("ABC", "otpauth://totp")))
            server.refuse(CONFIRM, Reason.SETUP_EXPIRED)
            val presenter = AccountScreenPresenter(server.client())
            present({ presenter.model(AccountScreenProps) }) { models ->
                models.awaitModel<AccountScreenModel> { it.twoStep.state == TwoStepState.Off }.twoStep.onStartSetup("password")
                models
                    .awaitModel<AccountScreenModel> { it.twoStep.state is TwoStepState.Confirming && !it.twoStep.isBusy }
                    .twoStep
                    .onConfirmSetup("123456")
                models
                    .awaitModel<AccountScreenModel> { it.twoStep.state == TwoStepState.Off && it.twoStep.error != null }
                    .twoStep.error shouldBe "Setup timed out. Remove the old entry from your authenticator app and start again."
            }
        }

        test("a second tap doesn't send another request, and a lost connection can be repeated") {
            val server = FakeServer()
            val presenter = AccountScreenPresenter(server.client())
            present({ presenter.model(AccountScreenProps) }) { models ->
                val failed = models.awaitModel<AccountScreenModel> { it.twoStep.state == TwoStepState.FailedToLoad }
                server.bodies[STATUS] = { on }
                failed.twoStep.onRetry()
                val loaded = models.awaitModel<AccountScreenModel> { it.twoStep.state is TwoStepState.On && !it.twoStep.isBusy }

                val answer = CompletableDeferred<String>()
                server.bodies[DISABLE] = { answer.await() }
                server.statuses[DISABLE] = HttpStatusCode.InternalServerError
                loaded.twoStep.onDisable("password")
                loaded.twoStep.onDisable("password")
                models.awaitModel<AccountScreenModel> { it.twoStep.isBusy }
                answer.complete("")
                models
                    .awaitModel<AccountScreenModel> { it.twoStep.error != null && !it.twoStep.isBusy }
                    .twoStep.error shouldBe "Couldn't update two-step login. Try again."
            }
            server.requests.count { it.method == HttpMethod.Post } shouldBe 1
        }

        test("it is hidden for older servers and users without a password") {
            val unavailable = json.encodeToString(TwoStepStatus(isAvailable = false, isEnabled = false))
            val answers = listOf(
                Triple("<html></html>", "text/html", true),
                Triple(unavailable, "application/json", false),
            )
            answers.forEach { (body, contentType, hasPassword) ->
                val server = FakeServer()
                val status = CompletableDeferred<Unit>()
                server.bodies[STATUS] = {
                    status.complete(Unit)
                    body
                }
                server.contentTypes[STATUS] = contentType
                val presenter = AccountScreenPresenter(server.client())
                present({ presenter.model(AccountScreenProps) }) { models ->
                    status.await()
                    delay(500.milliseconds)
                    val model = models.value as AccountScreenModel
                    model.twoStep.state shouldBe null
                    model.hasPassword shouldBe hasPassword
                }
            }
            val presenter = AccountScreenPresenter(FakeServer().client())
            present({ presenter.model(AccountScreenProps) }) { models ->
                models.awaitModel<AccountScreenModel> { it.twoStep.state == TwoStepState.FailedToLoad }.hasPassword shouldBe true
            }
        }
    })
