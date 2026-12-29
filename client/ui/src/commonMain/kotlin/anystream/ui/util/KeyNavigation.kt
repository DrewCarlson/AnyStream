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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalRippleThemeConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.RippleDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositeKeyHashCode
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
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
import anystream.ui.theme.Corners
import anystream.ui.theme.colors
import anystream.ui.video.moveFocus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/** How the user moves through the app. */
@Stable
internal class KeyFocus(
    val isTelevision: Boolean,
) {
    /** Whether a remote control or keyboard is used, a finger or mouse doesn't need to see the focus. */
    var isShown: Boolean by mutableStateOf(isTelevision)

    /** While OK is held, which opens a menu that then gets its release. */
    var isPressed = false

    /** The one that is open, others can still be leaving. */
    var screen: ScreenFocus? by mutableStateOf(null)

    /** Where the focus is, null when it isn't on a screen. */
    var focusedScreen: ScreenFocus? = null

    /** The selected tab, null while there are none. */
    var navigation: FocusRequester? by mutableStateOf(null)

    var isNavigationFocused: Boolean by mutableStateOf(false)

    /** What had the focus in the list of the settings while it takes the place of the tabs. */
    var list: ScreenFocus? by mutableStateOf(null)

    /** While the menu and the list of the settings change places, the focus waits for the next one. */
    var isNavigationChanging: Boolean by mutableStateOf(false)

    /** What scrolls around the focus, the last one is the innermost. The page behind a dialog keeps its focus. */
    val scrolling = mutableListOf<ScrollEnds>()

    /** @param isCanceled Android does that when the menu opens, although OK is still held. */
    fun onOk(
        type: KeyEventType,
        isCanceled: Boolean,
    ) {
        if (!isCanceled) isPressed = type == KeyEventType.KeyDown
    }

    /** On the first page of a tab, Back leads to where the focus starts and from there to the tabs. */
    suspend fun goBack(scrollToTop: () -> Unit) {
        val screen = screen
        if (screen != null && !screen.isAtFirst) {
            scrollToTop()
            // Lists remove what can't be seen.
            val first = withTimeoutOrNull(LONGEST_SCROLL) { snapshotFlow { screen.first }.filterNotNull().first() }
            if (first?.requestFocus(FocusDirection.Enter) == true) return
        }
        focusNavigation()
    }

    /** @return whether the menu, or the list of the settings in its place, has the focus now. */
    fun focusNavigation(): Boolean = list?.restore() == true || navigation?.requestFocus(FocusDirection.Enter) == true
}

private val LONGEST_SCROLL = 500.milliseconds

internal val LocalKeyFocus = staticCompositionLocalOf { KeyFocus(isTelevision = false) }

/** Remembers what had the focus on a screen, because everything on it is removed while another one is open. */
@Stable
internal class ScreenFocus(
    private var last: CompositeKeyHashCode? = null,
    private var lastRow: CompositeKeyHashCode? = null,
) {
    /** Where the focus starts. */
    var first: FocusRequester? by mutableStateOf(null)
        private set

    private var firstId: CompositeKeyHashCode? = null

    /** What has the focus while the screen leaves isn't what the user chose. */
    var isOpen = true

    val isAtFirst: Boolean get() = first != null && last == firstId

    private val elements = mutableMapOf<CompositeKeyHashCode, FocusRequester>()

    fun add(
        id: CompositeKeyHashCode,
        element: FocusRequester,
        isFirst: Boolean,
    ) {
        elements[id] = element
        if (isFirst) {
            first = element
            firstId = id
        }
    }

    fun remove(
        id: CompositeKeyHashCode,
        element: FocusRequester,
    ) {
        if (elements[id] === element) elements -= id
        if (first === element) first = null
    }

    fun onFocused(id: CompositeKeyHashCode) {
        if (isOpen) last = id
    }

    fun onRowFocused(id: CompositeKeyHashCode) {
        if (isOpen) lastRow = id
    }

    /** Starts at [first] again. */
    fun forget() {
        last = null
        lastRow = null
    }

    /**
     * What had the focus can be gone, then its row is the closest.
     *
     * @return whether something has the focus now.
     */
    fun restore(): Boolean = listOfNotNull(elements[last], elements[lastRow], first).any { it.requestFocus(FocusDirection.Enter) }

    companion object {
        val Saver = listSaver<ScreenFocus, CompositeKeyHashCode?>(
            save = { listOf(it.last, it.lastRow) },
            restore = { (last, lastRow) -> ScreenFocus(last, lastRow) },
        )
    }
}

