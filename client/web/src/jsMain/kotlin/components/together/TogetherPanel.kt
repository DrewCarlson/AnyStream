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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.together.GROUP_START_FAILED
import anystream.client.together.GROUP_START_TIME
import anystream.client.together.TogetherClient
import anystream.client.together.emptyInviteText
import anystream.client.together.fullTitle
import anystream.client.together.label
import anystream.client.together.positionAfter
import anystream.client.together.status
import anystream.client.together.toInvite
import anystream.components.LocalToaster
import anystream.components.RangeInput
import anystream.models.MediaLinkId
import anystream.models.UserId
import anystream.models.api.DeviceId
import anystream.models.api.OnlineUser
import anystream.models.api.PlayerCommand
import anystream.models.api.RemoteDevice
import anystream.models.api.RemotePlayer
import anystream.models.api.WatchGroup
import anystream.util.formatted
import anystream.util.shareLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.max
import org.jetbrains.compose.web.attributes.min
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H6
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark

private val SKIP_TIME = 10.seconds
private val POSITION_INTERVAL = 500.milliseconds

/** Until the device has told that it is somewhere else. */
private val ANSWER_TIME = 2.seconds
private const val NO_SUBTITLES = "off"

/**
 * What the user looks at, to play it on another device or with others.
 *
 * @param position null to continue where the user has stopped.
 * @param onMoved after another device has taken it over.
 */
internal class PlayOffer(
    val mediaLinkId: MediaLinkId,
    val position: () -> Duration? = { null },
    val onMoved: () -> Unit = {},
)

/** The other devices of the user, and who watches together with them. */
@Composable
internal fun TogetherPanel(
    offer: PlayOffer?,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val together = client.together
    val group by together.group.collectAsState()
    val devices by together.devices.collectAsState()
    var controlledId by remember { mutableStateOf<DeviceId?>(null) }
    val controlled = devices.devices.find { it.id == controlledId }
    val controlledPlayer = controlled?.player
    Div({ classes("as-together") }) {
        if (controlledPlayer != null) {
            Row("All devices", "bi-arrow-left") { controlledId = null }
            RemoteControl(controlled, controlledPlayer, devices.receivedAt) { together.control(controlled.id, it) }
            return@Div
        }
        WatchTogether(together, group, offer, onClose)
        DeviceList(devices, offer, onControl = { controlledId = it.id }, onClose = onClose)
    }
}

@Composable
private fun WatchTogether(
    together: TogetherClient,
    group: WatchGroup?,
    offer: PlayOffer?,
    onClose: () -> Unit,
) {
    var hasStarted by remember { mutableStateOf(false) }
    when {
        group != null -> {
            CurrentGroup(together, group, isNew = hasStarted, onClose)
        }

        offer != null -> {
            StartGroup(together) {
                hasStarted = together.createGroup(offer.mediaLinkId, offer.position())
                hasStarted
            }
        }
    }
}

/** @param onStart returns whether the server was asked. */
@Composable
private fun StartGroup(
    together: TogetherClient,
    onStart: () -> Boolean,
) {
    var isStarting by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(isStarting) {
        if (!isStarting) return@LaunchedEffect
        // Tells why there is no group.
        problem = withTimeoutOrNull(GROUP_START_TIME) { together.notices.first() } ?: GROUP_START_FAILED
        isStarting = false
    }
    Title("Watch together")
    Row("Start a group", "bi-people", if (isStarting) "Starting…" else problem ?: "Everyone watches in sync") {
        if (!isStarting) {
            problem = null
            isStarting = onStart()
            if (!isStarting) problem = GROUP_START_FAILED
        }
    }
}

/** @param isNew the button that has started it had the focus. */
@Composable
private fun CurrentGroup(
    together: TogetherClient,
    group: WatchGroup,
    isNew: Boolean,
    onClose: () -> Unit,
) {
    val toaster = LocalToaster.current
    Title("Watching together", takesFocus = isNew)
    group.members.forEach { member -> Row(member.label, "bi-person", member.status) }
    LaunchedEffect(group.members.size) { together.findUsers() }
    val users by together.onlineUsers.collectAsState()
    InviteUsers(users, together::invite)
    together.groupUrl(group)?.let { url ->
        Row("Share an invite", "bi-share") { shareLink("Watch ${group.title} together", url, toaster) }
    }
    Row("Leave group", "bi-box-arrow-right", "The others keep watching") {
        together.leaveGroup()
        onClose()
    }
}

