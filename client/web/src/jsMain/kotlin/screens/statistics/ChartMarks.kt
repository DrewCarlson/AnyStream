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
package anystream.screens.statistics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import anystream.models.api.StatsKind
import anystream.presentation.statistics.ChartTip
import anystream.presentation.statistics.MAX_LEVEL
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.B
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.Element
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList
import org.w3c.dom.events.Event

/** What finds an element again when its page is opened again, see [StatisticsFocus]. Unique on the page. */
internal const val KEY = "data-key"
private const val MARK = "data-mark"

/** The mark that the keyboard starts with. Otherwise it is the last one, which is the newest. */
private const val FIRST_MARK = "data-first"
internal const val STATISTICS_PAGE = "as-stats"
private const val TIP = "as-stats-tip"
private const val TIP_MARGIN = 8.0

/** Smaller marks are easily missed with a finger, so the first touch only shows what they are. */
private const val TOUCH_TARGET = 44

internal class ShownTip(
    val tip: ChartTip,
    /** Within the page, like [top] and [bottom]. */
    val center: Double,
    val top: Double,
    val bottom: Double,
    /** Only after a touch. */
    val onOpen: (() -> Unit)?,
)

/** The box with the value of what has the mouse, the finger or the focus. There is one for all charts. */
internal class ChartTips {
    var shown by mutableStateOf<ShownTip?>(null)
        private set

    /** Several columns are selected with the mouse, which shows what they are together. */
    var isSelecting = false
    private var isTouch = false
    private var touched: Element? = null

    fun onPointerDown(event: Event) {
        isTouch = event.asDynamic().pointerType == "touch"
        if ((event.target as? Element)?.closest("[$MARK], .$TIP") == null) hide()
    }

    fun onKeyDown() {
        isTouch = false
    }

    /** @param anchor what the box stands at, a part of the mark. */
    private fun show(
        anchor: Element,
        tip: ChartTip,
        onOpen: (() -> Unit)? = null,
    ) {
        val bounds = anchor.getBoundingClientRect()
        showAt(anchor, tip, bounds.left + bounds.width / 2, onOpen)
    }

    /** @param clientX the middle of the box. */
    fun showAt(
        anchor: Element,
        tip: ChartTip,
        clientX: Double,
        onOpen: (() -> Unit)? = null,
    ) {
        val page = anchor.closest(".$STATISTICS_PAGE")?.getBoundingClientRect() ?: return
        val bounds = anchor.getBoundingClientRect()
        shown = ShownTip(tip, clientX - page.left, bounds.top - page.top, bounds.bottom - page.top, onOpen)
    }

    fun hide() {
        shown = null
        touched = null
    }

    /** What a finger has opened stays until something else is touched. */
    fun onLeave() {
        if (!isSelecting && shown?.onOpen == null) hide()
    }

    /**
     * Opens the mark, or only shows its value when it could have been touched by mistake.
     *
     * @param onOpen null when it has nothing but its value.
     */
    fun press(
        mark: Element,
        tip: ChartTip,
        onOpen: (() -> Unit)?,
    ) {
        if (onOpen == null) {
            show(mark.tipAnchor, tip)
            return
        }
        val bounds = mark.getBoundingClientRect()
        val isSmall = bounds.width < TOUCH_TARGET || bounds.height < TOUCH_TARGET
        if (isTouch && isSmall && touched != mark) {
            show(mark.tipAnchor, tip, onOpen)
            touched = mark
        } else {
            hide()
            onOpen()
        }
    }

    fun onMouse(
        mark: Element,
        tip: ChartTip,
    ) {
        // Touches also send the events of a mouse.
        if (!isTouch && !isSelecting) show(mark.tipAnchor, tip)
    }

    fun onFocus(
        mark: Element,
        tip: ChartTip,
    ) {
        if (!isTouch && mark.matches(":focus-visible")) show(mark.tipAnchor, tip)
    }
}

internal val LocalChartTips = staticCompositionLocalOf { ChartTips() }

/** The upper end of what is drawn, a column itself is as high as the chart. */
private val Element.tipAnchor: Element get() = querySelector("i") ?: this

/**
 * A part of a chart that shows its value and can be pressed.
 *
 * @param canOpen false when there is nothing behind it.
 */
internal fun AttrsScope<HTMLButtonElement>.chartMark(
    tips: ChartTips,
    key: String,
    tip: ChartTip,
    isFirst: Boolean = false,
    canOpen: Boolean = true,
    onOpen: () -> Unit,
) {
    type(ButtonType.Button)
    attr(KEY, key)
    // It still has the focus and a value, so it isn't disabled for the browser.
    if (!canOpen) attr("aria-disabled", "true")
    chartTip(tips, tip, isFirst)
    onClick { event -> tips.press(event.currentTarget as Element, tip, onOpen.takeIf { canOpen }) }
}

/** A part of a chart that only shows its value. */
internal fun <T : HTMLElement> AttrsScope<T>.chartTip(
    tips: ChartTips,
    tip: ChartTip,
    isFirst: Boolean = false,
) {
    attr(MARK, "")
    if (isFirst) attr(FIRST_MARK, "")
    attr("aria-label", tip.spoken)
    addEventListener("mouseenter") { event -> tips.onMouse(event.currentTarget as Element, tip) }
    addEventListener("mouseleave") { tips.onLeave() }
    addEventListener("focus") { event -> tips.onFocus(event.currentTarget as Element, tip) }
    addEventListener("blur") { tips.onLeave() }
}

