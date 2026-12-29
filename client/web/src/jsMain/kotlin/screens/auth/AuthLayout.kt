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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.activity.BiIcon
import anystream.libs.QRCodeImage
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.*

/** [rightPane] is for another way to sign in. */
@Composable
fun AuthLayout(
    headline: String,
    subtext: String?,
    form: @Composable () -> Unit,
    rightPane: (@Composable () -> Unit)? = null,
) {
    val client = LocalAnyStreamClient.current
    val serverUrl by client.core.serverUrlFlow.collectAsState()
    val host = remember(serverUrl) {
        serverUrl
            ?.removePrefix("https://")
            ?.removePrefix("http://")
            ?.trimEnd('/')
            ?.takeIf { it.isNotBlank() }
            .orEmpty()
    }

    Div({ classes("as-auth-root") }) {
        Div({ classes("as-auth-backdrop") })
        Div({ classes("as-auth-glow") })

        Div({ classes("as-auth-brand-header") }) {
            Img(src = "/images/as-logo.svg", alt = "AnyStream") {
                classes("as-auth-brand-logo")
            }
            Span({ classes("as-auth-brand-host") }) { Text(host) }
        }

        Div(
            {
                classes("as-auth-card")
                if (rightPane == null) {
                    classes("single")
                }
            },
        ) {
            Div({ classes("as-auth-form-column") }) {
                H1({ classes("as-auth-headline") }) { Text(headline) }
                if (subtext != null) P({ classes("as-auth-subtext") }) { Text(subtext) }
                form()
            }
            if (rightPane != null) {
                Div({ classes("as-auth-pair-column") }) { rightPane() }
            }
        }
    }
}

/** Signs in with a phone that already is. [code] is null while it is loaded. */
@Composable
fun AuthPairingPane(
    code: String?,
    expired: Boolean = false,
    failed: Boolean = false,
    declined: Boolean = false,
    scanned: Boolean = false,
    isForCameras: Boolean = false,
    onRestart: () -> Unit = {},
) {
    H2({ classes("as-auth-pair-title") }) { Text("Sign in with your phone") }
    P({ classes("as-auth-pair-body") }) {
        Text(
            if (isForCameras) {
                "Scan this code with the camera of your phone or with the AnyStream app."
            } else {
                "Scan this code with the AnyStream app on a phone where you're already signed in."
            },
        )
    }

    Div({ classes("as-auth-qr-card") }) {
        if (code == null) {
            Div({ classes("as-auth-qr-placeholder") }) { BiIcon("bi-qr-code") }
        } else {
            QRCodeImage(code, "QR code to sign in with another device", "as-auth-qr-code", hasEmblem = true)
        }
        if (expired || declined || failed) {
            Div({ classes("as-auth-qr-overlay") }) {
                Button({
                    type(ButtonType.Button)
                    classes("as-btn-primary")
                    onClick { onRestart() }
                }) { Text(if (failed) "Try again" else "New code") }
            }
        }
    }

    P({
        classes("as-auth-pair-status")
        attr("role", "status")
    }) {
        Text(
            when {
                declined -> "Sign-in was declined"
                scanned -> "Confirm on your phone"
                expired -> "This code has expired"
                failed -> "Couldn't load the code"
                code != null -> "Waiting for your phone…"
                else -> "Loading code…"
            },
        )
    }
}
