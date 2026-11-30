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
import anystream.models.ServerValidation
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateSessionResponse
import anystream.models.api.PairingMessage
import anystream.presentation.auth.AuthSubProps
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.LoginScreenModel.State
import anystream.presentation.auth.login.LoginScreenPresenter
import anystream.presentation.auth.login.LoginScreenProps
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketExtension
import io.ktor.websocket.WebSocketSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext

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
    var validation by mutableStateOf(ServerValidation.VALID)
    private val sessions = List(2) { CompletableDeferred<PairingSession>() }
    private val remaining = CopyOnWriteArrayList(sessions)

    init {
        server.sockets["/api/ws/users/pair"] = { PairingSession().also { remaining.removeFirst().complete(it) } }
    }

    private val presenter = LoginScreenPresenter(server.client())

    @Composable
    fun model(): LoginScreenModel =
        presenter.model(
            LoginScreenProps(
                supportsPairing = true,
                serverUrl = "https://test.local",
                onServerUrlChange = {},
                onLoginComplete = { completed.complete(Unit) },
                serverValidation = validation,
                authSubProps = AuthSubProps(hasInternalAuth = true, oidcProvider = null, onStartOidcAuth = null),
            ),
        )

    suspend fun awaitSession(number: Int): PairingSession = sessions[number - 1].await()
}

/** The side of the server. */
private class PairingSession : WebSocketSession {
    override val coroutineContext: CoroutineContext = Dispatchers.Unconfined + Job()
    override val incoming = Channel<Frame>(Channel.UNLIMITED)
    override val outgoing = Channel<Frame>(Channel.UNLIMITED)
    override val extensions: List<WebSocketExtension<*>> = emptyList()
    override var masking = false
    override var maxFrameSize = Long.MAX_VALUE

    suspend fun send(message: PairingMessage) = incoming.send(Frame.Text(json.encodeToString(message)))

    fun fail() {
        incoming.close(IOException("The connection was lost"))
    }

    fun close() {
        incoming.close()
    }

    override suspend fun flush() = Unit

    @Deprecated("Use cancel() instead.", ReplaceWith("cancel()", "kotlinx.coroutines.cancel"))
    override fun terminate() = Unit
}