private val LocalScreenFocus = compositionLocalOf<ScreenFocus?> { null }

/** Everything inside remembers its focus in [list] instead of the open screen. */
@Composable
internal fun ListFocus(
    list: ScreenFocus,
    content: @Composable () -> Unit,
) = CompositionLocalProvider(LocalScreenFocus provides list, content)

/**
 * Has to be inside of what keeps the state of a screen.
 *
 * @param isOpen false while the screen leaves.
 */
@Composable
internal fun RememberFocus(
    isOpen: Boolean = true,
    content: @Composable () -> Unit,
) {
    val keyFocus = LocalKeyFocus.current
    val screen = rememberSaveable(saver = ScreenFocus.Saver) { ScreenFocus() }
    DisposableEffect(keyFocus, screen, isOpen) {
        screen.isOpen = isOpen
        if (isOpen) keyFocus.screen = screen
        onDispose { if (keyFocus.screen === screen) keyFocus.screen = null }
    }
    DisposableEffect(keyFocus, screen) {
        onDispose { if (keyFocus.focusedScreen === screen) keyFocus.focusedScreen = null }
    }
    Box(
        Modifier.onFocusChanged {
            if (it.hasFocus) {
                keyFocus.focusedScreen = screen
            } else if (keyFocus.focusedScreen === screen) {
                keyFocus.focusedScreen = null
            }
        },
    ) {
        CompositionLocalProvider(LocalScreenFocus provides screen, content)
    }
}

private val FocusRing = RippleConfiguration(
    focus = RippleConfiguration.Focus.InsetRing(outerStrokeColor = Color.White, innerStrokeColor = Color.Black),
)

/** Everything inside marks what has the focus with a ring, while [isShown]. */
@Composable
internal fun FocusRings(
    isShown: Boolean,
    content: @Composable () -> Unit,
) = CompositionLocalProvider(
    LocalRippleConfiguration provides if (isShown) FocusRing else RippleConfiguration(),
    LocalRippleThemeConfiguration provides
        if (isShown) RippleDefaults.InsetFocusRingThemeConfiguration else RippleDefaults.OpacityFocusThemeConfiguration,
    content = content,
)

/** What is around the focused element stays in sight, like the title of its row. */
private val FOCUS_MARGIN = 64.dp

/**
 * A row whose elements can all be reached with a keyboard or remote control. Something always has the focus, no key would arrive
 * without it.
 *
 * @param isEnabled the player handles its keys by itself.
 */
@OptIn(ExperimentalFoundationApi::class)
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
    LaunchedEffect(isEnabled, isUnfocused, keyFocus.isShown, keyFocus.screen, keyFocus.screen?.first, keyFocus.isNavigationChanging) {
        if (!isEnabled || keyFocus.isNavigationChanging) return@LaunchedEffect

        // The next key would still go there.
        fun isLeaving() = keyFocus.focusedScreen.let { it != null && it !== keyFocus.screen }
        if (!isUnfocused && !isLeaving()) return@LaunchedEffect
        // Lists add their elements while they are measured.
        withFrameNanos {}
        if (keyFocus.isNavigationChanging) return@LaunchedEffect
        if (keyFocus.isShown && keyFocus.screen?.restore() == true) return@LaunchedEffect
        if (isLeaving()) focusManager.clearFocus()
        if (isUnfocused) root.requestFocus()
    }
    val density = LocalDensity.current
    val scrolling = remember(keyFocus, density) {
        with(density) { KeepSurroundingsVisible(keyFocus, margin = FOCUS_MARGIN.toPx(), endDistance = END_DISTANCE.toPx()) }
    }
    CompositionLocalProvider(
        LocalKeyFocus provides keyFocus,
        LocalBringIntoViewSpec provides scrolling,
    ) {
        FocusRings(isShown = isEnabled && keyFocus.isShown) {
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
                    }.onKeyEvent { event ->
                        when {
                            !isEnabled -> {
                                false
                            }

                            focusManager.moveFocus(event) -> {
                                true
                            }

                            // Nothing is next to the whole row, which has the focus on screens where nothing takes it first.
                            isUnfocused && event.type == KeyEventType.KeyDown && event.key.movesFocus -> {
                                keyFocus.screen?.restore() == true || focusManager.moveFocus(FocusDirection.Enter)
                            }

                            else -> {
                                false
                            }
                        }
                    }.focusRequester(root)
                    .onFocusChanged { isUnfocused = !it.hasFocus || it.isFocused }
                    // Back would move the focus here instead of leaving the screen.
                    .focusProperties { canFocus = isUnfocused }
                    .focusTarget(),
                content = content,
            )
        }
    }
}

