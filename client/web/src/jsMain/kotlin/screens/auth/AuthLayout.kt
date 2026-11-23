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
import anystream.libs.QRCodeImage
import org.jetbrains.compose.web.dom.*

/**
 * Two-column auth shell: brand + glow backdrop, a form pane on the left,
 * and an optional secondary pane on the right (used for QR pairing on sign-in).
 */
@Composable
fun AuthLayout(
    headline: String,
    subtext: String,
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
            Img(src = "/images/as-logo.svg") {
                classes("as-auth-brand-logo")
            }
            Span({ classes("as-auth-brand-host") }) { Text(host) }
        }
        /*Div({ classes("as-auth-help") }) {
            Text("Need help? ")
            Span({ classes("as-auth-link") }) { Text("Contact server admin") }
        }*/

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
                P({ classes("as-auth-subtext") }) { Text(subtext) }
                Div({ classes("as-auth-form") }) { form() }
            }
            if (rightPane != null) {
                Div({ classes("as-auth-pair-column") }) { rightPane() }
            }
        }
    }
}

/**
 * Right-side pane shown on sign-in: QR pairing card + pairing code.
 * `code` is the pairing token emitted by the presenter; when null the pane
 * still renders a placeholder so the layout stays stable. When [expired] is
 * true an overlay invites the user to click [onRestart] to spin up a new
 * pairing session.
 */
@Composable
fun AuthPairingPane(
    code: String?,
    expired: Boolean = false,
    failed: Boolean = false,
    onRestart: () -> Unit = {},
) {
    Div({ classes("as-auth-pair-eyebrow") }) { Text("Pair with mobile") }
    H2({ classes("as-auth-pair-title") }) { Text("Scan from AnyStream mobile") }
    P({ classes("as-auth-pair-body") }) {
        Text("Already signed in on your phone? Scan this QR to sign in here instantly.")
    }

    Div({ classes("as-auth-qr-card") }) {
        if (code == null) {
            Div({ classes("as-auth-qr-placeholder") }) {
                I({ classes("bi", "bi-qr-code") })
            }
        } else {
            QRCodeImage(code) { classes("as-auth-qr-canvas") }
        }
        if (expired || failed) {
            Div({
                classes("as-auth-qr-overlay")
                onClick { onRestart() }
            }) {
                Div({ classes("as-auth-qr-overlay-pill") }) {
                    I({ classes("bi", "bi-arrow-clockwise") })
                    Span({ classes("ms-2") }) { Text("Restart Pairing") }
                }
            }
        }
    }

    Div({ classes("as-auth-code-chip") }) {
        Span({ classes("as-auth-code-label") }) { Text("CODE") }
        Span({ classes("as-auth-code-value") }) { Text(code ?: "— — —") }
    }

    Div({ classes("as-auth-pair-status") }) {
        Span({
            classes("as-auth-pair-dot")
            if (expired || failed) classes("expired")
        })
        Text(
            when {
                expired -> "Pairing session expired"
                failed -> "No code could be loaded, check the connection to the server"
                code != null -> "Waiting for device…"
                else -> "Generating pairing code…"
            },
        )
    }
}
