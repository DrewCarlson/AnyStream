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

import anystream.models.ServerValidation
import anystream.models.api.CreateUserResponse
import anystream.models.api.OidcLoginError
import anystream.presentation.auth.AuthScreenModel
import anystream.presentation.auth.NearbyServers
import anystream.presentation.auth.serverUrlProblem

data class SignupScreenModel(
    val serverUrl: String = "",
    val nearbyServers: NearbyServers = NearbyServers(),
    val username: String = "",
    val password: String = "",
    val inviteCode: String = "",
    val state: State = State.IDLE,
    val serverValidation: ServerValidation = ServerValidation.VALIDATING,
    val signupError: CreateUserResponse.Error? = null,
    /** Of a login that was started before the user came here. */
    val oidcError: OidcLoginError? = null,
    val isInviteCodeLocked: Boolean = false,
    // events
    val onServerUrlChanged: (String) -> Unit = {},
    val onUsernameChanged: (String) -> Unit = {},
    val onPasswordChanged: (String) -> Unit = {},
    val onInviteCodeChanged: (String) -> Unit = {},
    val onSubmitSignup: () -> Unit = {},
) : AuthScreenModel {
    val isInputLocked: Boolean = state != State.IDLE
    val isServerUrlValid: Boolean = serverValidation == ServerValidation.VALID
    val serverUrlError: String? = serverUrlProblem(serverUrl).takeIf {
        serverUrl.isNotBlank() &&
            serverValidation == ServerValidation.INVALID
    }

    enum class State {
        IDLE,
        AUTHENTICATING,
        AUTHENTICATED,
    }
}