/** @param users null until they are known. */
@Composable
private fun InviteUsers(
    users: List<OnlineUser>?,
    onInvite: (UserId) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var invited by remember { mutableStateOf(emptySet<UserId>()) }
    Div({ classes("as-together-search") }) {
        Input(InputType.Search) {
            classes("form-control")
            value(name)
            placeholder("Invite by name")
            attr("aria-label", "Invite by name")
            attr("autocomplete", "off")
            onInput { name = it.value }
        }
    }
    if (users == null) return
    val shown = users.toInvite(name)
    shown.forEach { user ->
        key(user.id.value) {
            Row("Invite ${user.name}", "bi-person-plus", "Invited".takeIf { user.id in invited }) {
                onInvite(user.id)
                invited = invited + user.id
            }
        }
    }
    if (shown.isEmpty()) Div({ classes("as-together-text") }) { Text(users.emptyInviteText(name)) }
}

@Composable
private fun DeviceList(
    devices: TogetherClient.Devices,
    offer: PlayOffer?,
    onControl: (RemoteDevice) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    Title("Your devices")
    if (devices.devices.isEmpty() && devices.sessions.isEmpty()) {
        Div({ classes("as-together-text") }) { Text("Open AnyStream on another device to control it from here.") }
    }
    devices.devices.forEach { device ->
        if (device.player != null) Row("Control ${device.name}", "bi-display", device.status) { onControl(device) }
        if (offer != null) {
            Row("Play on ${device.name}", "bi-play-fill", device.client) {
                if (client.together.control(device.id, PlayerCommand.Open(offer.mediaLinkId, offer.position()))) offer.onMoved()
                onClose()
            }
        } else if (device.player == null) {
            Row(device.name, "bi-display", device.status)
        }
    }
    // Players that can't do more, like those of older apps.
    devices.sessions.forEach { session ->
        var hasFailed by remember(session.id) { mutableStateOf(false) }
        val title = listOfNotNull(session.title, session.subtitle).joinToString(" · ")
        Row("Stop $title", "bi-stop-fill", if (hasFailed) "Couldn't stop playback" else "Playing on another device") {
            scope.launch {
                hasFailed = try {
                    !client.stream.stopStreamSession(session.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    true
                }
            }
        }
    }
}

/** @param receivedAt when [device] has told what it plays. */
@Composable
private fun RemoteControl(
    device: RemoteDevice,
    player: RemotePlayer,
    receivedAt: TimeMark,
    onCommand: (PlayerCommand) -> Unit,
) {
    var position by remember { mutableStateOf(player.position) }
    LaunchedEffect(player, receivedAt) {
        while (true) {
            position = player.positionAfter(receivedAt.elapsedNow())
            delay(POSITION_INTERVAL)
        }
    }
    Title(player.fullTitle)
    Div({ classes("as-together-text") }) { Text("Playing on ${device.name}") }
    if (player.duration > ZERO) {
        Slider(
            label = "Position",
            value = position / player.duration,
            text = { "${(player.duration * it).formatted()} of ${player.duration.formatted()}" },
            onChange = { onCommand(PlayerCommand.Seek(player.duration * it)) },
        )
    }
    Div({ classes("as-together-buttons") }) {
        ControlButton("Go back 10 seconds", "bi-arrow-counterclockwise") {
            onCommand(PlayerCommand.Seek((position - SKIP_TIME).coerceAtLeast(ZERO)))
        }
        ControlButton(
            label = if (player.isPlaying) "Pause" else "Play",
            icon = if (player.isPlaying) "bi-pause-fill" else "bi-play-fill",
        ) { onCommand(if (player.isPlaying) PlayerCommand.Pause else PlayerCommand.Play) }
        ControlButton("Go forward 10 seconds", "bi-arrow-clockwise") { onCommand(PlayerCommand.Seek(position + SKIP_TIME)) }
        ControlButton("Stop", "bi-stop-fill") { onCommand(PlayerCommand.Stop) }
    }
    player.volume?.let { volume ->
        Slider(
            label = "Volume",
            value = volume.toDouble(),
            text = { "Volume ${(it * 100).roundToInt()}%" },
            onChange = { onCommand(PlayerCommand.SetVolume(it.toFloat())) },
        )
    }
    if (player.audioTracks.size > 1) {
        Choice("Audio", player.audioTrack.toString(), player.audioTracks.map { it.index.toString() to it.label }) { value ->
            value.toIntOrNull()?.let { onCommand(PlayerCommand.SelectAudio(it)) }
        }
    }
    if (player.subtitleTracks.isNotEmpty()) {
        val options = listOf(NO_SUBTITLES to "Off") + player.subtitleTracks.map { it.id to it.label }
        Choice("Subtitles", player.subtitleTrack ?: NO_SUBTITLES, options) { value ->
            onCommand(PlayerCommand.SelectSubtitles(value.takeIf { it != NO_SUBTITLES }))
        }
    }
}

/** @param value from 0 to 1. */
@Composable
private fun Slider(
    label: String,
    value: Double,
    text: (Double) -> String,
    onChange: (Double) -> Unit,
) {
    var chosen by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(chosen) {
        delay(ANSWER_TIME)
        chosen = null
    }
    val shown = chosen ?: value
    RangeInput(valueText = text(shown)) {
        classes("form-range")
        attr("aria-label", label)
        min("0")
        max("1000")
        value((shown * 1000).roundToInt())
        onInput { event -> chosen = event.value?.toDouble()?.div(1000) }
        onChange { event -> event.value?.toDouble()?.let { onChange(it / 1000) } }
    }
    Div({
        classes("as-together-text")
        attr("aria-hidden", "true")
    }) { Text(text(shown)) }
}

@Composable
private fun Choice(
    label: String,
    value: String,
    options: List<Pair<String, String>>,
    onChange: (String) -> Unit,
) {
    var choices by remember { mutableStateOf(0) }
    var answered by remember { mutableStateOf(0) }
    LaunchedEffect(choices) {
        delay(ANSWER_TIME)
        answered = choices
    }
    Label(attrs = { classes("as-together-choice") }) {
        Text(label)
        Select({
            classes("form-select")
            onChange { event ->
                choices++
                event.value?.let(onChange)
            }
        }) {
            options.forEach { (id, text) -> Option(id, { if (id == value) selected() }) { Text(text) } }
            // The browser ignores the selected attribute of an option once the user has chosen it, and the device can refuse it.
            DisposableEffect(value, options, answered) {
                scopeElement.selectedIndex = options.indexOfFirst { it.first == value }
                onDispose { }
            }
        }
    }
}

@Composable
private fun ControlButton(
    label: String,
    icon: String,
    onClick: () -> Unit,
) {
    Button({
        classes("as-player-button")
        attr("type", "button")
        attr("aria-label", label)
        title(label)
        onClick { onClick() }
    }) { I({ classes("bi", icon) }) }
}

@Composable
private fun Title(
    text: String,
    takesFocus: Boolean = false,
) {
    H6({
        if (takesFocus) {
            attr("tabindex", "-1")
            ref { element ->
                element.focus()
                onDispose { }
            }
        }
    }) { Text(text) }
}

/** @param onClick null for something that is only read. */
@Composable
private fun Row(
    label: String,
    icon: String,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val content = @Composable {
        I({
            classes("bi", icon)
            attr("aria-hidden", "true")
        })
        Div {
            Div { Text(label) }
            // Exists before the text, otherwise screen readers wouldn't announce it.
            Span({
                classes("as-together-text")
                attr("role", "status")
            }) { Text(detail.orEmpty()) }
        }
    }
    if (onClick == null) {
        Div({ classes("as-together-row") }) { content() }
    } else {
        Button({
            classes("as-together-row")
            attr("type", "button")
            onClick { onClick() }
        }) { content() }
    }
}
