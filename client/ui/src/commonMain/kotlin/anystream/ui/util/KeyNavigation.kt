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
package anystream.ui.util

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalRippleThemeConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.RippleDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import anystream.ui.video.moveFocus

/** How the user moves through the app. */
@Stable
internal class KeyFocus(
    val isTelevision: Boolean,
) {
    /** Whether a remote control or keyboard is used, a finger or mouse doesn't need to see the focus. */
    var isShown: Boolean by mutableStateOf(isTelevision)

    /** While OK is held, which opens a menu that then gets its release. */
    var isPressed = false

    var screen: ScreenFocus? by mutableStateOf(null)

    /** @param isCanceled Android does that when the menu opens, although OK is still held. */
    fun onOk(
        type: KeyEventType,
        isCanceled: Boolean,
    ) {
        if (!isCanceled) isPressed = type == KeyEventType.KeyDown
    }
}

internal val LocalKeyFocus = staticCompositionLocalOf { KeyFocus(isTelevision = false) }

/** Remembers what had the focus on a screen, because everything on it is removed while another one is open. */
@Stable
internal class ScreenFocus(
    private var last: Long? = null,
) {
    /** Where the focus starts. */
    var first: FocusRequester? by mutableStateOf(null)
        private set

    private val elements = mutableMapOf<Long, FocusRequester>()

    fun add(
        id: Long,
        element: FocusRequester,
        isFirst: Boolean,
    ) {
        elements[id] = element
        if (isFirst) first = element
    }

    fun remove(
        id: Long,
        element: FocusRequester,
    ) {
        if (elements[id] === element) elements -= id
        if (first === element) first = null
    }

    fun onFocused(id: Long) {
        last = id
    }

    /** @return whether something has the focus now. */
    fun restore(): Boolean = listOfNotNull(elements[last], first).any { it.requestFocus(FocusDirection.Enter) }

    companion object {
        val Saver = Saver<ScreenFocus, Long>(save = { it.last }, restore = ::ScreenFocus)
    }
}

private val LocalScreenFocus = compositionLocalOf<ScreenFocus?> { null }

/** Has to be inside of what keeps the state of a screen. */
@Composable
internal fun RememberFocus(content: @Composable () -> Unit) {
    val keyFocus = LocalKeyFocus.current
    val screen = rememberSaveable(saver = ScreenFocus.Saver) { ScreenFocus() }
    DisposableEffect(keyFocus, screen) {
        keyFocus.screen = screen
        onDispose { if (keyFocus.screen === screen) keyFocus.screen = null }
    }
    CompositionLocalProvider(LocalScreenFocus provides screen, content)
}

private val FocusRing = RippleConfiguration(
    focus = RippleConfiguration.Focus.InsetRing(outerStrokeColor = Color.White, innerStrokeColor = Color.Black),
)

/** What is around the focused element stays in sight, like the title of its row. */
private val FOCUS_MARGIN = 64.dp

/**
 * A row whose elements can all be reached with a keyboard or remote control. Something always has the focus, no key would arrive
 * without it.
 *
 * @param isEnabled the player handles its keys by itself.
 */
@Composable
internal fun KeyNavigation(
    isEnabled: Boolean,
    modifier: Modifier = Modifier,
    isTelevision: Boolean = isTelevision(),
    content: @Composable RowScope.() -> Unit,
) {
    val keyFocus = remember(isTelevision) { KeyFocus(isTelevision) }
    val focusManager = LocalFocusManager.current
    val root = remember { FocusRequester() }
    var isUnfocused by remember { mutableStateOf(true) }
    LaunchedEffect(isEnabled, isUnfocused, keyFocus.isShown, keyFocus.screen, keyFocus.screen?.first) {
        if (!isEnabled || !isUnfocused) return@LaunchedEffect
        // Lists add their elements while they are measured.
        withFrameNanos {}
        if (keyFocus.isShown && keyFocus.screen?.restore() == true) return@LaunchedEffect
        if (isUnfocused) root.requestFocus()
    }
    val margin = with(LocalDensity.current) { FOCUS_MARGIN.toPx() }
    val scrolling = remember(keyFocus, margin) { KeepSurroundingsVisible(keyFocus, margin) }
    val showsRing = isEnabled && keyFocus.isShown
    CompositionLocalProvider(
        LocalKeyFocus provides keyFocus,
        LocalBringIntoViewSpec provides scrolling,
        LocalRippleConfiguration provides if (showsRing) FocusRing else RippleConfiguration(),
        LocalRippleThemeConfiguration provides
            if (showsRing) RippleDefaults.InsetFocusRingThemeConfiguration else RippleDefaults.OpacityFocusThemeConfiguration,
    ) {
        Row(
            modifier = modifier
                .pointerInput(keyFocus) {
                    awaitPointerEventScope {
                        while (true) {
                            if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) keyFocus.isShown = false
                        }
                    }
                }.onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key.movesFocus) keyFocus.isShown = true
                    if (event.key.isOk) keyFocus.onOk(event.type, event.isCanceled)
                    false
                }.onKeyEvent { event -> isEnabled && focusManager.moveFocus(event) }
                .focusRequester(root)
                .onFocusChanged { isUnfocused = !it.hasFocus || it.isFocused }
                // Back would move the focus here instead of leaving the screen.
                .focusProperties { canFocus = isUnfocused }
                .focusTarget(),
            content = content,
        )
    }
}

