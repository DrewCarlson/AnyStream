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
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.auth.signup.SignupScreenModel.State
import anystream.presentation.auth.signup.generalMessage
import anystream.presentation.auth.signup.message
import anystream.screens.auth.AuthErrorBanner
import anystream.screens.auth.AuthField
import anystream.screens.auth.AuthForm
import anystream.screens.auth.AuthLayout
import anystream.screens.auth.AuthLink
import anystream.screens.auth.AuthPrimaryButton
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text

@Composable
fun SignupScreen(model: SignupScreenModel) {
    val router = Router.current

    AuthLayout(
        headline = "Create an account",
        subtext = "Choose a username and password for this server.",
        form = {
            AuthForm(isEnabled = !model.isInputLocked, onConfirm = model.onSubmitSignup) {
                AuthField(
                    label = "Username",
                    icon = "bi-person",
                    value = model.username,
                    onChange = model.onUsernameChanged,
                    autoComplete = "username",
                    disabled = model.isInputLocked,
                    autoFocus = true,
                )
                AuthField(
                    label = "Password",
                    icon = "bi-lock",
                    value = model.password,
                    onChange = model.onPasswordChanged,
                    autoComplete = "new-password",
                    type = InputType.Password,
                    disabled = model.isInputLocked,
                )
                AuthField(
                    label = "Invite code",
                    icon = "bi-ticket-perforated",
                    value = model.inviteCode,
                    onChange = { if (!model.isInviteCodeLocked) model.onInviteCodeChanged(it) },
                    autoComplete = "off",
                    disabled = model.isInputLocked || model.isInviteCodeLocked,
                    hint = if (model.isInviteCodeLocked) {
                        "From the link you opened"
                    } else {
                        "Ask your server administrator for a code. The first account doesn't need one and becomes the administrator."
                    },
                )
                model.signupError
                    ?.run { usernameError?.message ?: passwordError?.message ?: generalMessage }
                    ?.let { AuthErrorBanner(it) }
                model.oidcError?.let { AuthErrorBanner(it.message) }
                AuthPrimaryButton("Create account", disabled = model.isInputLocked)
            }

            Div({ classes("as-auth-footer") }) {
                Text("Already have an account? ")
                AuthLink("Sign in") {
                    if (model.state == State.IDLE) router.navigate("/login")
                }
            }
        },
    )
}
