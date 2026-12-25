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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.components.activity.BiIcon
import anystream.presentation.player.ButtonReveal
import anystream.presentation.player.REVEAL_TIME
import kotlinx.browser.document
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.Element
import org.w3c.dom.events.Event

/** As long as the styles need. */
private const val FADE_TIME = 200L

/** Goes on somewhere else in the video, or behind it. */
class PlayerPill(
    val label: String,
    val icon: String,
    val onClick: () -> Unit,
)

/**
 * Buttons on the picture. The first one shows itself while [reveal] is active, all of them are there with the controls.
 *
 * @param isRaised above the place of the controls. It must not depend on whether they are visible: the mouse shows them on its way
 *   to the button, which would then move away from it.
 * @param isPlaying the time of [reveal] only passes then.
 * @param isCovered hides them for a while, so that they go on afterwards instead of being announced again.
 * @param onHoverChange whether the mouse is over the buttons.
 */
@Composable
fun PlayerPills(
    pills: List<PlayerPill>,
    reveal: ButtonReveal,
    areControlsVisible: Boolean,
    isRaised: Boolean,
    isPlaying: Boolean,
    isCovered: Boolean = false,
    isInMiniMode: Boolean = false,
    onHoverChange: (Boolean) -> Unit = {},
) {
    // From when a finger or the mouse goes down until it is up again. They stay visible, or the click would miss them.
    var isPressed by remember { mutableStateOf(false) }
    val isVisible = pills.isNotEmpty() && !isCovered && (areControlsVisible || reveal.isActive || isPressed)
    var isHovered by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    val currentOnHoverChange by rememberUpdatedState(onHoverChange)
    LaunchedEffect(isHovered) { currentOnHoverChange(isHovered) }
    val isHeld by rememberUpdatedState(!isVisible || !isPlaying || isHovered || isFocused || isPressed)
    if (reveal.isActive) LaunchedEffect(reveal) { reveal.countDown { isHeld } }

    // They stay the same while they fade out.
    val shown = remember { ShownPills() }
    var hasLeft by remember { mutableStateOf(true) }
    val isOffered = pills.isNotEmpty()
    if (isOffered) shown.pills = pills
    LaunchedEffect(isOffered) {
        if (!isOffered) delay(FADE_TIME)
        hasLeft = !isOffered
        if (!isOffered) {
            // What is removed doesn't tell that the mouse or the focus has left it.
            isHovered = false
            isFocused = false
            isPressed = false
        }
    }
    LaunchedEffect(pills.firstOrNull()?.label) {
        // Another button can take the place of the one that had the focus.
        if (shown.element?.contains(document.activeElement) != true) isFocused = false
        isPressed = false
    }
    Div({
        classes("as-player-skip")
        if (isVisible) classes("is-visible")
        if (isRaised) classes("is-raised")
        if (isInMiniMode) classes("is-mini")
        onFocusIn { isFocused = true }
        onFocusOut { isFocused = false }
        onClick {
            // Whoever has just used a button isn't about to press the next one.
            isHovered = false
            isFocused = false
        }
        ref { element ->
            shown.element = element

            // A finger never leaves again.
            val onMouse: (Event) -> Unit = { if (it.asDynamic().pointerType != "touch") isHovered = true }
            element.addEventListener("pointerenter", onMouse)
            element.addEventListener("pointermove", onMouse)
            element.addEventListener("pointerdown", { isPressed = true })
            element.addEventListener("pointerup", { isPressed = false })
            element.addEventListener("pointercancel", { isPressed = false })
            element.addEventListener("pointerleave", {
                isHovered = false
                isPressed = false
            })
            onDispose { shown.element = null }
        }
    }) {
        // Exists before the buttons and never changes, otherwise screen readers would announce them not at all or again.
        Div({
            classes("as-player-pills")
            attr("role", "status")
        }) {
            if (isOffered || !hasLeft) {
                shown.pills.forEachIndexed { index, pill ->
                    key(pill.label) { Pill(pill, isOffered && !isCovered, reveal.takeIf { index == 0 && it.isActive }, isHeld) }
                }
            }
        }
    }
}

private class ShownPills {
    var pills: List<PlayerPill> = emptyList()
    var element: Element? = null
}

/** @param reveal null while the button doesn't show itself. */
@Composable
private fun Pill(
    pill: PlayerPill,
    isEnabled: Boolean,
    reveal: ButtonReveal?,
    isHeld: Boolean,
) {
    val currentOnClick by rememberUpdatedState { if (isEnabled) pill.onClick() }
    Button({
        classes("as-player-pill")
        if (reveal != null) classes("is-revealed")
        attr("type", "button")
        if (!isEnabled) tabIndex(-1)
        // Otherwise space would press it again after it was clicked, instead of pausing.
        onMouseDown { it.preventDefault() }
        onClick { currentOnClick() }
    }) {
        Text(pill.label)
        BiIcon(pill.icon)
        // The animation starts again with the next video.
        if (reveal != null) key(reveal) { TimeLeft(isHeld) }
    }
}

/** An animation of the browser, so that nothing is composed for it. */
@Composable
private fun TimeLeft(isHeld: Boolean) {
    Div({
        classes("as-player-pill-time")
        if (isHeld) classes("is-held")
        attr("aria-hidden", "true")
        style { property("animation-duration", "${REVEAL_TIME.inWholeMilliseconds}ms") }
    })
}
