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
package anystream.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.json
import anystream.client.pairing.NearbyPairingAnswer
import anystream.models.ServerValidation
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.CreateSessionResponse.CodeError
import anystream.models.api.PairingMessage
import anystream.presentation.auth.AuthSubProps
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.LoginScreenModel.State
import anystream.presentation.auth.login.LoginScreenPresenter
import anystream.presentation.auth.login.LoginScreenProps
import anystream.presentation.auth.login.message
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.content.TextContent
import io.ktor.http.hostWithPort
import io.ktor.websocket.Frame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

private const val LOGIN = "/api/users/session"
private const val PAIRED_LOGIN = "/api/users/session/paired"

class LoginScreenPresenterTest :
    FunSpec({
        test("an expired code can be replaced") {
            val pairing = Pairing()
            present({ pairing.model() }) { models ->
                pairing.awaitSession(1).send(PairingMessage.Started("first"))
                models.awaitModel<LoginScreenModel> { it.pairingCode == "first" }.pairingExpired shouldBe false

                pairing.awaitSession(1).close()
                val expired = models.awaitModel<LoginScreenModel> { it.pairingExpired }
                expired.pairingCode shouldBe null
                expired.isInputLocked shouldBe false

                expired.onRestartPairing()
                pairing.awaitSession(2).send(PairingMessage.Started("second"))
                models.awaitModel<LoginScreenModel> { it.pairingCode == "second" }.pairingExpired shouldBe false
            }
        }

        test("a connection that ends without a code is not shown as an expired one") {
            val pairing = Pairing()
            present({ pairing.model() }) { models ->
                pairing.awaitSession(1).fail()
                val failed = models.awaitModel<LoginScreenModel> { it.pairingFailed }
                failed.pairingExpired shouldBe false

                failed.onRestartPairing()
                pairing.awaitSession(2).send(PairingMessage.Started("second"))
                models.awaitModel<LoginScreenModel> { it.pairingCode == "second" }.pairingFailed shouldBe false
                pairing.awaitSession(2).fail()
                models.awaitModel<LoginScreenModel> { it.pairingExpired }.pairingFailed shouldBe false
            }
        }

        test("the code is a link once the server understands it") {
            val pairing = Pairing()
            val code = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"
            present({ pairing.model() }) { models ->
                pairing.awaitSession(1).send(PairingMessage.Started(code))
                models.awaitModel<LoginScreenModel> { it.pairingCode == code }.isCodeForCameras shouldBe false
                pairing.awaitSession(1).send(PairingMessage.Started(code, acceptsLinks = true))
                models.awaitModel<LoginScreenModel> { it.pairingCode == "https://test.local/pair#c=$code" }.isCodeForCameras shouldBe true
            }
        }

        test("the device tells that the phone asks, and what became of it") {
            val pairing = Pairing()
            present({ pairing.model() }) { models ->
                pairing.awaitSession(1).send(PairingMessage.Started("first"))
                pairing.awaitSession(1).send(PairingMessage.Scanned)
                models.awaitModel<LoginScreenModel> { it.isScanned }.pairingCode shouldBe "first"
                pairing.awaitSession(1).send(PairingMessage.Declined)
                pairing.awaitSession(1).close()
                val declined = models.awaitModel<LoginScreenModel> { it.pairingDeclined && it.pairingCode == null && !it.isScanned }
                declined.pairingExpired shouldBe false
                declined.isInputLocked shouldBe false

                declined.onRestartPairing()
                pairing.awaitSession(2).send(PairingMessage.Started("second"))
                models.awaitModel<LoginScreenModel> { it.pairingCode == "second" }.pairingDeclined shouldBe false
            }
        }

        test("the code of another server is not shown") {
            val pairing = Pairing()
            present({ pairing.model() }) { models ->
                pairing.awaitSession(1).send(PairingMessage.Started("first"))
                models.awaitModel<LoginScreenModel> { it.pairingCode == "first" }

                pairing.validation = ServerValidation.VALIDATING
                models.awaitModel<LoginScreenModel> { it.pairingCode == null }.pairingExpired shouldBe false

                pairing.validation = ServerValidation.VALID
                pairing.awaitSession(2).send(PairingMessage.Started("second"))
                models.awaitModel<LoginScreenModel> { it.pairingCode == "second" }
            }
        }

        test("signs in once the code was scanned") {
            val pairing = Pairing()
            pairing.server.bodies[PAIRED_LOGIN] = {
                encode(CreateSessionResponse.Success(UserPublic(UserId("id"), "drew", "drew"), emptySet()))
            }
            present({ pairing.model() }) { models ->
                pairing.awaitSession(1).send(PairingMessage.Authorized("code", "secret", "id"))
                pairing.completed.await()
                pairing.awaitSession(1).close()
                models.awaitModel<LoginScreenModel> { it.state == State.AUTHENTICATED }.pairingExpired shouldBe false
            }
        }

        test("a phone can tell the server, which is only used once the phone has approved the code") {
            val pairing = Pairing()
            pairing.serverUrl = ""
            pairing.validation = ServerValidation.INVALID
            pairing.server.tokens[PAIRED_LOGIN] = "told-token"
            pairing.server.bodies[PAIRED_LOGIN] = {
                encode(CreateSessionResponse.Success(UserPublic(UserId("id"), "drew", "drew"), emptySet()))
            }
            present({ pairing.model() }) { models ->
                models.awaitModel<LoginScreenModel> { it.shownCode == NEARBY_CODE }
                val answer = async { pairing.nearby.receiver.await()("http://told.local:8080") }
                pairing.awaitSession(1).send(PairingMessage.Started("code"))
                answer.await() shouldBe NearbyPairingAnswer.Waiting("code")
                models.awaitModel<LoginScreenModel> { it.joiningServer != null }.run {
                    joiningServer shouldBe "http://told.local:8080"
                    // A server could send the code of another one, which must not be shown to be scanned.
                    pairingCode shouldBe null
                    serverUrl shouldBe ""
                    isInputLocked shouldBe true
                }
                pairing.client.core.serverUrl shouldBe "https://test.local"
                pairing.nearby.receiver.await()("http://other.local") shouldBe NearbyPairingAnswer.Busy

                pairing.awaitSession(1).send(PairingMessage.Authorized("code", "secret", "id"))
                pairing.completed.await()
                pairing.client.core.serverUrl shouldBe "http://told.local:8080"
                pairing.server.session.fetchToken() shouldBe "told-token"
            }
            pairing.server.requests
                .map { it.url.hostWithPort }
                .toSet() shouldBe setOf("told.local:8080")
        }

        test("nothing changes when the phone doesn't approve the code") {
            val pairing = Pairing()
            pairing.serverUrl = "https://entered"
            pairing.validation = ServerValidation.INVALID
            present({ pairing.model() }) { models ->
                val answer = async { pairing.nearby.receiver.await()("https://told.local") }
                pairing.awaitSession(1).send(PairingMessage.Started("code"))
                answer.await()
                pairing.awaitSession(1).close()
                models.awaitModel<LoginScreenModel> { it.joiningServer == null && !it.isInputLocked }.run {
                    serverUrl shouldBe "https://entered"
                    shownCode shouldBe NEARBY_CODE
                }
                pairing.client.core.serverUrl shouldBe "https://test.local"
            }
        }

        test("signing in with a phone can be cancelled") {
            val pairing = Pairing()
            pairing.validation = ServerValidation.INVALID
            present({ pairing.model() }) { models ->
                val answer = async { pairing.nearby.receiver.await()("https://told.local") }
                pairing.awaitSession(1).send(PairingMessage.Started("code"))
                answer.await()
                models.awaitModel<LoginScreenModel> { it.joiningServer != null }.onCancelJoining()
                models.awaitModel<LoginScreenModel> { it.joiningServer == null && !it.isInputLocked }.shownCode shouldBe NEARBY_CODE
            }
        }

        test("the phone is told when the server can't be reached") {
            val pairing = Pairing()
            pairing.validation = ServerValidation.INVALID
            present({ pairing.model() }) { models ->
                val answer = async { pairing.nearby.receiver.await()("https://told.local") }
                pairing.awaitSession(1).fail()
                answer.await() shouldBe NearbyPairingAnswer.ServerUnreachable
                models.awaitModel<LoginScreenModel> { it.joiningServer == null && !it.isInputLocked }
            }
        }

        test("a device with a server doesn't wait for phones") {
            val pairing = Pairing()
            present({ pairing.model() }) { models ->
                pairing.awaitSession(1).send(PairingMessage.Started("code"))
                models.awaitModel<LoginScreenModel> { it.shownCode == "code" }.nearbyCode shouldBe null
                pairing.nearby.receiver.isCompleted shouldBe false
            }
        }

        test("a new code doesn't come with the error of an earlier attempt") {
            val pairing = Pairing()
            present({ pairing.model() }) { models ->
                // Without an answer for it, the request fails.
                models.awaitModel<LoginScreenModel> { true }.onSubmitLogin()
                models.awaitModel<LoginScreenModel> { it.loginError != null }.onRestartPairing()
                models.awaitModel<LoginScreenModel> { it.loginError == null }
            }
        }

        test("signing in with the password is possible after pairing has failed") {
            val pairing = Pairing()
            present({ pairing.model() }) { models ->
                pairing.awaitSession(1).send(PairingMessage.Started("code"))
                // Without an answer for it, the request of the scanned code fails.
                pairing.awaitSession(1).send(PairingMessage.Authorized("code", "secret", "id"))
                models.awaitModel<LoginScreenModel> { it.pairingExpired }.isInputLocked shouldBe false
            }
        }

        test("a code is asked for after the right password, and sent with it") {
            val login = Pairing()
            val wrong = CreateSessionResponse.PasswordError.INCORRECT

            fun answer(
                codeError: CodeError?,
                retryAfterSeconds: Int? = null,
            ) {
                val error = CreateSessionResponse.Error(null, wrong, retryAfterSeconds = retryAfterSeconds, codeError = codeError)
                login.server.bodies[LOGIN] = { encode(error) }
            }
            answer(CodeError.REQUIRED)
            present({ login.model() }) { models ->
                val start = models.awaitModel<LoginScreenModel>()
                start.onUsernameChanged("user")
                start.onPasswordChanged("password")
                start.onSubmitLogin()
                val asked = models.awaitModel<LoginScreenModel> { it.needsCode && it.state == State.IDLE }
                asked.loginError shouldBe null

                answer(CodeError.INCORRECT)
                asked.onCodeChanged("123456")
                asked.onSubmitLogin()
                val refused = models.awaitModel<LoginScreenModel> { it.loginError != null }
                refused.needsCode shouldBe true
                refused.loginError?.message shouldBe "Incorrect code. Each code only works once."

                answer(CodeError.INCORRECT, retryAfterSeconds = 30)
                refused.onSubmitLogin()
                models
                    .awaitModel<LoginScreenModel> { it.loginError?.retryAfterSeconds != null }
                    .loginError
                    ?.message shouldBe "Too many incorrect codes. Try again in a minute."

                // The password was changed since.
                answer(null)
                refused.onSubmitLogin()
                val restarted = models.awaitModel<LoginScreenModel> { it.loginError != null && !it.needsCode }
                restarted.loginError?.message shouldBe "Incorrect username or password."
                restarted.code shouldBe ""

                answer(CodeError.REQUIRED)
                restarted.onSubmitLogin()
                models.awaitModel<LoginScreenModel> { it.needsCode && it.state == State.IDLE }.onCancelCode()
                models.awaitModel<LoginScreenModel> { !it.needsCode && it.state == State.IDLE }.run {
                    password shouldBe "password"
                    code shouldBe ""
                }
            }
            login.server.requests
                .filter { it.url.encodedPath == LOGIN }
                .map { json.decodeFromString<CreateSessionBody>((it.body as TextContent).text).code } shouldBe
                listOf(null, "123456", "123456", "123456", null)
        }

        test("an expired code doesn't interrupt signing in with the password") {
            val pairing = Pairing()
            val response = CompletableDeferred<String>()
            pairing.server.bodies[LOGIN] = { response.await() }
            present({ pairing.model() }) { models ->
                val session = pairing.awaitSession(1)
                session.send(PairingMessage.Started("code"))
                models.awaitModel<LoginScreenModel>().onSubmitLogin()
                models.awaitModel<LoginScreenModel> { it.state == State.AUTHENTICATING }
                session.close()
                models.awaitModel<LoginScreenModel> { it.pairingExpired }.state shouldBe State.AUTHENTICATING
            }
        }
    })

