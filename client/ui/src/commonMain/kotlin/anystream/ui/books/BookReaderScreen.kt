/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.ui.books

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.takeOrElse
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.toOffset
import anystream.models.api.BookFormat
import anystream.models.api.OpenBookResponse
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.PageSpreads
import anystream.presentation.books.ReadingPosition
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.components.ThinSlider
import anystream.ui.theme.Space
import anystream.ui.util.BackHandler
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.isScreenReaderOn
import anystream.ui.util.listWidth
import anystream.util.ignoreFailure
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.size.Dimension
import coil3.size.Size
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val MAX_ZOOM = 4f
private const val DOUBLE_TAP_ZOOM = 2.5f

/** How much of the screen a remote control moves over a page that is as wide as it. The last lines are still there. */
private const val STEP_SHARE = 0.9f

@Composable
internal fun BookReaderScreen(
    model: BookReaderScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** What TVs may cut off. */
    contentPadding: PaddingValues = PaddingValues(),
    epubContent: EpubContent? = epubContent(),
    hasOtherReaders: Boolean = hasOtherReaders(),
) {
    val uriHandler = LocalUriHandler.current
    val openOutside = (model as? BookReaderScreenModel.Loaded)?.takeIf { hasOtherReaders }?.let {
        MenuAction("Open in another app", Icons.AutoMirrored.Rounded.OpenInNew) {
            ignoreFailure { uriHandler.openUri(it.opened.fileUrl) }
        }
    }
    if (model is BookReaderScreenModel.Loaded && model.opened.pageUrl != null && model.opened.file.length > 0) {
        PageReader(model, openOutside, onBackClick, contentPadding, modifier)
        return
    }
    if (model is BookReaderScreenModel.Loaded && model.opened.chapters.isNotEmpty() && epubContent != null) {
        key(model.opened) { EpubReader(model, epubContent, onBackClick, modifier, contentPadding, openOutside) }
        return
    }
    Column(modifier.fillMaxSize().padding(contentPadding)) {
        ScreenHeader(
            title = (model as? BookReaderScreenModel.Loaded)
                ?.opened
                ?.book
                ?.title
                .orEmpty(),
            onBackClick = onBackClick,
        )
        when (model) {
            BookReaderScreenModel.Loading -> StatusScreen()

            is BookReaderScreenModel.LoadingFailed -> ErrorState(model.message, model.onRetry)

            is BookReaderScreenModel.Loaded -> EmptyState(
                message = if (openOutside == null) {
                    unreadableMessage(model.opened.file)
                } else {
                    "Open this book in another app to read it."
                },
                icon = Icons.AutoMirrored.Rounded.MenuBook,
                actionLabel = "Open",
                onAction = openOutside?.onClick,
            )
        }
    }
}

/**
 * Pages that are pictures, of comics and PDF files. One after the other, by swiping, tapping on the sides, with the slider or with the
 * keys of a keyboard or remote control.
 */
