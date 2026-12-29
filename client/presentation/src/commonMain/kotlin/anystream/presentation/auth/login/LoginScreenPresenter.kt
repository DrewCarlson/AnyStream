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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.pairing.NearbyPairing
import anystream.client.pairing.NearbyPairingAnswer
import anystream.models.ServerValidation
import anystream.models.api.CreateSessionResponse
import anystream.models.api.CreateSessionResponse.CodeError
import anystream.models.api.PairingLink
import anystream.models.api.PairingMessage
import anystream.presentation.auth.AuthSubProps
import anystream.presentation.auth.NearbyServers
import anystream.presentation.auth.login.LoginScreenModel.State
import anystream.presentation.core.Presenter
import anystream.presentation.core.rememberEventTrigger
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** For getting a code from the server. Not longer, as the phone waits for it. */
private val JOIN_TIMEOUT = 25.seconds

/** Until somebody has confirmed it on the phone, the server usually ends the code before. */
private val CONFIRM_TIMEOUT = 4.minutes

data class LoginScreenProps(
    val supportsPairing: Boolean,
    val serverUrl: String,
    val linkedServer: String? = null,
    val nearbyServers: NearbyServers = NearbyServers(),
    val onServerUrlChange: (String) -> Unit,
    val onLoginComplete: () -> Unit,
    val serverValidation: ServerValidation,
    val authSubProps: AuthSubProps,
)