private fun encode(response: CreateSessionResponse): String = json.encodeToString(response)

private class Pairing {
    val server = FakeServer(signedIn = false)
    val completed = CompletableDeferred<Unit>()
    val nearby = FakeNearbyPairing()
    val client = server.client()
    var serverUrl by mutableStateOf("https://test.local")
    var validation by mutableStateOf(ServerValidation.VALID)
    private val sessions = List(2) { CompletableDeferred<PairingSession>() }
    private val remaining = CopyOnWriteArrayList(sessions)

    init {
        server.sockets["/api/ws/users/pair"] = { PairingSession().also { remaining.removeFirst().complete(it) } }
    }

    private val presenter = LoginScreenPresenter(client, nearby)

    @Composable
    fun model(): LoginScreenModel =
        presenter.model(
            LoginScreenProps(
                supportsPairing = true,
                serverUrl = serverUrl,
                onServerUrlChange = { serverUrl = it },
                onLoginComplete = { completed.complete(Unit) },
                serverValidation = validation,
                authSubProps = AuthSubProps(hasInternalAuth = true, oidcProvider = null, onStartOidcAuth = null),
            ),
        )

    suspend fun awaitSession(number: Int): PairingSession = sessions[number - 1].await()
}

/** The side of the server. */
private class PairingSession : FakeSocket() {
    suspend fun send(message: PairingMessage) = incoming.send(Frame.Text(json.encodeToString(message)))

    fun fail() {
        incoming.close(IOException("The connection was lost"))
    }

    fun close() {
        incoming.close()
    }
}
