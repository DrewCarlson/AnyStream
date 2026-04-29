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
package anystream.screens

import androidx.compose.runtime.Composable
import anystream.models.PASSWORD_LENGTH_MAX
import anystream.models.PASSWORD_LENGTH_MIN
import anystream.models.USERNAME_LENGTH_MAX
import anystream.models.USERNAME_LENGTH_MIN
import anystream.models.api.CreateUserResponse
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.auth.signup.SignupScreenModel.State
import anystream.screens.auth.*
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.*

@Composable
fun SignupScreen(model: SignupScreenModel) {
    val router = Router.current

    AuthLayout(
        headline = "Create your account",
        subtext = "Your admin invited you to this AnyStream server. " +
            "Create a profile to continue.",
        form = {
            AuthField(
                label = "Username",
                icon = "bi-person",
                value = model.username,
                onChange = model.onUsernameChanged,
                placeholder = "you@home.local",
                disabled = model.isInputLocked,
                autoFocus = true,
            )
            AuthField(
                label = "Password",
                icon = "bi-shield-lock",
                value = model.password,
                onChange = model.onPasswordChanged,
                placeholder = "••••••••",
                type = InputType.Password,
                disabled = model.isInputLocked,
                extraAttrs = {
                    onKeyDown {
                        if (it.key == "Enter") {
                            it.preventDefault()
                            if (!model.isInputLocked) model.onSubmitSignup()
                        }
                    }
                },
            )
            AuthField(
                label = "Invite code",
                icon = "bi-key",
                value = model.inviteCode,
                onChange = {
                    if (!model.isInviteCodeLocked) model.onInviteCodeChanged(it)
                },
                placeholder = "Required to join",
                disabled = model.isInputLocked || model.isInviteCodeLocked,
                hint = if (model.isInviteCodeLocked) "Invite code was provided by your link." else null,
            )

            model.signupError?.formatMessage()?.let { AuthErrorBanner(it) }

            AuthPrimaryButton(
                label = "Create account",
                disabled = model.isInputLocked,
                onClick = model.onSubmitSignup,
            )

            Div({ classes("as-auth-footer") }) {
                Text("Already have an account? ")
                AuthLink("Sign in") {
                    if (model.state == State.IDLE) router.navigate("/login")
                }
            }
        },
    )
}

private fun CreateUserResponse.Error.formatMessage(): String {
    return usernameError?.message
        ?: passwordError?.message
        ?: reason?.message
        ?: "Something went wrong creating your account."
}

private val CreateUserResponse.ErrorReason?.message: String?
    get() = when (this) {
        is CreateUserResponse.ErrorReason.MissingOidcGroup -> "Missing groups: $groups"
        CreateUserResponse.ErrorReason.SignupDisabled -> "Signup is disabled on this server."
        null -> null
    }

private val CreateUserResponse.PasswordError?.message: String?
    get() = when (this) {
        CreateUserResponse.PasswordError.BLANK -> "Password cannot be blank."
        CreateUserResponse.PasswordError.TOO_SHORT -> "Password must be at least $PASSWORD_LENGTH_MIN characters."
        CreateUserResponse.PasswordError.TOO_LONG -> "Password must be $PASSWORD_LENGTH_MAX or fewer characters."
        null -> null
    }

private val CreateUserResponse.UsernameError?.message: String?
    get() = when (this) {
        CreateUserResponse.UsernameError.BLANK -> "Username cannot be blank."
        CreateUserResponse.UsernameError.TOO_SHORT -> "Username must be at least $USERNAME_LENGTH_MIN characters."
        CreateUserResponse.UsernameError.TOO_LONG -> "Username must be $USERNAME_LENGTH_MAX or fewer characters."
        CreateUserResponse.UsernameError.ALREADY_EXISTS -> "Username already exists."
        null -> null
    }