/** Without the keys that also write text. */
private val Key.movesFocus: Boolean
    get() = when (this) {
        Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter, Key.Tab -> true
        else -> false
    }

private val Key.isOk: Boolean get() = this == Key.DirectionCenter || this == Key.Enter || this == Key.NumPadEnter

private class KeepSurroundingsVisible(
    private val keyFocus: KeyFocus,
    private val margin: Float,
) : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float {
        val space = if (keyFocus.isShown) minOf(margin, (containerSize - size) / 2).coerceAtLeast(0f) else 0f
        return super.calculateScrollDistance(offset - space, size + 2 * space, containerSize)
    }
}

/** Gives the focus back to this element when the user returns to the screen. Has to be in front of what makes it focusable. */
@Composable
internal fun Modifier.keepsFocus(isFirst: Boolean = false): Modifier {
    val screen = LocalScreenFocus.current ?: return this
    val id = currentCompositeKeyHashCode
    val element = remember { FocusRequester() }
    DisposableEffect(screen, id, isFirst) {
        screen.add(id, element, isFirst)
        onDispose { screen.remove(id, element) }
    }
    return focusRequester(element).onFocusChanged { if (it.isFocused) screen.onFocused(id) }
}

/** Lifts the focused element, its indication draws the ring. Has to be in front of what makes it focusable. */
@Composable
internal fun Modifier.focusHighlight(
    isFirst: Boolean = false,
    scale: Float = 1.05f,
): Modifier {
    val keyFocus = LocalKeyFocus.current
    var isFocused by remember { mutableStateOf(false) }
    val currentScale = animateFloatAsState(if (isFocused && keyFocus.isShown) scale else 1f)
    return keepsFocus(isFirst)
        .onFocusChanged { isFocused = it.isFocused }
        .graphicsLayer {
            scaleX = currentScale.value
            scaleY = currentScale.value
        }
}

/** Lets the focus go to something that can only be read, because keys can only scroll to what has it. */
@Composable
internal fun Modifier.scrollsWithKeys(isFirst: Boolean = false): Modifier {
    if (!LocalKeyFocus.current.isShown) return this
    val interactions = remember { MutableInteractionSource() }
    return keepsFocus(isFirst).focusable(interactionSource = interactions).indication(interactions, ripple())
}

/** Moves the focus of a remote control or keyboard here when a menu opens. */
@Composable
internal fun Modifier.takesFocus(isEnabled: Boolean = true): Modifier {
    if (!isEnabled || !LocalKeyFocus.current.isShown) return this
    val element = remember { FocusRequester() }
    LaunchedEffect(Unit) { element.requestFocus() }
    return focusRequester(element)
}

/** [KeyNavigation] for a dialog or sheet. Composed there, because it doesn't share the focus of the screen. */
@Suppress("ktlint:compose:modifier-composed-check")
internal fun Modifier.arrowKeys(): Modifier =
    composed {
        val focusManager = LocalFocusManager.current
        onKeyEvent(focusManager::moveFocus)
    }

/** [arrowKeys] for a menu that is opened by holding OK, which must not choose anything until it is pressed again. */
@Composable
internal fun Modifier.menuKeys(): Modifier {
    val keyFocus = LocalKeyFocus.current
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) {
        // What was held would wait for the release and ignore the next press. The focus returns to it by itself.
        if (keyFocus.isPressed) focusManager.clearFocus()
    }
    return arrowKeys().onPreviewKeyEvent { event ->
        val isHeld = keyFocus.isPressed && event.key.isOk
        if (isHeld && event.type == KeyEventType.KeyUp) keyFocus.isPressed = false
        isHeld
    }
}

/** Right leads to the buttons inside of something that can be pressed itself, and Left back to it. */
@Composable
internal fun Modifier.focusInside(): Modifier {
    val focusManager = LocalFocusManager.current
    var isFocused by remember { mutableStateOf(false) }
    return onFocusChanged { isFocused = it.isFocused }
        .onKeyEvent { event ->
            when {
                event.type != KeyEventType.KeyDown -> false
                event.key == Key.DirectionRight && isFocused -> focusManager.moveFocus(FocusDirection.Enter)
                event.key == Key.DirectionLeft && !isFocused -> focusManager.moveFocus(FocusDirection.Exit)
                else -> false
            }
        }
}
