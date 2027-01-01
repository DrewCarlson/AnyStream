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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLogin
import anystream.models.api.ScrobbleService
import anystream.presentation.account.ScrobblingModel
import anystream.presentation.account.details
import anystream.presentation.account.warning
import anystream.ui.components.ActionMenu
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.QrCodeImage
import anystream.ui.forms.FormFrame
import anystream.ui.forms.FormProblem
import anystream.ui.forms.FormSheet
import anystream.ui.forms.QuestionDialog
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.pages.OpenRow
import anystream.ui.settings.pages.REQUIRED
import anystream.ui.settings.pages.RowLine
import anystream.ui.settings.pages.rememberReturningFocus
import anystream.ui.settings.pages.secretRow
import anystream.ui.settings.pages.smallForm
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus

/** The services in the settings. A connection is made in a sheet. */
@Composable
internal fun ScrobblingRows(model: ScrobblingModel) {
    model.connections.forEachIndexed { index, connection ->
        key(connection.service) {
            if (index > 0) RowLine()
            ServiceRow(model, connection)
        }
    }
    model.error?.takeIf { model.connecting == null }?.let { SettingsMessage(it, isError = true) }
}

@Composable
private fun ServiceRow(
    model: ScrobblingModel,
    connection: ScrobbleConnection,
) {
    val service = connection.service
    val isConnecting = model.connecting == service
    var isMenuOpen by remember { mutableStateOf(false) }
    var isAsking by rememberSaveable { mutableStateOf(false) }
    val focus = rememberReturningFocus(isConnecting || isAsking)
    Box {
        OpenRow(
            title = service.label,
            onClick = { if (connection.accountName == null) model.onConnect(service) else isMenuOpen = true },
            value = if (connection.accountName == null) "Not connected" else connection.details,
            detail = connection.details,
            notes = listOfNotNull(connection.warning),
            modifier = Modifier.focusRequester(focus),
        )
        if (isMenuOpen) {
            val actions = MenuGroup(
                MenuAction("Reconnect") { model.onConnect(service) }.takeIf { connection.isRejected },
                MenuAction("Disconnect", isDestructive = true) { isAsking = true },
            )
            ActionMenu(listOf(actions), onDismiss = { isMenuOpen = false }, title = service.label)
        }
    }
    if (isConnecting) ConnectingSheet(model, service)
    if (isAsking) {
        QuestionDialog(
            title = "Disconnect ${service.label}?",
            text = "AnyStream will stop sending your activity, including anything still waiting to sync.",
            confirm = "Disconnect",
            onDismiss = { isAsking = false },
            onConfirm = {
                isAsking = false
                model.onDisconnect(service)
            },
        )
    }
}

@Composable
private fun ConnectingSheet(
    model: ScrobblingModel,
    service: ScrobbleService,
) {
    val title = "Connect ${service.label}"
    if (service.needsToken) {
        // Never in the saved state.
        var token by remember { mutableStateOf("") }
        var hasTried by remember { mutableStateOf(false) }
        var errorCount by remember { mutableIntStateOf(0) }
        val form = smallForm(
            id = "token",
            title = title,
            help = "Copy the token from your ${service.label} settings.",
            rows = listOf(secretRow("token", "Your token", token, REQUIRED.takeIf { hasTried && token.isBlank() }) { token = it }),
            mainText = "Connect",
            onMain = {
                hasTried = true
                if (token.isBlank()) errorCount += 1 else model.onEnterToken(token.trim())
            },
            onClose = model.onCancel,
            isBusy = model.isBusy,
            hasChanges = token.isNotEmpty(),
            error = model.error,
            errorCount = errorCount,
        )
        FormSheet(form)
        return
    }
    val uriHandler = LocalUriHandler.current
    val isTelevision = LocalKeyFocus.current.isTelevision
    val login = model.login
    var hasFailedToOpen by remember(login) { mutableStateOf(false) }
    FormFrame(
        title = title,
        mainText = if (isTelevision || login == null) null else "Open ${service.label}",
        onMain = {
            if (login != null) {
                hasFailedToOpen = try {
                    uriHandler.openUri(login.url)
                    false
                } catch (_: Throwable) {
                    true
                }
            }
        },
        onClose = model.onCancel,
        hasChanges = false,
        isBusy = false,
    ) {
        if (login == null) LoadingRows(count = 1) else LoginPage(service, login, isTelevision, hasFailedToOpen)
        model.error?.let { FormProblem(it, Modifier.padding(top = Space.m)) }
    }
}

/** How to approve the connection. A TV has no browser. */
@Composable
private fun LoginPage(
    service: ScrobbleService,
    login: ScrobbleLogin,
    isTelevision: Boolean,
    hasFailedToOpen: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(loginText(service, login, isTelevision, hasFailedToOpen), style = MaterialTheme.typography.bodyLarge)
        if (isTelevision || hasFailedToOpen) LoginCode(service, login)
        if (hasFailedToOpen) CopyableText(login.url)
        login.code?.let { CopyableText(it) }
    }
}

private fun loginText(
    service: ScrobbleService,
    login: ScrobbleLogin,
    isTelevision: Boolean,
    hasFailedToOpen: Boolean,
): String =
    when {
        hasFailedToOpen -> {
            val steps = if (login.code == null) "and approve" else "enter the code and approve"
            "Couldn't open a browser. Scan this with another device or open the address yourself, $steps the connection."
        }

        isTelevision && login.code != null -> {
            "Scan this with your phone, enter the code and approve the connection."
        }

        isTelevision -> {
            "Scan this with your phone and approve the connection."
        }

        login.code != null -> {
            "Open ${service.label}, enter this code and approve the connection."
        }

        else -> {
            "Open ${service.label} and approve the connection."
        }
    }

@Composable
private fun LoginCode(
    service: ScrobbleService,
    login: ScrobbleLogin,
) = QrCodeImage(
    content = login.url,
    contentDescription = "QR code for ${service.label}",
    modifier = Modifier
        .size(220.dp)
        .background(Color.White, Corners.large)
        .padding(Space.s),
)
