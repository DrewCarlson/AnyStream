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
import anystream.components.activity.BiIcon
import anystream.components.media.EndTime
import anystream.components.together.TOGETHER_LABEL
import anystream.libs.VjsPlayer
import anystream.models.MediaItem
import anystream.models.MediaMarker
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.PlayNext
import anystream.presentation.player.playingTimeLeft
import anystream.util.SEEK_STEP
import anystream.util.formatProgressAndRuntime
import anystream.util.formatted
import kotlinx.browser.document
import kotlinx.browser.localStorage
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.max
import org.jetbrains.compose.web.attributes.min
import org.jetbrains.compose.web.attributes.step
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import org.w3c.dom.get
import kotlin.math.roundToInt
import kotlin.time.Duration

const val PLAYER_MENU = "Settings"
const val TRACKS_MENU = "Audio and subtitles"
const val CLOSE_PLAYER = "Close player"
const val REPORT_PROBLEM = "Report a problem"
const val PLAYER_MENU_BUTTON = "player-menu-button"
const val TRACKS_MENU_BUTTON = "player-tracks-button"
const val TOGETHER_BUTTON = "player-together-button"

private const val VOLUME_KEY = "PLAYER_VOLUME"
private const val MUTED_KEY = "PLAYER_MUTED"

/** Of the volume, from silent to full. */
private const val VOLUME_STEPS = 20

/**
 * @param shortcut the key that does the same.
 * @param number inside of the [icon].
 */
@Composable
fun PlayerButton(
    label: String,
    icon: String,
    shortcut: String? = null,
    id: String? = null,
    isExpanded: Boolean? = null,
    number: Long? = null,
    onClick: () -> Unit,
) {
    Button({
        classes("as-player-button")
        id?.let(::id)
        attr("type", "button")
        // Tooltips outside of the player aren't visible in fullscreen.
        attr("data-tooltip", if (shortcut == null) label else "$label ($shortcut)")
        attr("aria-label", label)
        isExpanded?.let { attr("aria-expanded", it.toString()) }
        // Otherwise space would press it again after it was clicked, instead of pausing.
        onMouseDown { it.preventDefault() }
        onClick { onClick() }
    }) {
        BiIcon(icon)
        number?.let {
            Span({
                classes("as-player-number")
                attr("aria-hidden", "true")
            }) { Text(it.toString()) }
        }
    }
}

@Composable
fun PlayerTopBar(
    isVisible: Boolean,
    isFullscreen: Boolean,
    mediaItem: MediaItem?,
    onEnterMiniMode: () -> Unit,
    onShowDevices: (() -> Unit)?,
    onClose: () -> Unit,
) {
    Div({
        classes("as-player-top-bar")
        if (!isVisible) classes("is-hidden")
    }) {
        PlayerButton("Small player", "bi-chevron-down", "Esc".takeUnless { isFullscreen }, onClick = onEnterMiniMode)
        Div({ classes("as-player-info") }) { mediaItem?.let { MediaTitle(it, onEnterMiniMode) } }
        CastButton()
        onShowDevices?.let { PlayerButton(TOGETHER_LABEL, "bi-display", id = TOGETHER_BUTTON, onClick = it) }
        PlayerButton(CLOSE_PLAYER, "bi-x-lg", onClick = onClose)
    }
}

/** What only the large player has room for. */
class LargeControls(
    val openMenu: PlayerMenu?,
    /** Null closes the open one. */
    val onMenuChange: (PlayerMenu?) -> Unit,
    val hasSubtitles: Boolean,
    val isFullscreen: Boolean,
    /** Null when the browser can't do it. */
    val onToggleFullscreen: (() -> Unit)?,
    val onSeekBy: (Duration) -> Unit,
    val seekBar: @Composable () -> Unit,
)

/**
 * @param duration zero while it is unknown.
 * @param large null in the small player.
 */
@Composable
fun PlaybackControls(
    isVisible: Boolean,
    player: VjsPlayer,
    isPlaying: Boolean,
    onTogglePlayback: () -> Unit,
    position: Duration,
    duration: Duration,
    speed: Float,
    mediaItem: MediaItem?,
    episodes: AdjacentEpisodes,
    onPlayEpisode: (PlayNext) -> Unit,
    onEnterMiniMode: () -> Unit,
    onClose: () -> Unit,
    large: LargeControls?,
) {
    Div({
        classes("as-player-controls")
        if (!isVisible) classes("is-hidden")
    }) {
        if (large == null) {
            Div({ classes("as-player-info") }) {
                mediaItem?.let { MediaTitle(it, onEnterMiniMode) }
                Div({ classes("as-player-time") }) {
                    Text(if (duration.isPositive()) formatProgressAndRuntime(position, duration) else "")
                }
            }
        } else {
            Div({ classes("as-player-timeline") }) {
                Span({ classes("as-player-time") }) { Text(position.formatted()) }
                large.seekBar()
                Span({ classes("as-player-time") }) { Text(if (duration.isPositive()) duration.formatted() else "") }
                playingTimeLeft(position, duration, speed.toDouble())?.let { Span({ classes("as-player-end") }) { EndTime(it) } }
            }
            Div({ classes("as-player-sound") }) { VolumeControl(player) }
        }

        Div({ classes("as-player-buttons") }) {
            EpisodeSkipButton(episodes.previous, isNext = false, onPlayEpisode)
            large?.let { SeekButton("Back", "bi-arrow-counterclockwise", "←") { it.onSeekBy(-SEEK_STEP) } }
            PlayerButton(
                label = if (isPlaying) "Pause" else "Play",
                icon = if (isPlaying) "bi-pause-fill" else "bi-play-fill",
                shortcut = "K",
                onClick = onTogglePlayback,
            )
            large?.let { SeekButton("Forward", "bi-arrow-clockwise", "→") { it.onSeekBy(SEEK_STEP) } }
            EpisodeSkipButton(episodes.next, isNext = true, onPlayEpisode)
        }

        Div({ classes("as-player-extras") }) {
            if (large == null) {
                VolumeControl(player)
                PictureInPictureButton(player)
                PlayerButton(CLOSE_PLAYER, "bi-x-lg", onClick = onClose)
            } else {
                LargeExtras(player, large)
            }
        }
    }
}

