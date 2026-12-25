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
package anystream.screens.auth

import androidx.compose.runtime.Composable
import anystream.models.api.OidcLoginError
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.attributes.value
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLInputElement

/** Browsers and password managers only offer to save what is sent with a form. */
@Composable
fun AuthForm(
    isEnabled: Boolean,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) {
    Form(attrs = {
        classes("as-auth-form")
        onSubmit {
            it.preventDefault()
            if (isEnabled) onConfirm()
        }
    }) { content() }
}

/** @param autoComplete what the browser may fill in, as in the HTML attribute. */
@Composable
fun AuthField(
    label: String,
    value: String,
    icon: String,
    onChange: (String) -> Unit,
    autoComplete: String,
    type: InputType<String> = InputType.Text,
    disabled: Boolean = false,
    autoFocus: Boolean = false,
    hint: String? = null,
    extraAttrs: AttrsScope<HTMLInputElement>.() -> Unit = {},
) {
    Label(attrs = { classes("as-auth-field-label-wrapper") }) {
        Div({ classes("as-auth-field-label") }) { Text(label) }
        Div({ classes("as-auth-field") }) {
            I({ classes("bi", icon, "as-auth-field-icon") })
            Input(type) {
                value(value)
                attr("autocomplete", autoComplete)
                if (disabled) disabled()
                if (autoFocus) {
                    // The attribute only works while the browser loads the page.
                    ref {
                        it.focus()
                        onDispose { }
                    }
                }
                classes("as-auth-field-input")
                onInput { onChange(it.value) }
                extraAttrs()
            }
        }
        if (hint != null) {
            Div({ classes("as-auth-field-hint") }) { Text(hint) }
        }
    }
}

@Composable
fun AuthPrimaryButton(
    label: String,
    disabled: Boolean = false,
) {
    Button(attrs = {
        type(ButtonType.Submit)
        classes("as-auth-primary")
        if (disabled) disabled()
    }) { Text(label) }
}

@Composable
fun AuthOidcButton(
    providerName: String,
    onClick: () -> Unit,
) {
    Button(attrs = {
        type(ButtonType.Button)
        classes("as-auth-oidc")
        onClick { onClick() }
    }) {
        I({ classes("bi", "bi-shield-lock") })
        Span({ classes("ms-2") }) { Text("Continue with $providerName") }
    }
}

/** Under the [AuthOidcButton]. */
@Composable
fun AuthOidcError(error: OidcLoginError) {
    Div({ classes("as-auth-oidc-error") }) {
        if (error == OidcLoginError.CANCELLED) {
            Div({
                classes("as-auth-field-hint")
                attr("role", "status")
            }) { Text(error.message) }
        } else {
            AuthErrorBanner(error.message)
        }
    }
}

@Composable
fun AuthDivider() {
    Div({ classes("as-auth-divider") }) {
        Div({ classes("as-auth-divider-line") })
        Span { Text("or") }
        Div({ classes("as-auth-divider-line") })
    }
}

@Composable
fun AuthErrorBanner(message: String) {
    Div({
        classes("as-auth-error")
        attr("role", "alert")
    }) {
        I({ classes("bi", "bi-exclamation-triangle") })
        Span({ classes("ms-2") }) { Text(message) }
    }
}

@Composable
fun AuthLink(
    text: String,
    onClick: () -> Unit,
) {
    Button({
        type(ButtonType.Button)
        classes("as-auth-link")
        onClick { onClick() }
    }) { Text(text) }
}
