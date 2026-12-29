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
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.LoginScreenModel.State
import anystream.presentation.auth.login.message
import anystream.routing.ReturnAddress
import anystream.screens.auth.AuthDivider
import anystream.screens.auth.AuthErrorBanner
import anystream.screens.auth.AuthField
import anystream.screens.auth.AuthForm
import anystream.screens.auth.AuthLayout
import anystream.screens.auth.AuthLink
import anystream.screens.auth.AuthOidcButton
import anystream.screens.auth.AuthOidcError
import anystream.screens.auth.AuthPairingPane
import anystream.screens.auth.AuthPrimaryButton
import anystream.util.findAppLink
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text

@Composable
fun LoginScreen(model: LoginScreenModel) {
    val router = Router.current

    AuthLayout(
        headline = if (model.needsCode) "Enter your code" else "Sign in",
        subtext = "From your authenticator app, or one of your recovery codes.".takeIf { model.needsCode },
        rightPane = if (model.supportsPairing && !model.needsCode) {
            @Composable {
                AuthPairingPane(
                    code = model.pairingCode,
                    expired = model.pairingExpired,
                    failed = model.pairingFailed,
                    declined = model.pairingDeclined,
                    scanned = model.isScanned,
                    // Most are, so the text stays while there is no code.
                    isForCameras = model.pairingCode == null || model.isCodeForCameras,
                    onRestart = model.onRestartPairing,
                )
            }
        } else {
            null
        },
        form = {
            if (model.needsCode) {
                CodeForm(model)
                return@AuthLayout
            }
            if (model.hasInternalAuth) {
                AuthForm(isEnabled = !model.isInputLocked, onConfirm = model.onSubmitLogin) {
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
                        autoComplete = "current-password",
                        type = InputType.Password,
                        disabled = model.isInputLocked,
                    )
                    model.loginError?.let { AuthErrorBanner(it.message) }
                    AuthPrimaryButton("Sign in", disabled = model.isInputLocked)
                }
            } else {
                // The server can also refuse a scanned code.
                model.loginError?.let { AuthErrorBanner(it.message) }
            }

            val oidcProviderName = model.oidcProviderName
            val onOidcLogin = model.onOidcLogin
            if (oidcProviderName != null && onOidcLogin != null) {
                if (model.hasInternalAuth) AuthDivider()
                AuthOidcButton(providerName = oidcProviderName) {
                    if (model.state == State.IDLE) onOidcLogin()
                }
            }
            model.oidcError?.let { AuthOidcError(it) }

            Div({ classes("as-auth-footer") }) {
                Text("New here? ")
                AuthLink("Create an account") {
                    if (model.state == State.IDLE) router.navigate("/signup")
                }
            }
            findAppLink(ReturnAddress.current)?.let { link ->
                Div({ classes("as-auth-footer", "as-app-link") }) {
                    A(link, { classes("as-auth-link") }) { Text("Open in the app") }
                }
            }
        },
    )
}

/** After the right password of a user with two-step login. */
@Composable
private fun CodeForm(model: LoginScreenModel) {
    AuthForm(isEnabled = !model.isInputLocked, onConfirm = model.onSubmitLogin) {
        AuthField(
            label = "Code",
            icon = "bi-shield-lock",
            value = model.code,
            onChange = model.onCodeChanged,
            autoComplete = "one-time-code",
            disabled = model.isInputLocked,
            extraAttrs = {
                // The browser only does this for the first page.
                ref {
                    it.focus()
                    onDispose { }
                }
            },
        )
        model.loginError?.let { AuthErrorBanner(it.message) }
        AuthPrimaryButton("Sign in", disabled = model.isInputLocked)
    }
    Div({ classes("as-auth-footer") }) {
        AuthLink("Back") {
            if (model.state == State.IDLE) model.onCancelCode()
        }
    }
}