/** Without the keys that also write text. */
private val Key.movesFocus: Boolean
    get() = when (this) {
        Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter, Key.Tab -> true
        else -> false
    }

internal val Key.isOk: Boolean get() = this == Key.DirectionCenter || this == Key.Enter || this == Key.NumPadEnter

private class KeepSurroundingsVisible(
    private val keyFocus: KeyFocus,
    private val margin: Float,
    private val endDistance: Float,
) : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float {
        if (!keyFocus.isShown) return super.calculateScrollDistance(offset, size, containerSize)
        val isFirst = keyFocus.screen?.isAtFirst == true
        keyFocus.scrolling
            .asReversed()
            .firstNotNullOfOrNull { it.distanceToEnd(offset, size, containerSize, endDistance, isFirst) }
            ?.let { return it }
        val space = minOf(margin, (containerSize - size) / 2).coerceAtLeast(0f)
        return super.calculateScrollDistance(offset - space, size + 2 * space, containerSize)
    }
}

/** From the first and last element that can have the focus, it is at most this far to the end of what scrolls. */
private val END_DISTANCE = 240.dp

/** How much of what is in sight moves on when only text follows. */
private const val TEXT_STEP = 0.5f

/**
 * The content of something that scrolls, seen from the top edge of what is in sight.
 *
 * @param top null while the first item is too far away.
 * @param firstEnd the end of the first item, which can be a high header.
 */
private class ContentPlace(
    val viewport: Int,
    val top: Float?,
    val firstEnd: Float,
    val bottom: Float?,
    val lastStart: Float,
)

private fun ScrollableState.contentPlace(): ContentPlace? =
    when (this) {
        is ScrollState -> {
            val top = -value.toFloat()
            val bottom = top + maxValue + viewportSize
            ContentPlace(viewportSize, top, top, bottom, bottom)
        }

        is LazyListState -> {
            val layout = layoutInfo
            val first = layout.visibleItemsInfo.firstOrNull()?.takeIf { it.index == 0 }
            val last = layout.visibleItemsInfo.lastOrNull()?.takeIf { it.index == layout.totalItemsCount - 1 }
            contentPlace(
                layout.viewportSize.height,
                layout.beforeContentPadding,
                layout.afterContentPadding,
                first?.offset,
                first?.size,
                last?.offset,
                last?.size,
            )
        }

        is LazyGridState -> {
            val layout = layoutInfo
            val first = layout.visibleItemsInfo.firstOrNull()?.takeIf { it.index == 0 }
            val last = layout.visibleItemsInfo.lastOrNull()?.takeIf { it.index == layout.totalItemsCount - 1 }
            // The last row is as high as its highest card.
            val lastHeight = last?.let { layout.visibleItemsInfo.filter { item -> item.row == it.row }.maxOf { item -> item.size.height } }
            contentPlace(
                layout.viewportSize.height,
                layout.beforeContentPadding,
                layout.afterContentPadding,
                first?.offset?.y,
                first?.size?.height,
                last?.offset?.y,
                lastHeight,
            )
        }

        else -> {
            null
        }
    }

/** Items start below the padding, which belongs to the content. */
private fun contentPlace(
    viewport: Int,
    paddingBefore: Int,
    paddingAfter: Int,
    firstOffset: Int?,
    firstSize: Int?,
    lastOffset: Int?,
    lastSize: Int?,
) = ContentPlace(
    viewport = viewport,
    top = firstOffset?.toFloat(),
    firstEnd = if (firstOffset == null || firstSize == null) 0f else (paddingBefore + firstOffset + firstSize).toFloat(),
    bottom = if (lastOffset == null || lastSize == null) null else (paddingBefore + lastOffset + lastSize + paddingAfter).toFloat(),
    lastStart = if (lastOffset == null) 0f else (paddingBefore + lastOffset).toFloat(),
)

