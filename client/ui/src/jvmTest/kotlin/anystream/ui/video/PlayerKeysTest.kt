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

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import anystream.ui.video.PlayerAction.BACK
import anystream.ui.video.PlayerAction.BACKWARD
import anystream.ui.video.PlayerAction.CLOSE
import anystream.ui.video.PlayerAction.FORWARD
import anystream.ui.video.PlayerAction.NEXT_EPISODE
import anystream.ui.video.PlayerAction.PAUSE
import anystream.ui.video.PlayerAction.PLAY
import anystream.ui.video.PlayerAction.PREVIOUS_EPISODE
import anystream.ui.video.PlayerAction.SHOW_CONTROLS
import anystream.ui.video.PlayerAction.SHOW_OPTIONS
import anystream.ui.video.PlayerAction.TOGGLE_FULLSCREEN
import anystream.ui.video.PlayerAction.TOGGLE_PLAYING
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

private fun focusState(
    isFocused: Boolean,
    hasFocus: Boolean = isFocused,
) = object : FocusState {
    override val isFocused = isFocused
    override val hasFocus = hasFocus
    override val isCaptured = false
}

@OptIn(InternalComposeUiApi::class)
internal fun keyEvent(
    key: Key,
    type: KeyEventType,
    isCtrlPressed: Boolean = false,
) = KeyEvent(key, type, isCtrlPressed = isCtrlPressed)

