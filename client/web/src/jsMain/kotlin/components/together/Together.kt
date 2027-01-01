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
package anystream.components.together

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.client.together.TogetherClient
import anystream.client.together.TogetherClient.Companion.GROUP_PARAMETER
import anystream.client.together.parseGroupId
import anystream.client.together.waitingText
import anystream.components.Dialog
import anystream.components.LocalToaster
import anystream.playTitle
import anystream.playerMediaLinkId
import anystream.util.tooltip
import io.ktor.http.Url
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H5
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal const val TOGETHER_LABEL = "Devices and watch together"

private val NOTICE_TIME = 4.seconds

/** Seeking takes a moment for everybody. */
private val WAITING_DELAY = 700.milliseconds

/** Keeps this page available for other devices and users, and opens what they want to see here. */
@Composable
internal fun ConnectDevices(client: AnyStreamClient) {
    val together = client.together
    val toaster = LocalToaster.current
    val isAuthenticated by client.user.hasEntered.collectAsState(
        client.user
            .signedIn()
            ?.gate
            ?.isOpen == true,
    )
    LaunchedEffect(isAuthenticated) { if (isAuthenticated) together.stayConnected() }
    LaunchedEffect(together) {
        together.openRequest.filterNotNull().collect { request ->
            playTitle(request.mediaLinkId)
            together.finishOpening(request)
        }
    }
    LaunchedEffect(together) {
        // The player shows them itself, also in fullscreen.
        together.notices.collect { if (playerMediaLinkId.value == null) toaster.show(it) }
    }
    Invitation(together)
}

/** @param path changes with every page. */
@Composable
internal fun OpenGroupLinks(
    together: TogetherClient,
    path: String,
) {
    LaunchedEffect(path) {
        if (path.startsWith("/media/")) {
            parseGroupId(Url(window.location.href).parameters[GROUP_PARAMETER])?.let(together::askToJoin)
        }
    }
}

/** Joining opens the player, so it is always up to the user. */
@Composable
private fun Invitation(together: TogetherClient) {
    val current by together.invitation.collectAsState()
    val isConnected by together.isConnected.collectAsState()
    val invitation = current?.takeIf { isConnected } ?: return
    Div({
        classes("as-invitation")
        attr("role", "alertdialog")
        attr("aria-labelledby", "invitation-title")
        attr("aria-describedby", "invitation-text")
        onKeyDown {
            if (it.key == "Escape") {
                // It would also make the player small.
                it.stopPropagation()
                together.dismissInvitation()
            }
        }
    }) {
        H5({ id("invitation-title") }) { Text("Watch together?") }
        Div({ id("invitation-text") }) {
            val title = listOfNotNull(invitation.title, invitation.subtitle).joinToString(" · ")
            Text(invitation.from?.let { "$it invited you to watch $title." } ?: "This link invites you to a group watching this title.")
        }
        Div({ classes("d-flex", "justify-content-end", "gap-2", "mt-3") }) {
            Button({
                classes("btn", "btn-secondary")
                onClick { together.dismissInvitation() }
            }) { Text("Not now") }
            Button({
                classes("btn", "btn-primary")
                ref { element ->
                    element.focus()
                    onDispose { }
                }
                onClick { together.joinGroup(invitation.groupId) }
            }) { Text("Join") }
        }
    }
}

/** A button that opens [TogetherPanel] outside of the player, nothing is shown for older servers. */
@Composable
internal fun TogetherButton(
    offer: PlayOffer?,
    button: @Composable (isPlaying: Boolean, onClick: () -> Unit) -> Unit,
) {
    val devices by LocalAnyStreamClient.current.together.devices
        .collectAsState()
    togetherAction(offer)?.let { button(devices.isPlaying, it) }
}

/** Opens [TogetherPanel] in a dialog, null for older servers. */
@Composable
internal fun togetherAction(offer: PlayOffer?): (() -> Unit)? {
    val isConnected by LocalAnyStreamClient.current.together.isConnected
        .collectAsState()
    var isOpen by remember { mutableStateOf(false) }
    if (isOpen) {
        val close = { isOpen = false }
        Dialog(TOGETHER_LABEL, close) {
            TogetherPanel(offer, close)
            Div({ classes("as-dialog-actions") }) {
                Button({
                    classes("as-btn-secondary")
                    attr("type", "button")
                    onClick { close() }
                }) { Text("Close") }
            }
        }
    }
    return if (isConnected) ({ isOpen = true }) else null
}

/** [TogetherPanel] in the player, which is all that can be seen in fullscreen. */
@Composable
internal fun PlayerTogetherPanel(
    offer: PlayOffer,
    onClose: () -> Unit,
) {
    val currentOnClose by rememberUpdatedState(onClose)
    Div({
        classes("as-player-together")
        attr("role", "dialog")
        attr("aria-label", TOGETHER_LABEL)
        ref { element ->
            (element.querySelector("button") as? HTMLElement)?.focus()
            onDispose { }
        }
        // The shortcuts of the player would act on the video of this page.
        onKeyDown {
            if (it.key == "Escape") currentOnClose()
            it.stopPropagation()
        }
    }) { TogetherPanel(offer, onClose) }
}

/**
 * What others did and who everybody waits for.
 *
 * @param hint for the user alone.
 */
@Composable
internal fun GroupMessages(hint: String? = null) {
    val together = LocalAnyStreamClient.current.together
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(together) {
        together.notices.collectLatest {
            notice = it
            delay(NOTICE_TIME)
            notice = null
        }
    }
    val group by together.group.collectAsState()
    val waitingText = group?.waitingText
    var shownWaitingText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(waitingText) {
        if (waitingText != null) delay(WAITING_DELAY)
        shownWaitingText = waitingText
    }
    Div({
        classes("as-group-messages")
        attr("role", "status")
    }) {
        listOfNotNull(hint, notice, shownWaitingText).forEach { Div { Text(it) } }
    }
}

/** For the bar at the top of the pages. */
@Composable
internal fun DevicesButton() {
    TogetherButton(offer = null) { isPlaying, onClick ->
        Button({
            classes("as-iconbtn", "position-relative")
            attr("type", "button")
            tooltip(if (isPlaying) "$TOGETHER_LABEL, something is playing" else TOGETHER_LABEL, "bottom")
            onClick { onClick() }
        }) {
            I({ classes("bi", "bi-display") })
            if (isPlaying) Div({ classes("as-iconbtn-badge") })
        }
    }
}
