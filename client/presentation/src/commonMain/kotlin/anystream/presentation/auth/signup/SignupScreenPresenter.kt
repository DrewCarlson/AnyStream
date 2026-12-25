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
package anystream.presentation.auth.signup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.ServerValidation
import anystream.models.api.CreateUserResponse
import anystream.models.api.OidcLoginError
import anystream.presentation.auth.AuthSubProps
import anystream.presentation.auth.NearbyServers
import anystream.presentation.auth.signup.SignupScreenModel.State
import anystream.presentation.core.Presenter
import anystream.presentation.core.rememberEventTrigger
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

data class SignupScreenProps(
    val inviteCode: String?,
    val serverUrl: String,
    val nearbyServers: NearbyServers = NearbyServers(),
    val onServerUrlChange: (String) -> Unit,
    val onSignupComplete: () -> Unit,
    val serverValidation: ServerValidation,
    val authSubProps: AuthSubProps,
)

@SingleIn(AppScope::class)
@Inject
class SignupScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<SignupScreenProps, SignupScreenModel> {
    @Composable
    override fun model(props: SignupScreenProps): SignupScreenModel {
        val scope = rememberCoroutineScope()
        var username by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var inviteCode by remember { mutableStateOf(props.inviteCode) }
        var signupError by remember { mutableStateOf<CreateUserResponse.Error?>(null) }
        var state by remember { mutableStateOf(State.IDLE) }

        val isCompletingOidc = props.authSubProps.isCompletingOidc

        val signupTrigger = scope.rememberEventTrigger(props) {
            if (state != State.IDLE || isCompletingOidc || props.serverValidation != ServerValidation.VALID) {
                return@rememberEventTrigger
            }
            signupError = null
            props.authSubProps.onClearOidcError()
            if (username.isBlank() || password.isBlank()) {
                signupError = CreateUserResponse.Error(
                    usernameError = CreateUserResponse.UsernameError.BLANK.takeIf { username.isBlank() },
                    passwordError = CreateUserResponse.PasswordError.BLANK.takeIf { password.isBlank() },
                )
                return@rememberEventTrigger
            }
            state = State.AUTHENTICATING
            try {
                when (val result = client.user.createUser(username, password, inviteCode?.trim()?.ifEmpty { null })) {
                    is CreateUserResponse.Success -> {
                        state = State.AUTHENTICATED
                        props.onSignupComplete()
                    }

                    is CreateUserResponse.Error -> {
                        state = State.IDLE
                        signupError = result
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e.printStackTrace()
                state = State.IDLE
                signupError = CreateUserResponse.Error()
            }
        }

        return SignupScreenModel(
            serverUrl = props.serverUrl,
            nearbyServers = props.nearbyServers,
            username = username,
            password = password,
            inviteCode = inviteCode.orEmpty(),
            state = if (isCompletingOidc && state == State.IDLE) State.AUTHENTICATING else state,
            serverValidation = props.serverValidation,
            signupError = signupError,
            oidcError = props.authSubProps.oidcError?.takeUnless { it == OidcLoginError.CANCELLED },
            isInviteCodeLocked = !props.inviteCode.isNullOrBlank(),
            onServerUrlChanged = props.onServerUrlChange,
            onUsernameChanged = { username = it },
            onPasswordChanged = { password = it },
            onInviteCodeChanged = { inviteCode = it },
            onSubmitSignup = signupTrigger::trigger,
        )
    }
}
