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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.LinkedText
import anystream.components.together.TOGETHER_LABEL
import anystream.libs.VjsPlayer
import anystream.models.MediaItem
import anystream.models.MediaMarker
import anystream.playerMediaLinkId
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.PlayNext
import anystream.util.formatProgressAndRuntime
import kotlinx.browser.document
import kotlinx.browser.localStorage
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.max
import org.jetbrains.compose.web.attributes.min
import org.jetbrains.compose.web.attributes.step
import org.jetbrains.compose.web.css.fontSize
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import org.w3c.dom.get
import kotlin.math.roundToInt
import kotlin.time.Duration

const val PLAYER_MENU = "Playback options"
const val REPORT_PROBLEM = "Report a problem"
const val PLAYER_MENU_BUTTON = "player-menu-button"
const val TOGETHER_BUTTON = "player-together-button"

private const val VOLUME_KEY = "PLAYER_VOLUME"
private const val MUTED_KEY = "PLAYER_MUTED"

/** Of the volume, from silent to full. */
private const val VOLUME_STEPS = 20

/** @param shortcut the key that does the same. */
@Composable
fun PlayerButton(
    label: String,
    icon: String,
    shortcut: String? = null,
    id: String? = null,
    isExpanded: Boolean? = null,
    onClick: () -> Unit,
) {
    Button({
        classes("as-player-button")
        id?.let(::id)
        title(if (shortcut == null) label else "$label ($shortcut)")
        attr("aria-label", label)
        isExpanded?.let { attr("aria-expanded", it.toString()) }
        // Otherwise space would press it again after it was clicked, instead of pausing.
        onMouseDown { it.preventDefault() }
        onClick { onClick() }
    }) { I({ classes("bi", icon) }) }
}

@Composable
fun PlayerTopBar(
    isVisible: Boolean,
    isFullscreen: Boolean,
    onToggleFullscreen: (() -> Unit)?,
    onEnterMiniMode: () -> Unit,
    onShowDevices: (() -> Unit)?,
    onReportProblem: () -> Unit,
) {
    Div({
        classes("as-player-top-bar")
        if (!isVisible) classes("is-hidden")
    }) {
        PlayerButton("Small player", "bi-chevron-down", "Esc".takeUnless { isFullscreen }, onClick = onEnterMiniMode)
        onShowDevices?.let { PlayerButton(TOGETHER_LABEL, "bi-display", id = TOGETHER_BUTTON, onClick = it) }
        PlayerButton(REPORT_PROBLEM, "bi-flag", onClick = onReportProblem)
        onToggleFullscreen?.let {
            PlayerButton(
                label = if (isFullscreen) "Exit fullscreen" else "Fullscreen",
                icon = if (isFullscreen) "bi-arrows-angle-contract" else "bi-arrows-angle-expand",
                shortcut = "F",
                onClick = it,
            )
        }
    }
}

/**
 * @param duration zero while it is unknown.
 * @param onToggleTracks null in the small player.
 * @param seekBar above the controls in the large player.
 */
@Composable
fun PlaybackControls(
    isVisible: Boolean,
    player: VjsPlayer,
    isPlaying: Boolean,
    onTogglePlayback: () -> Unit,
    position: Duration,
    duration: Duration,
    mediaItem: MediaItem?,
    episodes: AdjacentEpisodes,
    onPlayEpisode: (PlayNext) -> Unit,
    onEnterMiniMode: () -> Unit,
    isChoosingTracks: Boolean,
    onToggleTracks: (() -> Unit)?,
    seekBar: (@Composable () -> Unit)?,
) {
    Div({
        classes("as-player-controls")
        if (!isVisible) classes("is-hidden")
    }) {
        seekBar?.invoke()
        Div({ classes("as-player-info") }) {
            mediaItem?.let { MediaTitle(it, onEnterMiniMode) }
            Div { Text(if (duration.isPositive()) formatProgressAndRuntime(position, duration) else "") }
        }

        Div({ classes("as-player-buttons") }) {
            EpisodeSkipButton(episodes.previous, isNext = false, onPlayEpisode)
            PlayerButton(
                label = if (isPlaying) "Pause" else "Play",
                icon = if (isPlaying) "bi-pause-fill" else "bi-play-fill",
                shortcut = "K",
                onClick = onTogglePlayback,
            )
            EpisodeSkipButton(episodes.next, isNext = true, onPlayEpisode)
            PlayerButton("Stop", "bi-stop-fill") { playerMediaLinkId.value = null }
        }

        Div({ classes("as-player-extras") }) {
            VolumeControl(player)
            onToggleTracks?.let {
                PlayerButton(PLAYER_MENU, "bi-sliders", id = PLAYER_MENU_BUTTON, isExpanded = isChoosingTracks, onClick = it)
            }
            PictureInPictureButton(player)
        }
    }
}

