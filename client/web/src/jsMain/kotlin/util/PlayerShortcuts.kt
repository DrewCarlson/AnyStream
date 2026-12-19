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
package anystream.util

import anystream.presentation.player.DELAY_STEP
import org.w3c.dom.Element
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

val SEEK_STEP = 10.seconds
private val LARGE_SEEK_STEP = 30.seconds

private val ARROWS = setOf("ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown")

sealed interface PlayerShortcut {
    /** Whether it continues while the key is held down. */
    val isRepeatable: Boolean get() = false

    data object TogglePlayback : PlayerShortcut

    data class SeekBy(
        val offset: Duration,
    ) : PlayerShortcut {
        override val isRepeatable get() = true
    }

    /** @param share of the runtime. */
    data class SeekTo(
        val share: Double,
    ) : PlayerShortcut

    data class ChangeVolume(
        val steps: Int,
    ) : PlayerShortcut {
        override val isRepeatable get() = true
    }

    data object ToggleSound : PlayerShortcut

    data object ToggleFullscreen : PlayerShortcut

    data object ToggleSubtitles : PlayerShortcut

    data class DelaySubtitles(
        val step: Duration,
    ) : PlayerShortcut {
        override val isRepeatable get() = true
    }

    data object PreviousEpisode : PlayerShortcut

    data object NextEpisode : PlayerShortcut

    data object ShowKeys : PlayerShortcut

    /** Close what is open. */
    data object Back : PlayerShortcut
}

/** What has the focus, because some keys already have a meaning there. */
enum class KeyTarget { OTHER, BUTTON, SLIDER, TEXT }

fun Element?.toKeyTarget(): KeyTarget =
    when {
        this == null -> KeyTarget.OTHER
        closest("input[type=range]") != null -> KeyTarget.SLIDER
        closest("button, a[href], summary, input[type=checkbox], input[type=radio]") != null -> KeyTarget.BUTTON
        closest("input, textarea, select, [contenteditable]:not([contenteditable=false])") != null -> KeyTarget.TEXT
        else -> KeyTarget.OTHER
    }

/**
 * @param key of the keyboard event, which must not have the modifiers of the browser's own shortcuts.
 * @param isMenuOpen the arrows then move through the menu.
 */
fun playerShortcut(
    key: String,
    target: KeyTarget = KeyTarget.OTHER,
    isMenuOpen: Boolean = false,
): PlayerShortcut? {
    if (target == KeyTarget.TEXT) return null
    if (key == " " && target == KeyTarget.BUTTON) return null
    if (key in ARROWS && (isMenuOpen || target == KeyTarget.SLIDER)) return null
    return when (key.lowercase()) {
        " ", "k" -> PlayerShortcut.TogglePlayback
        "arrowleft" -> PlayerShortcut.SeekBy(-SEEK_STEP)
        "arrowright" -> PlayerShortcut.SeekBy(SEEK_STEP)
        "j" -> PlayerShortcut.SeekBy(-LARGE_SEEK_STEP)
        "l" -> PlayerShortcut.SeekBy(LARGE_SEEK_STEP)
        "arrowup" -> PlayerShortcut.ChangeVolume(1)
        "arrowdown" -> PlayerShortcut.ChangeVolume(-1)
        "m" -> PlayerShortcut.ToggleSound
        "f" -> PlayerShortcut.ToggleFullscreen
        "c" -> PlayerShortcut.ToggleSubtitles
        "g" -> PlayerShortcut.DelaySubtitles(-DELAY_STEP)
        "h" -> PlayerShortcut.DelaySubtitles(DELAY_STEP)
        "p" -> PlayerShortcut.PreviousEpisode
        "n" -> PlayerShortcut.NextEpisode
        "?" -> PlayerShortcut.ShowKeys
        "escape" -> PlayerShortcut.Back
        else -> key.singleOrNull()?.takeIf { it in '0'..'9' }?.let { PlayerShortcut.SeekTo(it.digitToInt() / 10.0) }
    }
}

/** @property keys as they are on the keyboard. */
data class PlayerKeys(
    val action: String,
    val keys: List<String>,
)

/** What [playerShortcut] understands, for the user. */
val PLAYER_KEYS = listOf(
    PlayerKeys("Play or pause", listOf("Space", "K")),
    PlayerKeys("Back or forward 10 seconds", listOf("←", "→")),
    PlayerKeys("Back or forward 30 seconds", listOf("J", "L")),
    PlayerKeys("Go to 0% to 90% of the video", listOf("0–9")),
    PlayerKeys("Previous or next episode", listOf("P", "N")),
    PlayerKeys("Volume up or down", listOf("↑", "↓")),
    PlayerKeys("Sound on or off", listOf("M")),
    PlayerKeys("Subtitles on or off", listOf("C")),
    PlayerKeys("Subtitles earlier or later", listOf("G", "H")),
    PlayerKeys("Full screen", listOf("F")),
    PlayerKeys("Close the settings, then the large player", listOf("Esc")),
    PlayerKeys("These shortcuts", listOf("?")),
)
