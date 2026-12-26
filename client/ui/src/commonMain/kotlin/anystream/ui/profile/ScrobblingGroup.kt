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
package anystream.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLogin
import anystream.models.api.ScrobbleService
import anystream.presentation.account.ScrobblingModel
import anystream.presentation.account.details
import anystream.presentation.account.warning
import anystream.ui.components.PrimaryButton
import anystream.ui.components.QrCodeImage
import anystream.ui.settings.ActionRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.SettingsRow
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.takesFocus
import anystream.util.ignoreFailure

/** Lets the user connect accounts that get what they watch or listen to. */
@Composable
internal fun ScrobblingGroup(model: ScrobblingModel) {
    if (model.connections.isEmpty()) return
    SettingsGroup("Connected accounts", description = "Share what you watch and listen to with these services.") {
        model.connections.forEach { connection ->
            key(connection.service) {
                ConnectionRow(model, connection)
                if (model.connecting == connection.service) Connecting(model, connection.service)
            }
        }
        model.error?.let { SettingsMessage(it, isError = true) }
    }
}

/** Connects the account, or asks whether to end the connection. */
@Composable
private fun ConnectionRow(
    model: ScrobblingModel,
    connection: ScrobbleConnection,
) {
    val service = connection.service
    var isAsking by rememberSaveable { mutableStateOf(false) }
    val needsLogin = connection.accountName == null || connection.isRejected
    SettingsRow(
        label = service.label,
        description = listOfNotNull(connection.details, connection.warning).joinToString("\n"),
        isEnabled = true,
        modifier = Modifier.keepsFocus().focusShape(Corners.medium).clickable(role = Role.Button) {
            if (needsLogin) model.onConnect(service) else isAsking = true
        },
    ) {
        Text(
            text = when {
                connection.isRejected -> "Reconnect"
                needsLogin -> "Connect"
                else -> "Disconnect"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (connection.isRejected) ActionRow("Disconnect ${service.label}", onClick = { isAsking = true })
    if (isAsking) {
        AlertDialog(
            onDismissRequest = { isAsking = false },
            modifier = Modifier.arrowKeys(),
            title = { Text("Disconnect ${service.label}?") },
            text = { Text("AnyStream will stop sending your activity, including anything still waiting to sync.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        isAsking = false
                        model.onDisconnect(service)
                    },
                ) { Text("Disconnect") }
            },
            dismissButton = {
                TextButton(onClick = { isAsking = false }, modifier = Modifier.takesFocus()) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun Connecting(
    model: ScrobblingModel,
    service: ScrobbleService,
) {
    val login = model.login
    when {
        service.needsToken -> TokenForm(model, service)
        login != null -> PageLogin(service, login)
        else -> LoadingRows(count = 1)
    }
    TextButton(
        onClick = model.onCancel,
        modifier = Modifier.padding(horizontal = Space.xxs).padding(bottom = Space.xs).keepsFocus(),
    ) { Text("Cancel") }
}

@Composable
private fun TokenForm(
    model: ScrobblingModel,
    service: ScrobbleService,
) {
    var token by remember { mutableStateOf(TextFieldValue()) }
    val submit = { if (token.text.isNotBlank()) model.onEnterToken(token.text.trim()) }
    Column {
        SettingsMessage("Copy the token from your ${service.label} settings.")
        Column(Modifier.padding(horizontal = Space.m, vertical = Space.xs)) {
            PasswordField("Your token", token, ContentType.Password, isVisible = false, isLocked = model.isBusy, onDone = submit) {
                token = it
            }
        }
        PrimaryButton(
            text = "Connect",
            onClick = submit,
            enabled = token.text.isNotBlank(),
            isLoading = model.isBusy,
            modifier = Modifier.fillMaxWidth().padding(Space.m).keepsFocus(),
        )
    }
}

@Composable
private fun PageLogin(
    service: ScrobbleService,
    login: ScrobbleLogin,
) {
    val uriHandler = LocalUriHandler.current
    val isTelevision = LocalKeyFocus.current.isTelevision
    Column {
        SettingsMessage(
            when {
                isTelevision && login.code != null -> "Scan this with your phone, enter the code and approve the connection."
                isTelevision -> "Scan this with your phone and approve the connection."
                login.code != null -> "Open ${service.label}, enter this code and approve the connection."
                else -> "Open ${service.label} and approve the connection."
            },
        )
        Column(
            modifier = Modifier.padding(horizontal = Space.m, vertical = Space.xs),
            verticalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            // There is no browser.
            if (isTelevision) {
                Box(Modifier.clearAndSetSemantics { contentDescription = "QR code for ${service.label}" }) {
                    QrCodeImage(
                        content = login.url,
                        modifier = Modifier
                            .size(220.dp)
                            .background(Color.White, Corners.large)
                            .padding(Space.s),
                    )
                }
            }
            login.code?.let { CopyableText(it) }
        }
        if (!isTelevision) {
            PrimaryButton(
                text = "Open ${service.label}",
                onClick = { ignoreFailure { uriHandler.openUri(login.url) } },
                modifier = Modifier.fillMaxWidth().padding(Space.m).keepsFocus(),
            )
        }
    }
}
