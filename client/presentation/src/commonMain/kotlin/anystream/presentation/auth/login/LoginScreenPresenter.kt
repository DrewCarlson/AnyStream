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
package anystream.presentation.auth.login

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.ServerValidation
import anystream.models.api.CreateSessionResponse
import anystream.models.api.PairingMessage
import anystream.presentation.auth.AuthSubProps
import anystream.presentation.auth.login.LoginScreenModel.State
import anystream.presentation.core.Presenter
import anystream.presentation.core.rememberEventTrigger
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onCompletion

data class LoginScreenProps(
    val supportsPairing: Boolean,
    val serverUrl: String,
    val onServerUrlChange: (String) -> Unit,
    val onLoginComplete: () -> Unit,
    val serverValidation: ServerValidation,
    val authSubProps: AuthSubProps,
)

@SingleIn(AppScope::class)
@Inject
class LoginScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<LoginScreenProps, LoginScreenModel> {
    @Composable
    override fun model(props: LoginScreenProps): LoginScreenModel {
        val scope = rememberCoroutineScope()
        var username by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var pairingCode by remember { mutableStateOf<String?>(null) }
        var pairingExpired by remember { mutableStateOf(false) }
        var pairingRestartNonce by remember { mutableIntStateOf(0) }
        var loginError by remember { mutableStateOf<CreateSessionResponse.Error?>(null) }
        var state by remember { mutableStateOf(State.IDLE) }

        val loginTrigger = scope.rememberEventTrigger(props) {
            if (state == State.IDLE && props.serverValidation != ServerValidation.VALID) {
                return@rememberEventTrigger
            }
            state = State.AUTHENTICATING
            loginError = null
            try {
                when (val result = client.user.login(username, password)) {
                    is CreateSessionResponse.Success -> {
                        state = State.AUTHENTICATED
                        props.onLoginComplete()
                    }

                    is CreateSessionResponse.Error -> {
                        state = State.IDLE
                        loginError = result
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e.printStackTrace()
                state = State.IDLE
                loginError = CreateSessionResponse.Error()
            }
        }

        LaunchedEffect(
            props.supportsPairing,
            props.serverValidation,
            pairingRestartNonce,
        ) {
            if (props.serverValidation != ServerValidation.VALID) return@LaunchedEffect
            if (!props.supportsPairing) return@LaunchedEffect
            pairingExpired = false
            var authorized = false
            client.user
                .createPairingSession()
                .catch {
                    state = State.IDLE
                    pairingExpired = true
                    pairingCode = null
                }.onCompletion {
                    if (!authorized) {
                        pairingExpired = true
                        pairingCode = null
                    }
                }.mapNotNull { message ->
                    when (message) {
                        PairingMessage.Idle -> {
                            null // waiting for remote pairing
                        }

                        is PairingMessage.Started -> {
                            pairingCode = message.pairingCode
                            pairingExpired = false
                        }

                        is PairingMessage.Authorized -> {
                            authorized = true
                            state = State.AUTHENTICATING
                            val result = client.user
                                .createPairedSession(
                                    pairingCode = message.pairingCode,
                                    secret = message.secret,
                                )

                            when (result) {
                                is CreateSessionResponse.Success -> {
                                    props.onLoginComplete()
                                }

                                is CreateSessionResponse.Error -> {
                                    state = State.IDLE
                                    loginError = result
                                }
                            }
                        }

                        PairingMessage.Failed -> {
                            state = State.IDLE
                            pairingCode = null
                            pairingExpired = true
                        }
                    }
                }.collect()
        }

        return LoginScreenModel(
            serverUrl = props.serverUrl,
            username = username,
            password = password,
            pairingCode = pairingCode,
            pairingExpired = pairingExpired,
            loginError = loginError,
            state = state,
            serverValidation = props.serverValidation,
            hasInternalAuth = props.authSubProps.hasInternalAuth,
            oidcProviderName = props.authSubProps.oidcProvider?.providerName,
            supportsPairing = props.supportsPairing,
            onUsernameChanged = { username = it },
            onPasswordChanged = { password = it },
            onServerUrlChanged = props.onServerUrlChange,
            onSubmitLogin = loginTrigger::trigger,
            onOidcLogin = props.authSubProps.onStartOidcAuth,
            onRestartPairing = {
                pairingExpired = false
                pairingCode = null
                pairingRestartNonce += 1
            },
        )
    }
}
