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
package anystream.ui.video

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal enum class PlayerAction {
    TOGGLE_PLAYING,
    PLAY,
    PAUSE,
    BACKWARD,
    FORWARD,
    PREVIOUS_EPISODE,
    NEXT_EPISODE,
    SHOW_CONTROLS,
    SHOW_OPTIONS,
    TOGGLE_FULLSCREEN,
    BACK,
    CLOSE,
}

/** What the keys of a keyboard or remote control act on. */
internal enum class PlayerFocus {
    /** The picture, nothing is focused visibly. */
    PLAYER,
    SEEK_BAR,
    CONTROLS,
    SKIP_BUTTON,

    /** Something in front of the player, like the playback options, an error or what is up next. */
    PANEL,
}

/** Knows what has the focus, the parts of the player report it in any order. */
@Stable
internal class PlayerFocusState {
    /** Null before anything was focused, too. */
    private var player: FocusState? by mutableStateOf(null)
    private var part: PlayerFocus? by mutableStateOf(null)

    /** While it is true the player receives no keys. */
    val isLost: Boolean get() = player?.hasFocus != true

    val current: PlayerFocus get() = if (isLost || player?.isFocused == true) PlayerFocus.PLAYER else part ?: PlayerFocus.CONTROLS

    val isInControls: Boolean get() = current == PlayerFocus.CONTROLS || current == PlayerFocus.SEEK_BAR

    val isInPrompt: Boolean get() = current == PlayerFocus.SKIP_BUTTON

    /** @param state of the element around all parts. */
    fun onPlayerFocusChanged(state: FocusState) {
        player = state
        // Parts that are removed don't always report it.
        if (!state.hasFocus || state.isFocused) part = null
    }

    fun onPartFocusChanged(
        target: PlayerFocus,
        hasFocus: Boolean,
    ) {
        if (hasFocus) {
            part = target
        } else if (part == target) {
            part = null
        }
    }
}

/** @return null when the key moves the focus or presses what is focused. */
internal fun playerAction(
    key: Key,
    focus: PlayerFocus,
): PlayerAction? =
    when (key) {
        Key.Unknown -> null
        Key.Escape, Key.Back -> PlayerAction.BACK
        Key.MediaPlayPause -> PlayerAction.TOGGLE_PLAYING
        Key.MediaPlay -> PlayerAction.PLAY
        Key.MediaPause -> PlayerAction.PAUSE
        Key.MediaRewind, Key.MediaSkipBackward, Key.MediaStepBackward -> PlayerAction.BACKWARD.takeIf { focus != PlayerFocus.PANEL }
        Key.MediaFastForward, Key.MediaSkipForward, Key.MediaStepForward -> PlayerAction.FORWARD.takeIf { focus != PlayerFocus.PANEL }
        Key.MediaPrevious -> PlayerAction.PREVIOUS_EPISODE
        Key.MediaNext -> PlayerAction.NEXT_EPISODE
        Key.MediaStop -> PlayerAction.CLOSE
        Key.Captions, Key.MediaAudioTrack, Key.Menu, Key.Settings -> PlayerAction.SHOW_OPTIONS.takeIf { focus != PlayerFocus.PANEL }
        Key.F -> PlayerAction.TOGGLE_FULLSCREEN
        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> PlayerAction.TOGGLE_PLAYING.takeIf { focus.isPicture }
        Key.Spacebar -> PlayerAction.TOGGLE_PLAYING.takeIf { focus.pausesWithSpace }
        Key.DirectionLeft -> PlayerAction.BACKWARD.takeIf { focus.isPicture || focus == PlayerFocus.SKIP_BUTTON }
        Key.DirectionRight -> PlayerAction.FORWARD.takeIf { focus.isPicture || focus == PlayerFocus.SKIP_BUTTON }
        Key.DirectionUp, Key.DirectionDown -> PlayerAction.SHOW_CONTROLS.takeIf { focus.isOutsideControls }
        Key.Tab -> PlayerAction.SHOW_CONTROLS.takeIf { focus == PlayerFocus.PLAYER }
        else -> null
    }