@Composable
private fun PageReader(
    model: BookReaderScreenModel.Loaded,
    openOutside: MenuAction?,
    onBackClick: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val pageCount = model.opened.file.length
    val isRightToLeft = model.isRightToLeft
    val keyFocus = LocalKeyFocus.current
    val canShowTwoPages = isLandscape && pageCount > 1
    val spreads = PageSpreads(pageCount, hasTwoPages = canShowTwoPages && model.style.hasTwoPages)
    // A finger can enlarge the pages instead.
    val fitsWidth = model.fitsWidth && keyFocus.isTelevision && !spreads.hasTwoPages
    var currentPage by rememberSaveable { mutableIntStateOf(model.start.position.coerceIn(0, pageCount - 1)) }
    val pager = key(spreads) { rememberPagerState(initialPage = spreads.spreadOf(currentPage)) { spreads.count } }
    val scope = rememberCoroutineScope()
    val zoom = remember { PageZoom() }
    val pages = remember { ShownPages() }
    var areBarsVisible by rememberSaveable { mutableStateOf(true) }
    var wereBarsOpened by rememberSaveable { mutableStateOf(false) }
    val isScreenReaderOn = isScreenReaderOn()
    val showsBars = areBarsVisible || isScreenReaderOn
    val onPositionChange by rememberUpdatedState(model.onPositionChange)
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { spread ->
            zoom.reset()
            val shown = spreads.pagesOf(spread)
            pages.keepNear(shown)
            // It stays the same when only the other page next to it is shown as well.
            if (currentPage !in shown || shown.last() == pageCount - 1) currentPage = spreads.positionOf(spread)
            onPositionChange(ReadingPosition(currentPage))
        }
    }

    fun setBars(areVisible: Boolean) {
        areBarsVisible = areVisible
        wereBarsOpened = areVisible
    }

    fun turn(step: Int) {
        val current = pages[pager.targetPage]
        val place = if (fitsWidth) current.nextPlace(isForward = step > 0) else null
        if (place != null) {
            setBars(false)
            scope.launch { current.place.animateTo(place) }
            return
        }
        val target = pager.targetPage + step
        if (target !in 0 until spreads.count) return setBars(true)
        setBars(false)
        scope.launch {
            if (fitsWidth) pages[target].place.snapTo(if (step < 0) 1f else 0f)
            pager.animateScrollToPage(target)
        }
    }
    val pageFocus = remember { FocusRequester() }
    val headerFocus = remember { FocusRequester() }
    val sliderFocus = remember { FocusRequester() }
    val errorFocus = remember { FocusRequester() }
    var isPageFocused by remember { mutableStateOf(false) }
    var keyCount by remember { mutableIntStateOf(0) }
    val hasFailed = spreads.pagesOf(pager.settledPage).any { pages[it].hasFailed }
    LaunchedEffect(showsBars, pager.settledPage, hasFailed) {
        if (hasFailed && keyFocus.isShown) errorFocus.requestFocus(FocusDirection.Down) else pageFocus.requestFocus()
    }
    BackHandler(enabled = keyFocus.isTelevision && showsBars && (wereBarsOpened || !isPageFocused)) {
        setBars(false)
        pageFocus.requestFocus()
    }

    fun onKey(event: KeyEvent): Boolean {
        // In the bars they lead to the next button.
        val isSideKey = event.key == Key.DirectionRight || event.key == Key.DirectionLeft
        if (isSideKey && !isPageFocused) return false
        val step = when (event.key) {
            Key.DirectionRight -> if (isRightToLeft) -1 else 1
            Key.DirectionLeft -> if (isRightToLeft) 1 else -1
            Key.PageDown, Key.ChannelDown, Key.Spacebar -> 1
            Key.PageUp, Key.ChannelUp -> -1
            else -> 0
        }
        if (event.type != KeyEventType.KeyDown) return step != 0
        // Until the bars were opened, they aren't in the way of reading. On a page that failed, OK belongs to its button.
        val scroll = when (event.key) {
            Key.DirectionDown -> 1
            Key.DirectionUp -> -1
            else -> 0
        }.takeIf { isPageFocused && !wereBarsOpened && !isScreenReaderOn && !hasFailed } ?: 0
        when {
            step != 0 || scroll != 0 -> turn(step + scroll)

            hasFailed && !showsBars && (event.key == Key.DirectionUp || event.key == Key.DirectionDown) -> setBars(true)

            isPageFocused && !wereBarsOpened && event.key in SHOW_BARS_KEYS -> setBars(true)

            // The page is behind the bars, so the focus doesn't find them by itself.
            isPageFocused && event.key == Key.DirectionUp -> headerFocus.requestFocus()

            isPageFocused && event.key == Key.DirectionDown && pageCount > 1 -> sliderFocus.requestFocus()

            else -> return false
        }
        return true
    }
    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .keepsScreenOnToRead(keyCount)
            .onPreviewKeyEvent {
                keyCount += 1
                false
            }.onKeyEvent(::onKey),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(pageFocus)
                .onFocusChanged { isPageFocused = it.hasFocus }
                .focusable()
                .semantics {
                    contentDescription = model.opened.book.title
                    stateDescription = spreads.label(pager.currentPage)
                }.pointerInput(isRightToLeft) {
                    detectTapGestures(
                        onDoubleTap = { zoom.toggle(it - Offset(size.width / 2f, size.height / 2f)) },
                        onTap = { tap ->
                            val side = if (zoom.isZoomed) 0 else (tap.x * 3 / size.width).toInt() - 1
                            if (side == 0) setBars(!areBarsVisible) else turn(if (isRightToLeft) -side else side)
                        },
                    )
                }.padding(contentPadding),
        ) {
            PagePager(pager, isRightToLeft, zoom) { spread, pageModifier ->
                val shown = spreads.pagesOf(spread)
                val failed = shown.firstOrNull { pages[it].hasFailed }.takeIf { spread == pager.settledPage }
                Row(pageModifier.fillMaxSize()) {
                    (if (isRightToLeft) shown.asReversed() else shown).forEachIndexed { index, page ->
                        BookPage(
                            address = { size -> model.opened.pageAddress(page, size, fitsWidth) },
                            page = page,
                            shown = pages[page],
                            fitsWidth = fitsWidth,
                            // Both touch in the middle.
                            side = if (shown.size == 1) 0f else 1f - index * 2,
                            openOutside = openOutside,
                            modifier = Modifier.weight(1f),
                            errorModifier = if (page == failed) Modifier.focusRequester(errorFocus).focusGroup() else Modifier,
                        )
                    }
                }
            }
        }
        ReaderBar(showsBars, Modifier.align(Alignment.TopCenter)) {
            ReaderHeader(model.opened.book.title, onBackClick, contentPadding) {
                if (keyFocus.isTelevision) {
                    RoundIconButton(
                        icon = Icons.Rounded.FitScreen,
                        label = "Fit to width",
                        onClick = {
                            model.onFitsWidthChange(!fitsWidth)
                            if (!fitsWidth && spreads.hasTwoPages) model.onStyleChange(model.style.copy(hasTwoPages = false))
                        },
                        modifier = Modifier.focusRequester(headerFocus).padding(end = Space.xs),
                        isFilled = fitsWidth,
                        state = if (fitsWidth) "On" else "Off",
                    )
                }
                if (canShowTwoPages) TwoPagesButton(model, Modifier.padding(end = Space.xs))
                RoundIconButton(
                    icon = Icons.Rounded.SwapHoriz,
                    label = "Read from right to left",
                    onClick = { model.onRightToLeftChange(!isRightToLeft) },
                    modifier = Modifier
                        .then(if (keyFocus.isTelevision) Modifier else Modifier.focusRequester(headerFocus))
                        .padding(end = Space.xs),
                    isFilled = isRightToLeft,
                    state = if (isRightToLeft) "On" else "Off",
                )
            }
        }
        ReaderBar(showsBars, Modifier.align(Alignment.BottomCenter)) {
            ReaderFooter(contentPadding) { PageBar(pager, spreads, isRightToLeft, sliderFocus) }
        }
    }
}