@Composable
private fun SeekButton(
    direction: String,
    icon: String,
    shortcut: String,
    onClick: () -> Unit,
) {
    val seconds = SEEK_STEP.inWholeSeconds
    PlayerButton("$direction $seconds seconds", icon, shortcut, number = seconds, onClick = onClick)
}

@Composable
private fun LargeExtras(
    player: VjsPlayer,
    controls: LargeControls,
) {
    val openMenu = controls.openMenu
    val areTracksOpen = openMenu == PlayerMenu.TRACKS
    PlayerButton(
        label = TRACKS_MENU,
        icon = if (controls.hasSubtitles) "bi-badge-cc-fill" else "bi-badge-cc",
        id = TRACKS_MENU_BUTTON,
        isExpanded = areTracksOpen,
    ) { controls.onMenuChange(PlayerMenu.TRACKS.takeUnless { areTracksOpen }) }
    val areSettingsOpen = openMenu != null && !areTracksOpen
    PlayerButton(PLAYER_MENU, "bi-gear", id = PLAYER_MENU_BUTTON, isExpanded = areSettingsOpen) {
        controls.onMenuChange(PlayerMenu.SETTINGS.takeUnless { areSettingsOpen })
    }
    PictureInPictureButton(player)
    controls.onToggleFullscreen?.let {
        PlayerButton(
            label = if (controls.isFullscreen) "Leave full screen" else "Full screen",
            icon = if (controls.isFullscreen) "bi-fullscreen-exit" else "bi-fullscreen",
            shortcut = "F",
            onClick = it,
        )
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
        attrs = { classes("as-player-title") },
    ) { Text(mediaItem.contentTitle) }
    // Or the name of an extra.
    val season = mediaItem.subtitle1 ?: return
    val episode = mediaItem.subtitle2
    if (episode == null) {
        Div({ classes("as-player-subtitle") }) { Text(season) }
        return
    }
    Div({ classes("as-player-subtitle") }) {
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
        StoredVolume(volume, isMuted).save()
    }
    PlayerButton(if (isMuted) "Unmute" else "Mute", volumeIcon(volume, isMuted), "M") { player.muted(!player.muted()) }
    VolumeSlider(volume, isMuted) {
        player.muted(false)
        player.volume(it)
    }
}

fun volumeIcon(
    volume: Float,
    isMuted: Boolean,
): String =
    when {
        isMuted -> "bi-volume-mute-fill"
        volume == 0f -> "bi-volume-off-fill"
        volume < 0.5f -> "bi-volume-down-fill"
        else -> "bi-volume-up-fill"
    }

@Composable
fun VolumeSlider(
    volume: Float,
    isMuted: Boolean,
    onChange: (Float) -> Unit,
) {
    val percent = if (isMuted) 0 else (volume * 100).roundToInt()
    Input(InputType.Range) {
        classes("as-player-volume")
        attr("aria-label", "Volume")
        min("0")
        max("100")
        step(100 / VOLUME_STEPS)
        style { property("--played", "$percent%") }
        value(percent)
        onInput { event -> onChange((event.value?.toFloat() ?: 0f) / 100) }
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

/** What the user has chosen last, for videos and music. */
data class StoredVolume(
    val volume: Float,
    val isMuted: Boolean,
) {
    fun save() {
        localStorage.setItem(VOLUME_KEY, volume.toString())
        localStorage.setItem(MUTED_KEY, isMuted.toString())
    }

    companion object {
        fun load() = StoredVolume(localStorage.getItem(VOLUME_KEY)?.toFloatOrNull() ?: 1f, localStorage.getItem(MUTED_KEY).toBoolean())
    }
}

/** Continue with the volume that was used last, of which only the part [loudness] is heard. */
fun VjsPlayer.restoreVolume(loudness: Float = 1f) {
    val stored = StoredVolume.load()
    volume(stored.volume * loudness)
    muted(stored.isMuted)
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
                classes("as-player-pill")
                attr("type", "button")
                onMouseDown { it.preventDefault() }
                onClick { onSkip(marker) }
            }) {
                BiIcon("bi-skip-forward-fill")
                Text("Skip ${marker.type.name.lowercase()}")
            }
        }
    }
}