@Composable
internal fun ChartTipBox(tips: ChartTips) {
    val shown = tips.shown ?: return
    val onOpen = shown.onOpen
    Div({
        classes(TIP)
        if (onOpen == null) attr("aria-hidden", "true") else classes("is-pressable")
    }) {
        // Its size is only known now, but nothing was drawn yet.
        DisposableEffect(shown) {
            scopeElement.moveTo(shown)
            onDispose { }
        }
        val tip = shown.tip
        B { Text(tip.value) }
        if (tip.label.isNotEmpty()) Span({ classes("as-stats-tip-label") }) { Text(tip.label) }
        tip.rows.forEach { row ->
            Div {
                I({ classes(row.kind.colorClass) })
                B { Text(row.value) }
                Span { Text(row.label) }
            }
        }
        if (onOpen != null) {
            Button({
                classes("as-btn-ghost")
                type(ButtonType.Button)
                onClick {
                    tips.hide()
                    onOpen()
                }
            }) { Text("Open") }
        }
    }
}

private fun HTMLElement.moveTo(shown: ShownTip) {
    val page = closest(".$STATISTICS_PAGE") ?: return
    val space = page.clientWidth - offsetWidth - TIP_MARGIN
    style.left = "${(shown.center - offsetWidth / 2.0).coerceAtMost(space).coerceAtLeast(TIP_MARGIN)}px"
    val above = shown.top - offsetHeight - TIP_MARGIN
    val isCovered = page.getBoundingClientRect().top + above < TIP_MARGIN
    style.top = "${if (isCovered) shown.bottom + TIP_MARGIN else above}px"
}

/** Null is the time before. */
internal val StatsKind?.colorClass: String
    get() = when (this) {
        StatsKind.SHOWS -> "as-stats-shows"
        StatsKind.MOVIES -> "as-stats-movies"
        StatsKind.MUSIC -> "as-stats-music"
        StatsKind.AUDIOBOOKS -> "as-stats-books"
        null -> "as-stats-before"
    }

internal fun levelClass(level: Int): String = "as-stats-level-${level.coerceIn(0, MAX_LEVEL)}"

/**
 * One stop of the keyboard for all marks of a chart, the arrows move between them in the order of the page.
 *
 * @param steps how far each arrow moves.
 */
internal class ChartKeys(
    private val steps: Map<String, Int>,
) {
    private var chart: HTMLElement? = null
    private var current: String? = null

    private val marks: List<HTMLElement>
        get() = chart
            ?.querySelectorAll("[$MARK]:not([disabled])")
            ?.asList()
            .orEmpty()
            .map { it as HTMLElement }

    private val Element.name: String? get() = getAttribute(KEY) ?: getAttribute("aria-label")

    fun <T : HTMLElement> attach(attrs: AttrsScope<T>) {
        attrs.ref { element ->
            chart = element
            onDispose { chart = null }
        }
        attrs.onKeyDown { event ->
            if (event.ctrlKey || event.altKey || event.metaKey) return@onKeyDown
            val all = marks
            val index = all.indexOfFirst { it === document.activeElement }
            if (index < 0) return@onKeyDown
            val target = when (event.key) {
                "Home" -> 0
                "End" -> all.lastIndex
                else -> index + (steps[event.key] ?: return@onKeyDown)
            }
            event.preventDefault()
            val mark = all.getOrNull(target) ?: return@onKeyDown
            mark.focus()
            // A window in the background doesn't tell about the focus.
            current = mark.name
            update()
        }
        attrs.onFocusIn { event ->
            current = (event.target as? Element)?.closest("[$MARK]")?.name ?: return@onFocusIn
            update()
        }
    }

    /** Not with attributes of Compose, which would remove all others of a mark for a moment, and so its focus. */
    fun update() {
        val all = marks
        val start = all.firstOrNull { it.name == current } ?: all.firstOrNull { it.hasAttribute(FIRST_MARK) } ?: all.lastOrNull()
        all.forEach { it.tabIndex = if (it === start) 0 else -1 }
    }
}

internal val IN_A_ROW = mapOf("ArrowLeft" to -1, "ArrowRight" to 1)

/** Steps for marks that go on in the next row. */
internal fun inRowsOf(count: Int): Map<String, Int> = IN_A_ROW + mapOf("ArrowUp" to -count, "ArrowDown" to count)

/** Steps for marks that go on in the next column. */
internal fun inColumnsOf(count: Int): Map<String, Int> =
    mapOf("ArrowUp" to -1, "ArrowDown" to 1, "ArrowLeft" to -count, "ArrowRight" to count)

@Composable
internal fun rememberChartKeys(steps: Map<String, Int>): ChartKeys {
    val keys = remember(steps) { ChartKeys(steps) }
    SideEffect { keys.update() }
    return keys
}

/** Where the mouse is over an element, from 0 to 1. */
internal fun Element.shareAt(clientX: Double): Double {
    val bounds = getBoundingClientRect()
    return if (bounds.width <= 0) 0.0 else ((clientX - bounds.left) / bounds.width).coerceIn(0.0, 1.0)
}

/**
 * Until the button or finger is lifted, also outside of the element.
 *
 * @return stops it before that.
 */
internal fun followPointer(
    onMove: (clientX: Double) -> Unit,
    onEnd: (isCancelled: Boolean) -> Unit,
): () -> Unit {
    val listeners = mutableMapOf<String, (Event) -> Unit>()

    fun stop() = listeners.forEach { (type, listener) -> window.removeEventListener(type, listener) }

    fun end(isCancelled: Boolean) {
        stop()
        onEnd(isCancelled)
    }
    listeners["pointermove"] = { event -> onMove(event.asDynamic().clientX.unsafeCast<Double>()) }
    listeners["pointerup"] = { end(isCancelled = false) }
    listeners["pointercancel"] = { end(isCancelled = true) }
    listeners.forEach { (type, listener) -> window.addEventListener(type, listener) }
    return ::stop
}
