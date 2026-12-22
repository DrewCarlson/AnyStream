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
package anystream.presentation.auth

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.DiscoveredServer
import anystream.client.ServerDiscovery
import anystream.models.ServerValidation
import anystream.models.api.AuthProviderType
import anystream.presentation.auth.login.LoginScreenPresenter
import anystream.presentation.auth.login.LoginScreenProps
import anystream.presentation.auth.signup.SignupScreenPresenter
import anystream.presentation.auth.signup.SignupScreenProps
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.collections.filterIsInstance
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val SERVER_URL_DEBOUNCE = 500.milliseconds

/** For an address of a chosen server, when there is another one to try. */
private val SERVER_URL_TIMEOUT = 4.seconds

data class AuthScreenProps(
    val serverUrl: String,
    val linkedServer: String? = null,
    val authType: AuthScreenType,
    val inviteCode: String?,
    val onAuthComplete: (isNewUser: Boolean) -> Unit,
)

data class AuthSubProps(
    val hasInternalAuth: Boolean,
    val oidcProvider: AuthProviderType.Oidc?,
    val onStartOidcAuth: (() -> Unit)?,
)

@SingleIn(AppScope::class)
@Inject
class AuthScreenPresenter(
    private val client: AnyStreamClient,
    private val signupPresenter: SignupScreenPresenter,
    private val loginPresenter: LoginScreenPresenter,
    private val oidcLauncher: OidcLauncher,
    private val serverDiscovery: ServerDiscovery,
) : Presenter<AuthScreenProps, AuthScreenModel> {
    @Composable
    override fun model(props: AuthScreenProps): AuthScreenModel {
        // Initial check to redirect away from auth screens if session exists
        LaunchedEffect(Unit) {
            if (client.user.isAuthenticated()) {
                props.onAuthComplete(false)
            }
        }

        var serverUrl by remember(props.serverUrl) { mutableStateOf(props.serverUrl) }
        var chosenServer by remember { mutableStateOf<DiscoveredServer?>(null) }
        var replacements by remember { mutableIntStateOf(0) }
        val lastValidation by produceState(ServerValidation.VALIDATING, serverUrl, replacements) {
            val urls = chosenServer?.urls.orEmpty()
            val isChosen = serverUrl in urls
            if (serverUrl != client.core.serverUrl) {
                value = ServerValidation.VALIDATING
                if (!isChosen) delay(SERVER_URL_DEBOUNCE)
            }
            val nextUrl = if (isChosen) urls.getOrNull(urls.indexOf(serverUrl) + 1) else null
            if (nextUrl == null) {
                value = client.core.verifyAndSetServerUrl(serverUrl)
                return@produceState
            }
            val validation = withTimeoutOrNull(SERVER_URL_TIMEOUT) { client.core.verifyAndSetServerUrl(serverUrl) }
            if (validation == ServerValidation.VALID) {
                value = ServerValidation.VALID
            } else {
                // Not every address of a server can be reached from everywhere.
                serverUrl = nextUrl
                replacements++
            }
        }
        // It can still be the one of the address before, where nothing must be sent any more.
        val isOutdated = lastValidation == ServerValidation.VALID &&
            !serverUrl.trim().trimEnd('/').equals(client.core.serverUrl, ignoreCase = true)
        val serverValidation = if (isOutdated) ServerValidation.VALIDATING else lastValidation
        val onServerUrlChange = { url: String ->
            chosenServer = null
            serverUrl = url
        }
        val nearbyServers = NearbyServers(
            servers = remember { serverDiscovery.servers() },
            replacements = replacements,
            onSelect = { server ->
                chosenServer = server
                serverUrl = server.urls.first()
                replacements++
            },
        )
        val authProviders by produceState<List<AuthProviderType>?>(null, serverValidation) {
            if (serverValidation != ServerValidation.VALID) {
                value = null
                return@produceState
            }
            while (value == null) {
                value = try {
                    client.user.fetchAuthTypes()
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    null
                }
                if (value == null) {
                    delay(5.seconds)
                }
            }
        }
        val hasInternalAuth by remember {
            derivedStateOf {
                authProviders
                    ?.filterIsInstance<AuthProviderType.Internal>()
                    ?.firstOrNull() != null
            }
        }
        val oidcProvider by remember {
            derivedStateOf {
                authProviders
                    ?.filterIsInstance<AuthProviderType.Oidc>()
                    ?.firstOrNull()
            }
        }
        // Its result must not be sent to a server that was entered or linked meanwhile.
        var oidcServer by remember { mutableStateOf<String?>(null) }
        val onStartOidcAuth by produceState<(() -> Unit)?>(null, authProviders) {
            if (oidcProvider == null) return@produceState
            value = {
                oidcServer = client.core.serverUrl
                oidcLauncher.launchOidcLogin()
            }
        }
        LaunchedEffect(Unit) {
            oidcLauncher
                .observeOidcResult()
                .filterIsInstance<OidcLaunchResult.LoginComplete>() // TODO: Handle oidc error type
                .filter { oidcServer == null || oidcServer == client.core.serverUrl }
                .onEach { result ->
                    if (client.user.completeOidcAuth(result.code, result.codeVerifier)) {
                        props.onAuthComplete(result.isNewUser)
                    }
                }.collect()
        }

        return when (props.authType) {
            AuthScreenType.LOGIN -> {
                loginPresenter.model(
                    LoginScreenProps(
                        supportsPairing = true, // TODO:
                        serverUrl = serverUrl,
                        linkedServer = props.linkedServer,
                        nearbyServers = nearbyServers,
                        onServerUrlChange = onServerUrlChange,
                        onLoginComplete = { props.onAuthComplete(false) },
                        serverValidation = serverValidation,
                        authSubProps = AuthSubProps(
                            hasInternalAuth = hasInternalAuth,
                            oidcProvider = oidcProvider,
                            onStartOidcAuth = onStartOidcAuth,
                        ),
                    ),
                )
            }

            AuthScreenType.SIGNUP -> {
                signupPresenter.model(
                    SignupScreenProps(
                        inviteCode = props.inviteCode,
                        serverUrl = serverUrl,
                        nearbyServers = nearbyServers,
                        onServerUrlChange = onServerUrlChange,
                        onSignupComplete = { props.onAuthComplete(true) },
                        serverValidation = serverValidation,
                        authSubProps = AuthSubProps(
                            hasInternalAuth = hasInternalAuth,
                            oidcProvider = oidcProvider,
                            onStartOidcAuth = onStartOidcAuth,
                        ),
                    ),
                )
            }
        }
    }
}