/** The server draws the pages of a PDF, those of a comic are only sent as they are. */
private fun OpenBookResponse.pageAddress(
    page: Int,
    size: IntSize,
    fitsWidth: Boolean,
): String {
    val address = "${pageUrl.orEmpty()}$page"
    if (file.format != BookFormat.PDF) return address
    return "$address?width=${if (fitsWidth) size.width else minOf(size.width, size.height) * 2}"
}

/** What is known of the pages around the current one. */
private class ShownPages {
    private val pages = mutableMapOf<Int, ShownPage>()

    operator fun get(page: Int): ShownPage = pages.getOrPut(page) { ShownPage() }

    fun keepNear(shown: List<Int>) {
        pages.keys.removeAll { it !in shown.first() - 2..shown.last() + 2 }
    }
}

@Stable
private class ShownPage {
    var hasFailed by mutableStateOf(false)

    /** From the top of a page that is as wide as the screen at 0 to its end at 1. */
    val place = Animatable(0f)
    var visibleHeight = 0

    /** Of a page that is as wide as the screen, 0 until it is loaded. */
    var fullHeight = 0

    /** Null when the page ends here. */
    fun nextPlace(isForward: Boolean): Float? {
        val hidden = fullHeight - visibleHeight
        val current = place.targetValue
        if (hidden <= 0 || current == if (isForward) 1f else 0f) return null
        val step = visibleHeight * STEP_SHARE / hidden
        return (if (isForward) current + step else current - step).coerceIn(0f, 1f)
    }
}

