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
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AuthProviderType
import anystream.models.api.CreateSessionResponse
import anystream.models.api.OidcLoginError
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AppUiProps
import anystream.presentation.app.AuthState
import anystream.presentation.auth.OidcLaunchResult
import anystream.presentation.auth.OidcLauncher
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.LoginScreenModel.State
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow

private const val SESSION = "/api/users/session/oidc"
private val COMPLETE = OidcLaunchResult.LoginComplete("code", "verifier", isNewUser = false)

class OidcScreenTest :
    FunSpec({
        suspend fun StateFlow<Any>.awaitLogin(predicate: (LoginScreenModel) -> Boolean = { true }): LoginScreenModel =
            awaitModel<AppUiModel> { model -> (model.screen as? LoginScreenModel)?.let(predicate) == true }.screen as LoginScreenModel

        fun presentLogin(
            server: FakeServer,
            launcher: FakeLauncher = FakeLauncher(),
            block: suspend (StateFlow<Any>, FakeLauncher) -> Unit,
        ) {
            val presenter = appUiPresenter(server, oidcLauncher = launcher)
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed, serverUrl = "https://test.local")) }) { models ->
                models.awaitModel<AppUiModel>().navigate(Routes.Login)
                models.awaitLogin { it.onOidcLogin != null }
                block(models, launcher)
            }
        }

        test("an error of the provider is shown until the next attempt") {
            presentLogin(fakeServer()) { models, launcher ->
                launcher.results.send(OidcLaunchResult.LoginFailed(OidcLoginError.NOT_ALLOWED))
                val failed = models.awaitLogin { it.oidcError != null }
                failed.oidcError shouldBe OidcLoginError.NOT_ALLOWED
                failed.isInputLocked shouldBe false

                failed.onOidcLogin?.invoke()
                models.awaitLogin { it.oidcError == null }
                launcher.launches shouldBe 1
            }
        }

        test("signing in another way removes the error") {
            presentLogin(fakeServer()) { models, launcher ->
                launcher.results.send(OidcLaunchResult.LoginFailed(OidcLoginError.FAILED))
                models.awaitLogin { it.oidcError != null }.onSubmitLogin()
                models.awaitLogin { it.oidcError == null }
            }
        }

        test("a code that the server refuses has expired") {
            val server = fakeServer()
            server.bodies[SESSION] = { "" }
            server.statuses[SESSION] = HttpStatusCode.Forbidden
            presentLogin(server) { models, launcher ->
                launcher.results.send(COMPLETE)
                models.awaitLogin { it.oidcError == OidcLoginError.EXPIRED && !it.isInputLocked }
            }
        }

        test("the server can fail or be unreachable while a login is completed") {
            val server = fakeServer()
            presentLogin(server) { models, launcher ->
                launcher.results.send(COMPLETE)
                models.awaitLogin { it.oidcError == OidcLoginError.FAILED && !it.isInputLocked }

                server.bodies[SESSION] = { error("Unreachable") }
                launcher.results.send(COMPLETE)
                models.awaitLogin { it.oidcError == OidcLoginError.SERVER_UNREACHABLE && !it.isInputLocked }
            }
        }

        test("nothing can be entered while a login is completed") {
            val server = fakeServer()
            val response = CompletableDeferred<String>()
            server.bodies[SESSION] = { response.await() }
            presentLogin(server) { models, launcher ->
                launcher.results.send(COMPLETE)
                models.awaitLogin { it.state == State.AUTHENTICATING }.isInputLocked shouldBe true
                val success = CreateSessionResponse.Success(UserPublic(UserId("id"), "drew", "drew"), emptySet())
                response.complete(json.encodeToString<CreateSessionResponse>(success))
                models.awaitModel<AppUiModel> { it.screen !is LoginScreenModel }
            }
        }

        test("an error is also shown when the user went on to create an account") {
            presentLogin(fakeServer()) { models, launcher ->
                models.awaitModel<AppUiModel>().navigate(Routes.SignUp)
                models.awaitModel<AppUiModel> { it.screen is SignupScreenModel }
                launcher.results.send(OidcLaunchResult.LoginFailed(OidcLoginError.ACCOUNT_DISABLED))
                models.awaitModel<AppUiModel> {
                    (it.screen as? SignupScreenModel)?.oidcError == OidcLoginError.ACCOUNT_DISABLED
                }
            }
        }
    })

private fun fakeServer() =
    FakeServer(signedIn = false).apply {
        bodies["/api/users/auth-types"] = {
            json.encodeToString(listOf<AuthProviderType>(AuthProviderType.Internal, AuthProviderType.Oidc("Provider")))
        }
    }

private class FakeLauncher : OidcLauncher {
    val results = Channel<OidcLaunchResult>(Channel.UNLIMITED)
    var launches = 0

    override fun observeOidcResult(): Flow<OidcLaunchResult> = results.receiveAsFlow()

    override fun launchOidcLogin() {
        launches++
    }

    override fun onAuthResult(urlString: String): Boolean = false

    override fun clearAuthResult(urlString: String): String = urlString
}
