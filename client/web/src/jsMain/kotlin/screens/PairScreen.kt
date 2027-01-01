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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.activity.BiIcon
import anystream.models.api.PairingLink
import anystream.presentation.core.Presenter
import anystream.presentation.pairing.PairingQuestion
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.pairing.PairingScannerScreenModel.State
import anystream.presentation.pairing.PairingScannerScreenProps
import anystream.screens.auth.AuthErrorBanner
import anystream.screens.auth.AuthLayout
import app.softwork.routingcompose.Router
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.events.Event

/** Without a slash, see [PairingLink.toWebUrl]. */
internal const val PAIR_PAGE = "pair"

/** What the camera of a phone opens for the code of another device. The app does the rest, or this browser when it is signed in. */
@Composable
internal fun PairScreen(presenter: Presenter<PairingScannerScreenProps, PairingScannerScreenModel>) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val link = readLink()
    val isSignedIn by client.user.authenticated.collectAsState(client.user.isAuthenticated())
    key(link) {
        // Computers don't have the app, so there is nothing to choose.
        var isHere by remember { mutableStateOf(!window.matchMedia("(pointer: coarse)").matches) }
        when {
            link == null -> {
                Message("Scan the code again", "This page only opens with the code of the device that you want to sign in.")
            }

            isHere && isSignedIn -> {
                val props = PairingScannerScreenProps(
                    link = link.toWebUrl(),
                    onPairingCompleted = {},
                    onPairingCancelled = { router.navigate("/home", replace = true) },
                )
                Pairing(presenter.model(props))
            }

            else -> {
                AuthLayout(
                    headline = "Sign in a device",
                    subtext = if (isSignedIn) null else "Continue in the app on a phone where you're signed in.",
                    form = {
                        Div({ classes("as-auth-form") }) {
                            A(link.toAppUrl(), { classes("as-auth-primary", "as-app-link") }) { Text("Open in AnyStream") }
                            if (isSignedIn) SecondaryButton("Continue in this browser") { isHere = true }
                        }
                    },
                )
            }
        }
    }
}

/** Takes the code out of the address, so that it doesn't stay in the history. The address can get another one while the page is open. */
@Composable
private fun readLink(): PairingLink? {
    var link by remember { mutableStateOf(takeLink()) }
    DisposableEffect(Unit) {
        // Another code that can't be read must not leave the device of the last one.
        val listener: (Event) -> Unit = { if (window.location.hash.isNotEmpty()) link = takeLink() }
        window.addEventListener("hashchange", listener)
        onDispose { window.removeEventListener("hashchange", listener) }
    }
    return link
}

private fun takeLink(): PairingLink? {
    val location = window.location
    if (location.hash.isEmpty()) return null
    val link = PairingLink.parse(location.origin + location.pathname + location.hash)
    window.history.replaceState(window.history.state, "", location.pathname)
    return link
}

@Composable
private fun Pairing(model: PairingScannerScreenModel) {
    when (val state = model.state) {
        is State.Asking -> Question(state.question)

        is State.SignedIn -> Message(state.text, "You can close this page.")

        is State.Failed -> AuthLayout(
            headline = "Sign in a device",
            subtext = null,
            form = { Div({ classes("as-auth-form") }) { AuthErrorBanner(state.reason) } },
        )

        State.Loading, State.Scanning, is State.FoundNearby -> Message("Sign in a device", "Looking for the device…")
    }
}

@Composable
private fun Message(
    title: String,
    text: String,
) = AuthLayout(headline = title, subtext = text, form = {})

@Composable
private fun Question(question: PairingQuestion) {
    AuthLayout(
        headline = "Sign in this device?",
        subtext = null,
        form = {
            val name = question.name ?: question.client
            if (name != null) {
                Div({ classes("as-pair-device") }) {
                    BiIcon(question.icon)
                    Div({ classes("as-pair-device-text") }) {
                        Div({ classes("as-pair-device-name") }) { Text(name) }
                        question.client?.takeIf { it != name }?.let { Div({ classes("as-pair-device-client") }) { Text(it) } }
                    }
                }
            }
            P({ classes("as-auth-subtext") }) { Text("It will be signed in to ${question.serverUrl} as ${question.userName}.") }
            P({ classes("as-auth-subtext") }) { Text("Only continue if the device is in front of you.") }
            Div({ classes("as-auth-form") }) {
                if (question.isElsewhere) {
                    Div({ classes("as-auth-error") }) {
                        BiIcon("bi-exclamation-triangle")
                        Span({ classes("ms-2") }) { Text("This device is in another network.") }
                    }
                }
                Button({
                    type(ButtonType.Button)
                    classes("as-auth-primary")
                    if (question.isSigningIn) disabled()
                    onClick { question.onConfirm() }
                }) { Text(if (question.isSigningIn) "Signing in…" else "Sign in") }
                SecondaryButton("Don't sign in", isEnabled = !question.isSigningIn, onClick = question.onDecline)
            }
        },
    )
}

@Composable
private fun SecondaryButton(
    label: String,
    isEnabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button({
        type(ButtonType.Button)
        classes("as-auth-oidc")
        if (!isEnabled) disabled()
        onClick { onClick() }
    }) { Text(label) }
}

private val PairingQuestion.icon: String
    get() = when (kind) {
        PairingQuestion.Kind.TV -> "bi-tv"
        PairingQuestion.Kind.PHONE -> "bi-phone"
        PairingQuestion.Kind.COMPUTER, PairingQuestion.Kind.OTHER -> "bi-display"
    }