/** Two pages next to each other are only of use there. */
internal val isLandscape: Boolean
    @Composable get() = LocalWindowInfo.current.containerSize.run { width > height }

@Composable
internal fun TwoPagesButton(
    model: BookReaderScreenModel.Loaded,
    modifier: Modifier = Modifier,
) {
    val isOn = model.style.hasTwoPages
    RoundIconButton(
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        label = "Two pages",
        onClick = { model.onStyleChange(model.style.copy(hasTwoPages = !isOn)) },
        modifier = modifier,
        isFilled = isOn,
        state = if (isOn) "On" else "Off",
    )
}

/** How the page that is shown is enlarged. */
private class PageZoom {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var size = IntSize.Zero

    val isZoomed: Boolean get() = scale > 1f

    /** @param centroid what stays where it is, the center when it is unspecified. */
    fun change(
        centroid: Offset,
        zoom: Float,
        pan: Offset,
    ) {
        val previous = scale
        scale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
        val change = scale / previous
        val center = size.center.toOffset()
        val point = centroid.takeOrElse { center } - center
        moveTo(offset * change + point * (1 - change) + pan)
    }

    /** @param point from the center. */
    fun toggle(point: Offset) {
        if (isZoomed) return reset()
        scale = DOUBLE_TAP_ZOOM
        moveTo(point * (1 - DOUBLE_TAP_ZOOM))
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    /** The page can't leave the screen. */
    private fun moveTo(target: Offset) {
        val maxX = size.width * (scale - 1) / 2
        val maxY = size.height * (scale - 1) / 2
        offset = Offset(target.x.coerceIn(-maxX, maxX), target.y.coerceIn(-maxY, maxY))
    }
}

/**
 * Two fingers zoom, and one moves an enlarged page. This sees them before the pager, which would turn the page as soon as one of them
 * moves to the side.
 */
private fun Modifier.zoomsWithFingers(zoom: PageZoom): Modifier =
    pointerInput(zoom) {
        awaitEachGesture {
            var isUsed = false
            var distance = Offset.Zero
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pan = event.calculatePan()
                if (event.changes.count { it.pressed } > 1) isUsed = true
                distance += pan
                if (zoom.isZoomed && distance.getDistance() > viewConfiguration.touchSlop) isUsed = true
                if (isUsed) {
                    zoom.change(event.calculateCentroid(useCurrent = false), event.calculateZoom(), pan)
                    event.changes.forEach { it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }

@Composable
private fun PagePager(
    pager: PagerState,
    isRightToLeft: Boolean,
    zoom: PageZoom,
    content: @Composable (page: Int, modifier: Modifier) -> Unit,
) {
    val transforming = rememberTransformableState { centroid, zoomChange, panChange, _ -> zoom.change(centroid, zoomChange, panChange) }
    HorizontalPager(
        state = pager,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { zoom.size = it }
            .zoomsWithFingers(zoom)
            // For touchpads, and the wheel of a mouse with Ctrl.
            .transformable(transforming, canPan = { zoom.isZoomed }),
        // The next page is there before the user turns to it.
        beyondViewportPageCount = 1,
        reverseLayout = isRightToLeft,
        userScrollEnabled = !zoom.isZoomed,
        key = { it },
    ) { page ->
        content(
            page,
            Modifier.graphicsLayer {
                if (page != pager.settledPage) return@graphicsLayer
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y
            },
        )
    }
}

/** @param side from -1 for the left edge to 1 for the right one. */
@Composable
private fun BookPage(
    address: (IntSize) -> String,
    page: Int,
    shown: ShownPage,
    fitsWidth: Boolean,
    side: Float,
    openOutside: MenuAction?,
    modifier: Modifier = Modifier,
    errorModifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    var attempt by remember { mutableIntStateOf(0) }
    key(attempt) {
        var isLoading by remember { mutableStateOf(true) }
        var size by remember { mutableStateOf(IntSize.Zero) }
        Box(modifier.fillMaxSize().onSizeChanged { size = it }, contentAlignment = Alignment.Center) {
            if (shown.hasFailed) {
                ErrorState(
                    message = "Couldn't load page ${page + 1}.",
                    onRetry = {
                        shown.hasFailed = false
                        attempt += 1
                    },
                    modifier = errorModifier,
                    other = openOutside,
                )
            } else if (size != IntSize.Zero) {
                val isFullHeight = !fitsWidth || shown.fullHeight <= size.height
                AsyncImage(
                    model = remember(page, size, fitsWidth) {
                        ImageRequest
                            .Builder(context)
                            .data(address(size))
                            .size(
                                if (fitsWidth) {
                                    Size(size.width, Dimension.Undefined)
                                } else {
                                    // Text has to be readable when it is enlarged.
                                    Size(size.width * 2, size.height * 2)
                                },
                            ).build()
                    },
                    contentDescription = "Page ${page + 1}",
                    contentScale = if (fitsWidth) ContentScale.FillWidth else ContentScale.Fit,
                    alignment = if (isFullHeight) BiasAlignment(side, 0f) else BiasAlignment(0f, shown.place.value * 2 - 1),
                    onSuccess = {
                        val picture = it.painter.intrinsicSize
                        shown.visibleHeight = size.height
                        shown.fullHeight = (size.width * picture.height / picture.width).roundToInt()
                        isLoading = false
                    },
                    onError = { shown.hasFailed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (isLoading && !shown.hasFailed) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading" })
            }
        }
    }
}

@Composable
private fun PageBar(
    pager: PagerState,
    spreads: PageSpreads,
    isRightToLeft: Boolean,
    sliderFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    // While the slider is moved, the pages in between are not loaded.
    var chosen by remember { mutableStateOf<Float?>(null) }
    val shown = chosen?.roundToInt() ?: pager.currentPage
    Box(modifier.fillMaxWidth()) {
        Column(Modifier.listWidth().padding(horizontal = Space.m), horizontalAlignment = Alignment.CenterHorizontally) {
            if (spreads.count > 1) {
                CompositionLocalProvider(LocalLayoutDirection provides if (isRightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    ThinSlider(
                        value = chosen ?: pager.currentPage.toFloat(),
                        onValueChange = { chosen = it },
                        onValueChangeFinished = {
                            val page = chosen?.roundToInt()
                            chosen = null
                            if (page != null) scope.launch { pager.scrollToPage(page) }
                        },
                        valueRange = 0f..(spreads.count - 1).toFloat(),
                        modifier = Modifier.focusRequester(sliderFocus).semantics {
                            contentDescription = "Page"
                            stateDescription = spreads.label(shown)
                        },
                    )
                }
            }
            Text(
                text = spreads.label(shown),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = Space.xs),
            )
        }
    }
}