class PlayerKeysTest :
    FunSpec({
        test("every key does what fits to the focus") {
            val ok = listOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)
            // In the order of PlayerFocus: player, seek bar, controls, skip button, panel.
            val table = ok.associateWith { listOf(TOGGLE_PLAYING, TOGGLE_PLAYING, null, null, null) } + mapOf(
                Key.Spacebar to listOf(TOGGLE_PLAYING, TOGGLE_PLAYING, null, TOGGLE_PLAYING, null),
                Key.DirectionLeft to listOf(BACKWARD, BACKWARD, null, BACKWARD, null),
                Key.DirectionRight to listOf(FORWARD, FORWARD, null, FORWARD, null),
                Key.DirectionUp to listOf(SHOW_CONTROLS, null, null, SHOW_CONTROLS, null),
                Key.DirectionDown to listOf(SHOW_CONTROLS, null, null, SHOW_CONTROLS, null),
                Key.Tab to listOf(SHOW_CONTROLS, null, null, null, null),
                Key.MediaRewind to List(4) { BACKWARD } + null,
                Key.MediaFastForward to List(4) { FORWARD } + null,
                Key.MediaPlayPause to List(5) { TOGGLE_PLAYING },
                Key.MediaPlay to List(5) { PLAY },
                Key.MediaPause to List(5) { PAUSE },
                Key.MediaPrevious to List(5) { PREVIOUS_EPISODE },
                Key.MediaNext to List(5) { NEXT_EPISODE },
                Key.MediaStop to List(5) { CLOSE },
                Key.Captions to List(4) { SHOW_OPTIONS } + null,
                Key.MediaAudioTrack to List(4) { SHOW_OPTIONS } + null,
                Key.Menu to List(4) { SHOW_OPTIONS } + null,
                Key.F to List(5) { TOGGLE_FULLSCREEN },
                Key.Escape to List(5) { BACK },
                Key.Back to List(5) { BACK },
                Key.VolumeUp to List(5) { null },
                Key.A to List(5) { null },
                Key.Unknown to List(5) { null },
            )
            table.forEach { (key, actions) ->
                withClue(key) { PlayerFocus.entries.map { playerAction(key, it) } shouldBe actions }
            }
        }

        class Keyboard {
            val time = TestTimeSource()
            val actions = mutableListOf<Pair<PlayerAction, Boolean>>()
            val keys = PlayerKeys(time) { action, isRepeat -> actions += action to isRepeat }

            fun press(
                key: Key,
                focus: PlayerFocus = PlayerFocus.PLAYER,
                isCtrlPressed: Boolean = false,
            ) = keys.handle(keyEvent(key, KeyEventType.KeyDown, isCtrlPressed), focus)

            fun release(
                key: Key,
                focus: PlayerFocus = PlayerFocus.PLAYER,
            ) = keys.handle(keyEvent(key, KeyEventType.KeyUp), focus)
        }

        test("a held key repeats only seeking and belongs to what it started") {
            Keyboard().run {
                press(Key.Enter) shouldBe true
                // Pausing has moved the focus, the button must not be pressed too.
                press(Key.Enter, PlayerFocus.CONTROLS) shouldBe true
                release(Key.Enter, PlayerFocus.CONTROLS) shouldBe true
                actions shouldBe listOf(TOGGLE_PLAYING to false)

                press(Key.Enter, PlayerFocus.CONTROLS) shouldBe false
                release(Key.Enter, PlayerFocus.CONTROLS) shouldBe false

                actions.clear()
                press(Key.DirectionRight)
                press(Key.DirectionRight)
                release(Key.DirectionRight)
                press(Key.DirectionRight)
                actions shouldBe listOf(FORWARD to false, FORWARD to true, FORWARD to false)
            }
        }

        test("a missed release doesn't block the key") {
            Keyboard().run {
                press(Key.Spacebar)
                time += 2.seconds
                press(Key.Spacebar)
                actions shouldBe listOf(TOGGLE_PLAYING to false, TOGGLE_PLAYING to false)
            }
        }

        test("shortcuts of the system are left alone") {
            Keyboard().run {
                press(Key.F, isCtrlPressed = true) shouldBe false
                actions shouldBe emptyList()
            }
        }

        fun KeySeek.press(
            isForward: Boolean = true,
            isRepeat: Boolean = false,
            position: Duration = 1.hours,
        ) = move(isForward, isRepeat, position, duration = 2.hours)

        test("presses add up and stay within the video") {
            val seek = KeySeek()
            repeat(3) { seek.press() }
            // The position moves on while the user decides.
            seek.press(isForward = false, position = 1.hours + 1.seconds)
            seek.take() shouldBe 1.hours + 20.seconds
            seek.take() shouldBe null
            seek.press(isForward = false, position = 3.seconds)
            seek.take() shouldBe ZERO
            seek.press(position = 2.hours - 3.seconds)
            seek.take() shouldBe 2.hours
            seek.move(isForward = true, isRepeat = false, position = ZERO, duration = ZERO)
            seek.target shouldBe null
        }

        test("a held key gets faster, however often it is repeated") {
            listOf(30.milliseconds, 100.milliseconds).forEach { interval ->
                val time = TestTimeSource()
                val seek = KeySeek(time)
                seek.press(position = ZERO)
                val distances = List(8) {
                    val before = checkNotNull(seek.target)
                    repeat((1.seconds / interval).toInt()) {
                        time += interval
                        seek.press(isRepeat = true)
                    }
                    checkNotNull(seek.target) - before
                }
                distances.first() shouldBe distances.min()
                (distances.first() <= 1.minutes) shouldBe true
                distances.zipWithNext().all { (a, b) -> a <= b || a > 4.minutes } shouldBe true
                (distances.last() in 4.minutes..5.minutes) shouldBe true
            }
        }

        test("the focus is known in whatever order it is reported") {
            val focus = PlayerFocusState()
            focus.isLost shouldBe true
            focus.onPlayerFocusChanged(focusState(isFocused = true))
            focus.current shouldBe PlayerFocus.PLAYER
            focus.onPlayerFocusChanged(focusState(isFocused = false, hasFocus = true))
            focus.current shouldBe PlayerFocus.CONTROLS
            focus.onPartFocusChanged(PlayerFocus.SEEK_BAR, true)
            focus.onPartFocusChanged(PlayerFocus.SKIP_BUTTON, true)
            focus.onPartFocusChanged(PlayerFocus.SEEK_BAR, false)
            focus.current shouldBe PlayerFocus.SKIP_BUTTON
            // It was removed, so nothing else reports it.
            focus.onPlayerFocusChanged(focusState(isFocused = false))
            focus.isLost shouldBe true
            focus.onPlayerFocusChanged(focusState(isFocused = false, hasFocus = true))
            focus.current shouldBe PlayerFocus.CONTROLS
        }
    })