/** Knows how far the start and end of what [state] scrolls are away from the focus. */
internal class ScrollEnds(
    private val state: ScrollableState,
) {
    /** Where the element with the focus is, it can be higher than what is in sight. */
    private var offset = 0f
    private var size = 0f
    private var reading: Job? = null

    /**
     * @param isFirst whether the focus starts at the element, then only pictures and text are above it.
     * @return null when the start and end aren't close to the element, or it would be out of sight there.
     */
    fun distanceToEnd(
        offset: Float,
        size: Float,
        containerSize: Float,
        endDistance: Float,
        isFirst: Boolean = false,
    ): Float? {
        val content = state.contentPlace() ?: return null
        // Rows inside of it scroll in the other direction.
        if (content.viewport.toFloat() != containerSize) return null
        this.offset = offset
        this.size = size
        if (content.top != null) {
            val above = offset - content.top
            val isClose = isFirst || offset < content.firstEnd || above <= endDistance
            if (isClose && above + size <= containerSize) return content.top
        }
        if (content.bottom != null) {
            val below = content.bottom - offset - size
            val isClose = offset + size > content.lastStart || below <= endDistance
            if (isClose && below + size <= containerSize) return (content.bottom - containerSize).coerceAtLeast(0f)
        }
        return null
    }

    /** Whether the text with the focus goes on in the [direction]. */
    fun hasMoreText(direction: Int): Boolean {
        val viewport = state.contentPlace()?.viewport ?: return false
        if (size <= viewport) return false
        return if (direction < 0) offset < 0 else offset + size > viewport
    }

    /** @return whether there is anything to scroll to in the [direction]. */
    fun read(
        direction: Int,
        scope: CoroutineScope,
        isStill: Boolean,
    ): Boolean {
        val canScroll = if (direction < 0) state.canScrollBackward else state.canScrollForward
        if (!canScroll) return false
        val viewport = state.contentPlace()?.viewport ?: return false
        if (reading?.isActive == true) return true
        reading = scope.launch {
            val distance = direction * viewport * TEXT_STEP
            offset -= if (isStill) state.scrollBy(distance) else state.animateScrollBy(distance)
        }
        return true
    }
}

/**
 * Up and Down reach the very start and end of what [state] scrolls, also when only text or pictures are there. Has to be in front of
 * what scrolls.
 */
@Composable
internal fun Modifier.scrollsToEnds(state: ScrollableState): Modifier {
    val keyFocus = LocalKeyFocus.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val isStill = prefersReducedMotion()
    val ends = remember(state) { ScrollEnds(state) }
    DisposableEffect(keyFocus, ends) {
        onDispose { keyFocus.scrolling -= ends }
    }
    return onFocusChanged {
        keyFocus.scrolling -= ends
        if (it.hasFocus) keyFocus.scrolling += ends
    }.onKeyEvent { event ->
        val direction = when (event.key) {
            Key.DirectionUp -> -1
            Key.DirectionDown -> 1
            else -> return@onKeyEvent false
        }
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        if (ends.hasMoreText(direction) && ends.read(direction, scope, isStill)) return@onKeyEvent true
        focusManager.moveFocus(event) || ends.read(direction, scope, isStill)
    }
}

/** Where the focused card of a row stays on TVs, compared to the width of the row. */
private const val ROW_PIVOT = 0.3f

/** On TVs a row moves below the focused card, which only leaves its place at the ends of the row. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FocusedInPlace(content: @Composable () -> Unit) {
    val spec = if (LocalKeyFocus.current.isTelevision) KeepInPlace else LocalBringIntoViewSpec.current
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

private object KeepInPlace : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float {
        val place = minOf(containerSize * ROW_PIVOT, containerSize - size).coerceAtLeast(0f)
        return offset - place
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

/** Gives the focus to something else in this row or grid once the element that had it is gone. Has to be in front of the list. */
@Composable
internal fun Modifier.keepsFocusInside(): Modifier {
    val screen = LocalScreenFocus.current ?: return this
    val id = currentCompositeKeyHashCode
    val row = remember { FocusRequester() }
    DisposableEffect(screen, id) {
        screen.add(id, row, isFirst = false)
        onDispose { screen.remove(id, row) }
    }
    return focusRequester(row).onFocusChanged { if (it.hasFocus) screen.onRowFocused(id) }
}

/** The focus of a remote control doesn't go on from the last card of a row to whatever is closest in the corner of the screen. */
@Composable
internal fun Modifier.endsRow(isLast: Boolean): Modifier =
    if (isLast && LocalKeyFocus.current.isTelevision) focusProperties { end = FocusRequester.Cancel } else this

/** A column that scrolls and [scrollsToEnds]. */
@Composable
internal fun Modifier.scrollsVertically(state: ScrollState = rememberScrollState()): Modifier = scrollsToEnds(state).verticalScroll(state)

private val FADE_HEIGHT = 20.dp