@Composable
private fun MediaTitle(
    mediaItem: MediaItem,
    onEnterMiniMode: () -> Unit,
) {
    LinkedText(
        url = "/media/${mediaItem.rootMetadataId ?: mediaItem.mediaId}",
        afterClick = onEnterMiniMode,
        singleLine = true,
    ) { Text(mediaItem.contentTitle) }
    // Or the name of an extra.
    val season = mediaItem.subtitle1 ?: return
    val episode = mediaItem.subtitle2
    if (episode == null) {
        Div { Text(season) }
        return
    }
    Div({ classes("d-flex", "gap-2") }) {
        LinkedText(
            url = "/media/${mediaItem.parentMetadataId}",
            afterClick = onEnterMiniMode,
            singleLine = true,
            attrs = { classes("flex-shrink-0") },
        ) { Text(season) }
        Text("·")
        LinkedText(
            url = "/media/${mediaItem.mediaId}",
            afterClick = onEnterMiniMode,
            singleLine = true,
        ) { Text(episode) }
    }
}

@Composable
private fun PictureInPictureButton(player: VjsPlayer) {
    var isAvailable by remember { mutableStateOf(false) }
    var isActive by remember { mutableStateOf(false) }
    PlayerEvents(player, "loadedmetadata", "enterpictureinpicture", "leavepictureinpicture") {
        isAvailable = document["pictureInPictureEnabled"] == true
        isActive = document["pictureInPictureElement"] != null
    }
    if (isAvailable) {
        PlayerButton(
            label = if (isActive) "Exit picture-in-picture" else "Picture-in-picture",
            icon = if (isActive) "bi-pip-fill" else "bi-pip",
        ) { if (isActive) player.exitPictureInPicture() else player.requestPictureInPicture() }
    }
}

@Composable
private fun VolumeControl(player: VjsPlayer) {
    var volume by remember { mutableStateOf(player.volume()) }
    var isMuted by remember { mutableStateOf(player.muted()) }
    PlayerEvents(player, "volumechange") {
        volume = player.volume()
        isMuted = player.muted()
        localStorage.setItem(VOLUME_KEY, volume.toString())
        localStorage.setItem(MUTED_KEY, isMuted.toString())
    }
    PlayerButton(
        label = if (isMuted) "Unmute" else "Mute",
        icon = when {
            isMuted -> "bi-volume-mute-fill"
            volume == 0f -> "bi-volume-off-fill"
            volume < 0.5f -> "bi-volume-down-fill"
            else -> "bi-volume-up-fill"
        },
        shortcut = "M",
    ) { player.muted(!player.muted()) }
    Input(InputType.Range) {
        classes("as-player-volume")
        attr("aria-label", "Volume")
        min("0")
        max("100")
        step(100 / VOLUME_STEPS)
        value(if (isMuted) 0 else (volume * 100).roundToInt())
        onInput { event ->
            player.muted(false)
            player.volume((event.value?.toFloat() ?: 0f) / 100)
        }
        // Gives the arrow keys back to the player.
        onMouseUp { (it.target as? HTMLElement)?.blur() }
    }
}

/** Runs [onEvent] now and after every one of the [events]. */
@Composable
private fun PlayerEvents(
    player: VjsPlayer,
    vararg events: String,
    onEvent: () -> Unit,
) {
    DisposableEffect(player) {
        onEvent()
        events.forEach { player.on(it, onEvent) }
        onDispose { events.forEach { player.off(it, onEvent) } }
    }
}

/** Continue with the volume that was used last, of which only the part [loudness] is heard. */
fun VjsPlayer.restoreVolume(loudness: Float = 1f) {
    volume((localStorage.getItem(VOLUME_KEY)?.toFloatOrNull() ?: 1f) * loudness)
    localStorage.getItem(MUTED_KEY)?.toBoolean()?.let(::muted)
}

/** @return the new volume in percent. */
fun VjsPlayer.changeVolume(steps: Int): Int {
    // It can't get quieter, and the volume is needed again when the sound is turned on.
    if (muted() && steps < 0) return 0
    val current = if (muted()) 0 else (volume() * VOLUME_STEPS).roundToInt()
    val new = (current + steps).coerceIn(0, VOLUME_STEPS)
    volume(new / VOLUME_STEPS.toFloat())
    if (steps > 0) muted(false)
    return new * 100 / VOLUME_STEPS
}

/** Offers to continue behind [marker], in the place of the next episode. */
@Composable
fun SkipButton(
    marker: MediaMarker?,
    isInMiniMode: Boolean,
    onSkip: (MediaMarker) -> Unit,
) {
    // Exists before the button, otherwise screen readers wouldn't announce it.
    Div({
        classes("as-player-skip")
        if (isInMiniMode) classes("is-mini")
        attr("role", "status")
    }) {
        if (marker != null) {
            Button({
                classes("btn", "btn-light")
                style { fontSize(16.px) }
                onMouseDown { it.preventDefault() }
                onClick { onSkip(marker) }
            }) { Text("Skip ${marker.type.name.lowercase()}") }
        }
    }
}
