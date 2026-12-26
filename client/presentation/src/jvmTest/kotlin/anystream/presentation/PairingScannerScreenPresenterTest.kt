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
import anystream.client.pairing.NearbyPairingAnswer
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateSessionResponse
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.pairing.PairingScannerScreenPresenter
import anystream.presentation.pairing.PairingScannerScreenProps
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

private const val PATH = "/api/users/session"

private fun body(response: CreateSessionResponse): String = json.encodeToString(response)

class PairingScannerScreenPresenterTest :
    FunSpec({
        test("another code can be scanned after one was refused") {
            val server = FakeServer()
            server.bodies[PATH] = {
                body(CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INCORRECT))
            }
            val completed = CompletableDeferred<Unit>()
            val props = PairingScannerScreenProps(onPairingCompleted = { completed.complete(Unit) }, onPairingCancelled = {})
            val presenter = PairingScannerScreenPresenter(server.client(), FakeNearbyPairing())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<PairingScannerScreenModel>().onScanned("expired")
                models.awaitModel<PairingScannerScreenModel> { it.hasFailed }.onRetry()

                server.bodies[PATH] = {
                    body(CreateSessionResponse.Success(UserPublic(UserId("user"), "user", "User"), emptySet()))
                }
                models.awaitModel<PairingScannerScreenModel> { !it.hasFailed }.onScanned("valid")
                withTimeout(5.seconds) { completed.await() }
            }
        }

        test("a device without a server is only told one after the user has confirmed it") {
            val server = FakeServer()
            server.bodies[PATH] = {
                body(CreateSessionResponse.Success(UserPublic(UserId("user"), "user", "User"), emptySet()))
            }
            val nearby = FakeNearbyPairing(NearbyPairingAnswer.ServerUnreachable)
            val completed = CompletableDeferred<Unit>()
            var cancellations = 0
            val props = PairingScannerScreenProps(
                onPairingCompleted = { completed.complete(Unit) },
                onPairingCancelled = { cancellations++ },
            )
            val presenter = PairingScannerScreenPresenter(server.client(), nearby)

            fun approvals() = server.requests.filter { it.url.encodedPath == PATH }.map { it.body as TextContent }
            present({ presenter.model(props) }) { models ->
                models.awaitModel<PairingScannerScreenModel>().onScanned(NEARBY_CODE)
                models.awaitModel<PairingScannerScreenModel> { it.device != null }.device!!.onCancel()
                cancellations shouldBe 1
                nearby.sent shouldBe emptyList()

                models.awaitModel<PairingScannerScreenModel> { it.device != null }.device!!.onConfirm()
                models.awaitModel<PairingScannerScreenModel> { it.hasFailed }.onRetry()
                nearby.sent.size shouldBe 1
                approvals() shouldBe emptyList()

                nearby.answer = NearbyPairingAnswer.Waiting("code of the device")
                models.awaitModel<PairingScannerScreenModel> { !it.hasFailed && it.device == null }.onScanned(NEARBY_CODE)
                models.awaitModel<PairingScannerScreenModel> { it.device?.isSigningIn == false }.device!!.onConfirm()
                withTimeout(5.seconds) { completed.await() }
                json.decodeFromString<CreateSessionBody>(approvals().single().text).password shouldBe "code of the device"
            }
        }

        test("a nearby code that can't be used is never sent to the server") {
            val server = FakeServer()
            val props = PairingScannerScreenProps(onPairingCompleted = {}, onPairingCancelled = {})
            val presenter = PairingScannerScreenPresenter(server.client(), FakeNearbyPairing())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<PairingScannerScreenModel>().onScanned(NEARBY_CODE.replace("192.168.0.7", "8.8.8.8"))
                models.awaitModel<PairingScannerScreenModel> { it.hasFailed }.device shouldBe null
                server.requests.none { it.url.encodedPath == PATH } shouldBe true
            }
        }
    })
