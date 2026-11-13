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

import anystream.client.json
import anystream.models.ServerValidation
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateUserBody
import anystream.models.api.CreateUserResponse
import anystream.models.api.CreateUserResponse.ErrorReason
import anystream.models.api.CreateUserResponse.PasswordError
import anystream.models.api.CreateUserResponse.UsernameError
import anystream.presentation.auth.AuthSubProps
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.auth.signup.SignupScreenModel.State
import anystream.presentation.auth.signup.SignupScreenPresenter
import anystream.presentation.auth.signup.SignupScreenProps
import anystream.presentation.auth.signup.generalMessage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow

class SignupScreenPresenterTest :
    FunSpec({
        test("signs up with the trimmed invite code") {
            val server = FakeServer()
            val response = CompletableDeferred<String>()
            server.bodies["/api/users"] = { response.await() }
            val completed = CompletableDeferred<Unit>()

            presentSignup(server, onSignupComplete = { completed.complete(Unit) }) { models ->
                models.fill(username = "drew", password = "password", inviteCode = " code ")
                models.value().onSubmitSignup()
                models.awaitModel<SignupScreenModel> { it.state == State.AUTHENTICATING }.isInputLocked shouldBe true
                response.complete(
                    encode(CreateUserResponse.Success(UserPublic(UserId("id"), "drew", "drew"), emptySet())),
                )
                completed.await()
                models.awaitModel<SignupScreenModel> { it.state == State.AUTHENTICATED }
            }

            server.signupBody() shouldBe CreateUserBody("drew", "password", "code")
        }

        test("a typed invite code can still be edited, one from a link can't") {
            presentSignup(FakeServer()) { models ->
                models.value().onInviteCodeChanged("c")
                models.awaitModel<SignupScreenModel> { it.inviteCode == "c" }.isInviteCodeLocked shouldBe false
            }
            presentSignup(FakeServer(), inviteCode = "code") { models ->
                models.value().inviteCode shouldBe "code"
                models.value().isInviteCodeLocked shouldBe true
            }
        }

        test("blank fields are reported without asking the server") {
            val server = FakeServer()
            presentSignup(server) { models ->
                models.value().onSubmitSignup()
                models.awaitModel<SignupScreenModel> { it.signupError != null }.signupError shouldBe
                    CreateUserResponse.Error(UsernameError.BLANK, PasswordError.BLANK)
            }
            server.requests.none { it.url.encodedPath == "/api/users" } shouldBe true
        }

        test("shows why the server refused and clears it on the next attempt") {
            val server = FakeServer()
            val refused = CreateUserResponse.Error(reason = ErrorReason.SignupDisabled)
            server.bodies["/api/users"] = { encode(refused) }
            presentSignup(server) { models ->
                models.fill(username = "drew", password = "password")
                models.value().onSubmitSignup()
                val failed = models.awaitModel<SignupScreenModel> { it.signupError != null && it.state == State.IDLE }
                failed.signupError shouldBe refused

                server.bodies["/api/users"] = { CompletableDeferred<String>().await() }
                failed.onSubmitSignup()
                models.awaitModel<SignupScreenModel> { it.state == State.AUTHENTICATING }.signupError shouldBe null
            }
        }

        test("a failed request is reported and can be repeated") {
            presentSignup(FakeServer()) { models ->
                models.fill(username = "drew", password = "password")
                models.value().onSubmitSignup()
                val failed = models.awaitModel<SignupScreenModel> { it.signupError != null }
                failed.signupError?.generalMessage.shouldNotBeNull()
                models.awaitModel<SignupScreenModel> { it.state == State.IDLE }
            }
        }

        test("nothing is sent before the server address is verified") {
            val server = FakeServer()
            presentSignup(server, serverValidation = ServerValidation.INVALID) { models ->
                models.fill(username = "drew", password = "password")
                models.value().onSubmitSignup()
                models.value().state shouldBe State.IDLE
            }
            server.requests.none { it.url.encodedPath == "/api/users" } shouldBe true
        }
    })

private suspend fun presentSignup(
    server: FakeServer,
    inviteCode: String? = null,
    serverValidation: ServerValidation = ServerValidation.VALID,
    onSignupComplete: () -> Unit = {},
    block: suspend (StateFlow<Any>) -> Unit,
) {
    val presenter = SignupScreenPresenter(server.client())
    val props = SignupScreenProps(
        inviteCode = inviteCode,
        serverUrl = "https://test.local",
        onServerUrlChange = {},
        onSignupComplete = onSignupComplete,
        serverValidation = serverValidation,
        authSubProps = AuthSubProps(hasInternalAuth = true, oidcProvider = null, onStartOidcAuth = null),
    )
    present({ presenter.model(props) }, block)
}

private fun StateFlow<Any>.value() = value as SignupScreenModel

private suspend fun StateFlow<Any>.fill(
    username: String,
    password: String,
    inviteCode: String = "",
) {
    value().onUsernameChanged(username)
    value().onPasswordChanged(password)
    value().onInviteCodeChanged(inviteCode)
    awaitModel<SignupScreenModel> {
        it.username == username && it.password == password && it.inviteCode == inviteCode
    }
}

private fun FakeServer.signupBody(): CreateUserBody {
    val request = requests.single { it.url.encodedPath == "/api/users" }
    return json.decodeFromString((request.body as TextContent).text)
}

private fun encode(response: CreateUserResponse): String = json.encodeToString(response)
