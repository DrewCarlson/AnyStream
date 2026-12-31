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

import anystream.models.ServerValidation
import anystream.models.api.CreateSessionResponse
import anystream.models.api.OidcLoginError
import anystream.models.api.PairingLink
import anystream.presentation.auth.AuthScreenModel
import anystream.presentation.auth.NearbyServers
import anystream.presentation.auth.serverUrlProblem

data class LoginScreenModel(
    val serverUrl: String = "",
    /** The server of a link that the user follows, which replaced what was entered before. */
    val linkedServer: String? = null,
    val nearbyServers: NearbyServers = NearbyServers(),
    val username: String = "",
    val password: String = "",
    /** The password was right, and the user has two-step login. */
    val needsCode: Boolean = false,
    val code: String = "",
    val supportsPairing: Boolean = false,
    /** What to show as a QR code. */
    val pairingCode: String? = null,
    /** For a phone in the same network, which then tells the server. */
    val nearbyCode: String? = null,
    /** The server that such a phone has told, while the user is being signed in there. */
    val joiningServer: String? = null,
    /** Somebody has scanned the code, and is asked whether to sign in this device. */
    val isScanned: Boolean = false,
    val pairingExpired: Boolean = false,
    /** Somebody has refused it. */
    val pairingDeclined: Boolean = false,
    /** No code could be loaded at all. */
    val pairingFailed: Boolean = false,
    val state: State = State.IDLE,
    val serverValidation: ServerValidation = ServerValidation.VALIDATING,
    val loginError: CreateSessionResponse.Error? = null,
    val hasInternalAuth: Boolean = false,
    val oidcProviderName: String? = null,
    val oidcError: OidcLoginError? = null,
    // events
    val onServerUrlChanged: (String) -> Unit = {},
    val onUsernameChanged: (String) -> Unit = {},
    val onPasswordChanged: (String) -> Unit = {},
    val onCodeChanged: (String) -> Unit = {},
    /** Goes back to the username and password. */
    val onCancelCode: () -> Unit = {},
    val onSubmitLogin: () -> Unit = {},
    val onOidcLogin: (() -> Unit)? = null,
    val onRestartPairing: () -> Unit = {},
    val onCancelJoining: () -> Unit = {},
) : AuthScreenModel {
    val isInputLocked: Boolean = state != State.IDLE
    val isServerUrlValid: Boolean = serverValidation == ServerValidation.VALID
    val serverUrlError: String? = serverUrlProblem(serverUrl).takeIf {
        serverUrl.isNotBlank() &&
            serverValidation == ServerValidation.INVALID
    }

    /** The one to show. While no server is known, a phone can tell it. */
    val shownCode: String? get() = if (isServerUrlValid) pairingCode else nearbyCode

    /** Whether the camera of a phone can open the code, otherwise only the app can scan it. */
    val isCodeForCameras: Boolean get() = shownCode?.let(PairingLink::parse) != null

    enum class State {
        IDLE,
        AUTHENTICATING,
        AUTHENTICATED,
        ;

        val isAuthenticating: Boolean
            get() = this == AUTHENTICATING
    }
}