/** Unlike keys that phones have too, like those for the volume, headphones or going back. */
internal val Key.isNavigation: Boolean
    get() = when (this) {
        Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.Tab, Key.Escape -> true
        Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight -> true
        else -> false
    }

internal val Key.isSideways: Boolean get() = this == Key.DirectionLeft || this == Key.DirectionRight

private val PlayerFocus.isPicture: Boolean get() = this == PlayerFocus.PLAYER || this == PlayerFocus.SEEK_BAR

/** A button that has just appeared must not take the space bar. */
private val PlayerFocus.pausesWithSpace: Boolean get() = isPicture || this == PlayerFocus.SKIP_BUTTON

private val PlayerFocus.isOutsideControls: Boolean
    get() = this == PlayerFocus.PLAYER || this == PlayerFocus.SKIP_BUTTON

/** Only Android does this by itself. Has to be called for keys that nothing else has used. */
internal fun FocusManager.moveFocus(event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val direction = when (event.key) {
        Key.DirectionUp -> FocusDirection.Up
        Key.DirectionDown -> FocusDirection.Down
        Key.DirectionLeft -> FocusDirection.Left
        Key.DirectionRight -> FocusDirection.Right
        else -> return false
    }
    return moveFocus(direction)
}

/** Keys are repeated faster than this, a longer pause means that the release was missed. */
private val MAX_REPEAT_PAUSE = 1.seconds

/** Turns key events into actions. What was started by pressing a key keeps it until it is released. */
internal class PlayerKeys(
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val onAction: (action: PlayerAction, isRepeat: Boolean) -> Unit,
) {
    private var held: Pair<Key, PlayerAction>? = null
    private var pressedAt: TimeMark = timeSource.markNow()

    /** @return whether the event was used, so nothing else may handle it. */
    fun handle(
        event: KeyEvent,
        focus: PlayerFocus,
    ): Boolean {
        val held = held?.takeIf { (key) -> key == event.key }
        if (event.type == KeyEventType.KeyUp) {
            if (held != null) this.held = null
            return held != null
        }
        if (event.type != KeyEventType.KeyDown || event.isAltPressed || event.isCtrlPressed || event.isMetaPressed) return false
        val isRepeat = held != null && pressedAt.elapsedNow() < MAX_REPEAT_PAUSE
        val action = (if (isRepeat) held.second else playerAction(event.key, focus)) ?: return false
        this.held = event.key to action
        pressedAt = timeSource.markNow()
        val canRepeat = action == PlayerAction.BACKWARD || action == PlayerAction.FORWARD
        if (!isRepeat || canRepeat) onAction(action, isRepeat)
        return true
    }
}

/** How long to wait for another key before seeking. */
internal val KEY_SEEK_DELAY = 600.milliseconds
internal val KEY_SEEK_STEP = 10.seconds
private const val MAX_KEY_SEEK_STEPS = 6

/** How often a held key moves the position, and after how many times it moves it further. */
private val KEY_REPEAT_INTERVAL = 200.milliseconds
private const val REPEATS_PER_SPEED = 5

/** Collects where keys want to seek to, because every seek can restart a conversion on the server. */
@Stable
internal class KeySeek(
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    /** Null while there is nothing to seek to. */
    var target: Duration? by mutableStateOf(null)
        private set

    /** Changes with every key. */
    var presses by mutableIntStateOf(0)
        private set

    private var repeats = 0
    private var movedAt: TimeMark = timeSource.markNow()

    /** @param position that is played. */
    fun move(
        isForward: Boolean,
        isRepeat: Boolean,
        position: Duration,
        duration: Duration,
    ) {
        if (!duration.isPositive()) return
        presses++
        if (!isRepeat) {
            repeats = 0
        } else if (movedAt.elapsedNow() < KEY_REPEAT_INTERVAL) {
            return
        } else {
            repeats++
        }
        movedAt = timeSource.markNow()
        val distance = KEY_SEEK_STEP * minOf(1 + repeats / REPEATS_PER_SPEED, MAX_KEY_SEEK_STEPS)
        target = ((target ?: position) + if (isForward) distance else -distance).coerceIn(ZERO, duration)
    }

    /** @return where to seek to now. */
    fun take(): Duration? = target.also { target = null }
}
