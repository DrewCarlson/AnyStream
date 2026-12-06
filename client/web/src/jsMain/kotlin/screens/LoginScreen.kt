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
import anystream.screens.auth.*
import anystream.util.findAppLink
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.dom.*

@Composable
fun LoginScreen(model: LoginScreenModel) {
    val router = Router.current

    AuthLayout(
        headline = "Welcome back",
        subtext = "Sign in to access your household's libraries and watch history.",
        rightPane = if (model.supportsPairing) {
            @Composable {
                AuthPairingPane(
                    code = model.pairingCode,
                    expired = model.pairingExpired,
                    failed = model.pairingFailed,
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
                                if (!model.isInputLocked) model.onSubmitLogin()
                            }
                        }
                    },
                )
                model.loginError?.let { AuthErrorBanner(it.message) }
                AuthPrimaryButton(
                    label = "Sign in",
                    disabled = model.isInputLocked,
                    onClick = model.onSubmitLogin,
                )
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
    AuthField(
        label = "Code",
        icon = "bi-shield-lock",
        value = model.code,
        onChange = model.onCodeChanged,
        disabled = model.isInputLocked,
        hint = "From your authenticator app, or one of your recovery codes.",
        extraAttrs = {
            attr("autocomplete", "one-time-code")
            // The browser only does this for the first page.
            ref {
                it.focus()
                onDispose { }
            }
            onKeyDown {
                if (it.key == "Enter") {
                    it.preventDefault()
                    if (!model.isInputLocked) model.onSubmitLogin()
                }
            }
        },
    )
    model.loginError?.let { AuthErrorBanner(it.message) }
    AuthPrimaryButton(
        label = "Sign in",
        disabled = model.isInputLocked,
        onClick = model.onSubmitLogin,
    )
    Div({ classes("as-auth-footer") }) {
        AuthLink("Back") {
            if (model.state == State.IDLE) model.onCancelCode()
        }
    }
}