@SingleIn(AppScope::class)
@Inject
class LoginScreenPresenter(
    private val client: AnyStreamClient,
    private val nearbyPairing: NearbyPairing,
) : Presenter<LoginScreenProps, LoginScreenModel> {
    @Composable
    override fun model(props: LoginScreenProps): LoginScreenModel {
        val scope = rememberCoroutineScope()
        var username by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var needsCode by remember(props.serverUrl) { mutableStateOf(false) }
        var code by remember(props.serverUrl) { mutableStateOf("") }
        var pairingCode by remember { mutableStateOf<String?>(null) }
        var isScanned by remember { mutableStateOf(false) }
        var pairingDeclined by remember { mutableStateOf(false) }
        var pairingExpired by remember { mutableStateOf(false) }
        var pairingFailed by remember { mutableStateOf(false) }
        var pairingRestartNonce by remember { mutableIntStateOf(0) }
        var loginError by remember { mutableStateOf<CreateSessionResponse.Error?>(null) }
        var state by remember { mutableStateOf(State.IDLE) }

        var nearbyCode by remember { mutableStateOf<String?>(null) }
        var joiningServer by remember { mutableStateOf<String?>(null) }
        var joining by remember { mutableStateOf<Job?>(null) }
        val currentProps by rememberUpdatedState(props)

        val isCompletingOidc = props.authSubProps.isCompletingOidc

        /** The rest of the screen doesn't get to know the server before the user is signed in, as anybody with the code can send one. */
        fun join(
            serverUrl: String,
            answer: CompletableDeferred<NearbyPairingAnswer>,
        ) = scope.launch {
            if (state != State.IDLE || currentProps.authSubProps.isCompletingOidc) {
                answer.complete(NearbyPairingAnswer.Busy)
                return@launch
            }
            state = State.AUTHENTICATING
            joiningServer = serverUrl
            joining = coroutineContext.job
            loginError = null
            currentProps.authSubProps.onClearOidcError()
            val timeout = launch {
                delay(JOIN_TIMEOUT)
                if (!answer.isCompleted) joining?.cancel()
            }
            try {
                val result = withTimeoutOrNull(CONFIRM_TIMEOUT) {
                    client.user.joinServer(serverUrl) {
                        isScanned = true
                        answer.complete(NearbyPairingAnswer.Waiting(it))
                    }
                }
                if (result is CreateSessionResponse.Success) {
                    state = State.AUTHENTICATED
                    currentProps.onLoginComplete()
                } else {
                    loginError = result as? CreateSessionResponse.Error
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // The phone is told below, or the next code is shown.
            } finally {
                timeout.cancel()
                answer.complete(NearbyPairingAnswer.ServerUnreachable)
                joiningServer = null
                isScanned = false
                if (state == State.AUTHENTICATING) state = State.IDLE
            }
        }
        // Once a server is known, its own codes are shown.
        val isWaitingForServer = props.supportsPairing && props.serverValidation == ServerValidation.INVALID
        LaunchedEffect(isWaitingForServer) {
            if (!isWaitingForServer) return@LaunchedEffect
            try {
                nearbyPairing
                    .codes { serverUrl ->
                        val answer = CompletableDeferred<NearbyPairingAnswer>()
                        // Also when the screen was closed.
                        join(serverUrl, answer).invokeOnCompletion { answer.complete(NearbyPairingAnswer.ServerUnreachable) }
                        answer.await()
                    }.collect { nearbyCode = it }
            } finally {
                nearbyCode = null
            }
        }

        val loginTrigger = scope.rememberEventTrigger(props) {
            // A code only works once, so it must not be sent twice.
            if (state != State.IDLE || isCompletingOidc) return@rememberEventTrigger
            if (props.serverValidation != ServerValidation.VALID || (needsCode && code.isBlank())) return@rememberEventTrigger
            state = State.AUTHENTICATING
            props.authSubProps.onClearOidcError()
            loginError = null
            try {
                when (val result = client.user.login(username, password, code = code.takeIf { needsCode })) {
                    is CreateSessionResponse.Success -> {
                        state = State.AUTHENTICATED
                        props.onLoginComplete()
                    }

                    is CreateSessionResponse.Error -> {
                        state = State.IDLE
                        // Asking for a code is no error.
                        loginError = result.takeIf { needsCode || it.codeError != CodeError.REQUIRED }
                        val asksForCode = result.codeError != null || (needsCode && result.retryAfterSeconds != null)
                        if (!asksForCode) code = ""
                        needsCode = asksForCode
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
            pairingCode = null
            isScanned = false
            pairingDeclined = false
            pairingExpired = false
            pairingFailed = false
            if (!props.supportsPairing || props.serverValidation != ServerValidation.VALID) return@LaunchedEffect
            var hadCode = false
            var isPairing = false
            try {
                client.user.createPairingSession().collect { message ->
                    when (message) {
                        // waiting for remote pairing
                        PairingMessage.Idle -> {}

                        is PairingMessage.Started -> {
                            val code = message.pairingCode
                            pairingCode = if (message.acceptsLinks) PairingLink.textFor(code, props.serverUrl) else code
                            hadCode = true
                        }

                        PairingMessage.Scanned -> {
                            isScanned = true
                        }

                        is PairingMessage.Authorized -> {
                            isPairing = true
                            state = State.AUTHENTICATING
                            loginError = null
                            props.authSubProps.onClearOidcError()
                            val result = client.user
                                .createPairedSession(
                                    pairingCode = message.pairingCode,
                                    secret = message.secret,
                                )

                            when (result) {
                                is CreateSessionResponse.Success -> {
                                    state = State.AUTHENTICATED
                                    props.onLoginComplete()
                                }

                                is CreateSessionResponse.Error -> {
                                    loginError = result
                                }
                            }
                        }

                        PairingMessage.Failed -> {
                            pairingCode = null
                        }

                        PairingMessage.Declined -> {
                            pairingCode = null
                            pairingDeclined = true
                        }
                    }
                }
            } catch (_: Exception) {
                // Another server was entered or the screen was closed.
                currentCoroutineContext().ensureActive()
            } finally {
                // Signing in with the password can still be running.
                if (isPairing && state == State.AUTHENTICATING) state = State.IDLE
            }
            if (state == State.AUTHENTICATED) return@LaunchedEffect
            pairingCode = null
            isScanned = false
            pairingExpired = hadCode && !pairingDeclined
            pairingFailed = !hadCode
        }

        return LoginScreenModel(
            serverUrl = props.serverUrl,
            linkedServer = props.linkedServer,
            nearbyServers = props.nearbyServers,
            username = username,
            password = password,
            needsCode = needsCode,
            code = code,
            pairingCode = pairingCode,
            nearbyCode = nearbyCode,
            joiningServer = joiningServer,
            isScanned = isScanned,
            pairingExpired = pairingExpired,
            pairingDeclined = pairingDeclined,
            pairingFailed = pairingFailed,
            loginError = loginError,
            state = if (isCompletingOidc && state == State.IDLE) State.AUTHENTICATING else state,
            serverValidation = props.serverValidation,
            hasInternalAuth = props.authSubProps.hasInternalAuth,
            oidcProviderName = props.authSubProps.oidcProvider?.providerName,
            oidcError = props.authSubProps.oidcError,
            supportsPairing = props.supportsPairing,
            onUsernameChanged = { username = it },
            onPasswordChanged = { password = it },
            onCodeChanged = { code = it },
            onCancelCode = {
                needsCode = false
                code = ""
                loginError = null
            },
            onServerUrlChanged = props.onServerUrlChange,
            onSubmitLogin = loginTrigger::trigger,
            onOidcLogin = props.authSubProps.onStartOidcAuth,
            onCancelJoining = { joining?.cancel() },
            onRestartPairing = {
                loginError = null
                pairingRestartNonce += 1
            },
        )
    }
}
