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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLogin
import anystream.models.api.ScrobbleService
import anystream.presentation.account.ScrobblingModel
import anystream.presentation.account.details
import anystream.presentation.account.warning
import anystream.screens.settings.SettingsGroup
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.ATarget
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.target
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

private const val TOKEN_PAGE = "https://listenbrainz.org/settings/"

/** Lets the user connect accounts that get what they watch or listen to. */
@Composable
internal fun ScrobblingGroup(model: ScrobblingModel) {
    if (model.connections.isEmpty()) return
    SettingsGroup("Connected accounts", hint = "What you finish or listen to is also added to your accounts there.") {
        Ul({
            classes("list-unstyled", "mb-3")
            attr("aria-label", "Connected accounts")
        }) {
            model.connections.forEach { connection ->
                key(connection.service) { ConnectionRow(model, connection) }
            }
        }
        model.error?.let { FormMessage(it, isError = true) }
        val service = model.connecting
        val login = model.login
        when {
            service == null -> Unit
            service.needsToken -> TokenForm(model, service)
            login != null -> PageLogin(model, service, login)
            else -> LoadingText()
        }
    }
}

@Composable
private fun ConnectionRow(
    model: ScrobblingModel,
    connection: ScrobbleConnection,
) {
    val service = connection.service
    SettingsRow(service.label, listOf(connection.details), problem = connection.warning) {
        if (connection.accountName == null || connection.isRejected) {
            val text = if (connection.isRejected) "Connect again" else "Connect"
            SettingsButton(text, "$text ${service.label}", isEnabled = !model.isBusy && model.connecting != service) {
                model.onConnect(service)
            }
        }
        if (connection.accountName != null) {
            SettingsButton("Disconnect", "Disconnect ${service.label}", isEnabled = !model.isBusy, isDangerous = true) {
                val lost = if (connection.waiting > 0) " What is still waiting won't be sent." else ""
                if (window.confirm("Disconnect ${service.label}?$lost")) model.onDisconnect(service)
            }
        }
    }
}

@Composable
private fun TokenForm(
    model: ScrobblingModel,
    service: ScrobbleService,
) {
    var token by remember { mutableStateOf("") }
    val canSubmit = token.isNotBlank() && !model.isBusy
    Form(attrs = {
        classes("as-settings-form")
        onSubmit {
            it.preventDefault()
            if (canSubmit) model.onEnterToken(token.trim())
        }
    }) {
        P {
            Text("Copy your token from ")
            PageLink(TOKEN_PAGE, "your settings at ${service.label}")
            Text(".")
        }
        Label(attrs = { classes("d-block", "mb-3") }) {
            Text("Your token")
            Input(InputType.Password) {
                value(token)
                // It isn't the password of this page.
                attr("autocomplete", "new-password")
                classes("form-control", "mt-1")
                onInput { token = it.value }
            }
        }
        Actions {
            Button({
                type(ButtonType.Submit)
                classes("as-btn-primary")
                if (!canSubmit) disabled()
            }) { Text("Connect") }
            SettingsButton("Cancel", isEnabled = !model.isBusy, onClick = model.onCancel)
        }
    }
}

@Composable
private fun PageLogin(
    model: ScrobblingModel,
    service: ScrobbleService,
    login: ScrobbleLogin,
) {
    Div({
        classes("as-settings-form")
        attr("role", "status")
    }) {
        val code = login.code
        P {
            Text(if (code == null) "Open " else "Enter this code on ")
            PageLink(login.url, "the page of ${service.label}")
            Text(if (code == null) " and allow the connection. This page notices it." else ". This page notices when you have allowed it.")
        }
        if (code != null) P { Code({ classes("fs-4") }) { Text(code) } }
        Actions { SettingsButton("Cancel", onClick = model.onCancel) }
    }
}

@Composable
private fun PageLink(
    url: String,
    text: String,
) {
    A(url, {
        target(ATarget.Blank)
        attr("rel", "noopener noreferrer")
    }) { Text(text) }
}

@Composable
private fun Actions(content: @Composable () -> Unit) {
    Div({
        classes("d-flex", "flex-wrap")
        style { gap(10.px) }
    }) { content() }
}