/** On a TV, what scrolls ends softly below a title and doesn't look cut off. Has to be in front of what scrolls. */
@Composable
internal fun Modifier.fadesAtEnds(
    state: ScrollableState,
    background: Color = colors.background,
): Modifier {
    if (!LocalKeyFocus.current.isTelevision) return this
    return drawWithContent {
        drawContent()
        val height = FADE_HEIGHT.toPx()
        val clear = background.copy(alpha = 0f)
        if (state.canScrollBackward) {
            drawRect(Brush.verticalGradient(listOf(background, clear), startY = 0f, endY = height), size = Size(size.width, height))
        }
        if (state.canScrollForward) {
            drawRect(
                brush = Brush.verticalGradient(listOf(clear, background), startY = size.height - height, endY = size.height),
                topLeft = Offset(0f, size.height - height),
                size = Size(size.width, height),
            )
        }
    }
}

private val RING_WIDTH = 2.dp

/**
 * The ring of the focus along the corners of a [shape], inside of it so that no list cuts it off. A dark line keeps it visible on
 * pictures.
 */
@Composable
internal fun Modifier.focusRing(
    shape: Shape,
    isFocused: Boolean,
): Modifier {
    if (!isFocused || !LocalKeyFocus.current.isShown) return this
    return border(RING_WIDTH, Color.White, shape).border(RING_WIDTH * 2, Color.Black, shape)
}

/** [focusRing] of the element behind it, on top of the straight one that the indication draws. */
@Composable
internal fun Modifier.focusRing(shape: Shape): Modifier {
    var isFocused by remember { mutableStateOf(false) }
    return onFocusChanged { isFocused = it.isFocused }.focusRing(shape, isFocused)
}

/** Clips something that can be pressed to its [shape], which the [focusRing] follows. Has to be in front of what makes it focusable. */
@Composable
internal fun Modifier.focusShape(shape: Shape): Modifier = focusRing(shape).clip(shape)

/** Lifts the focused element. Has to be in front of what makes it focusable. */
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
    return keepsFocus(isFirst).focusRing(Corners.small).focusable()
}

/** The play key of a remote control plays what has the focus, without opening it first. Elsewhere it belongs to what plays music. */
@Composable
internal fun Modifier.playsWithKey(onPlay: (() -> Unit)?): Modifier {
    if (onPlay == null || !LocalKeyFocus.current.isTelevision) return this
    return onKeyEvent { event ->
        val isPlayKey = event.key == Key.MediaPlay || event.key == Key.MediaPlayPause
        // The player that opens would get the repeats of a key that is still held.
        if (isPlayKey && event.type == KeyEventType.KeyUp && !event.isCanceled) onPlay()
        isPlayKey
    }
}

/** The key that also pauses belongs to music while it plays. Only then it starts what has the focus. */
internal fun Modifier.pausesWithKey(onPause: (() -> Unit)?): Modifier {
    if (onPause == null) return this
    return onPreviewKeyEvent { event ->
        val isPauseKey = event.key == Key.MediaPlayPause
        if (isPauseKey && event.type == KeyEventType.KeyUp && !event.isCanceled) onPause()
        isPauseKey
    }
}

/** Up and Down leave a slider instead of changing its value. A remote control couldn't get past it. */
@Composable
internal fun Modifier.leavesUpAndDown(): Modifier {
    val focusManager = LocalFocusManager.current
    return onPreviewKeyEvent { event ->
        val isVertical = event.key == Key.DirectionUp || event.key == Key.DirectionDown
        if (isVertical) focusManager.moveFocus(event)
        isVertical
    }
}

/** Moves the focus of a remote control or keyboard here when a menu opens. */
@Composable
internal fun Modifier.takesFocus(isEnabled: Boolean = true): Modifier {
    if (!isEnabled || !LocalKeyFocus.current.isShown) return this
    val element = remember { FocusRequester() }
    LaunchedEffect(Unit) { element.requestFocus() }
    return focusRequester(element)
}

/**
 * For a main button that appears later. The focus of a remote control goes on to it from where the screen started, but stays when the
 * user has moved it. Has to be in front of [keepsFocus].
 */
@Composable
internal fun Modifier.takesFocusFromFirst(): Modifier {
    val screen = LocalScreenFocus.current
    if (screen == null || !LocalKeyFocus.current.isTelevision) return this
    // This element is only the first one after it was composed.
    val wasAtFirst = remember { screen.isAtFirst }
    val element = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (wasAtFirst) element.requestFocus() }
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
