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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.toOffset
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.ReadingPosition
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.components.ThinSlider
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.isScreenReaderOn
import anystream.ui.util.listWidth
import anystream.util.ignoreFailure
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val MAX_ZOOM = 4f
private const val DOUBLE_TAP_ZOOM = 2.5f

private val BarColor = colors.background.copy(alpha = 0.8f)

@Composable
internal fun BookReaderScreen(
    model: BookReaderScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (model is BookReaderScreenModel.Loaded && model.opened.pageUrl != null && model.opened.file.length > 0) {
        ComicReader(model, model.opened.pageUrl.orEmpty(), onBackClick, modifier)
        return
    }
    val epubContent = epubContent()
    if (model is BookReaderScreenModel.Loaded && model.opened.chapters.isNotEmpty() && epubContent != null) {
        key(model.opened) { EpubReader(model, epubContent, onBackClick, modifier) }
        return
    }
    val uriHandler = LocalUriHandler.current
    Column(modifier.fillMaxSize()) {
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
                message = "Open this book in another app to read it.",
                icon = Icons.AutoMirrored.Rounded.MenuBook,
                actionLabel = "Open",
                onAction = { ignoreFailure { uriHandler.openUri(model.opened.fileUrl) } },
            )
        }
    }
}

/** Page by page, by swiping, tapping on the sides, with the slider or with the keys of a keyboard or remote control. */
@Composable
private fun ComicReader(
    model: BookReaderScreenModel.Loaded,
    pageUrl: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pageCount = model.opened.file.length
    val isRightToLeft = model.isRightToLeft
    val pager = rememberPagerState(initialPage = model.start.position.coerceIn(0, pageCount - 1)) { pageCount }
    val scope = rememberCoroutineScope()
    val zoom = remember { PageZoom() }
    var areBarsVisible by rememberSaveable { mutableStateOf(true) }
    val isScreenReaderOn = isScreenReaderOn()
    val showsBars = areBarsVisible || isScreenReaderOn
    val onPositionChange by rememberUpdatedState(model.onPositionChange)
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { page ->
            zoom.reset()
            onPositionChange(ReadingPosition(page))
        }
    }

    fun turn(pages: Int) {
        val target = pager.targetPage + pages
        if (target !in 0 until pageCount) {
            areBarsVisible = true
            return
        }
        areBarsVisible = false
        scope.launch { pager.animateScrollToPage(target) }
    }
    val pageFocus = remember { FocusRequester() }
    val headerFocus = remember { FocusRequester() }
    val sliderFocus = remember { FocusRequester() }
    var isPageFocused by remember { mutableStateOf(false) }
    LaunchedEffect(showsBars) { pageFocus.requestFocus() }

    fun onKey(event: KeyEvent): Boolean {
        val pages = when (event.key) {
            Key.DirectionRight -> if (isRightToLeft) -1 else 1
            Key.DirectionLeft -> if (isRightToLeft) 1 else -1
            Key.PageDown, Key.Spacebar -> 1
            Key.PageUp -> -1
            else -> 0
        }
        if (event.type != KeyEventType.KeyDown) return pages != 0
        when {
            pages != 0 -> turn(pages)

            !showsBars && event.key in SHOW_BARS_KEYS -> areBarsVisible = true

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
            .onKeyEvent(::onKey),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(pageFocus)
                .onFocusChanged { isPageFocused = it.isFocused }
                .focusable()
                .semantics {
                    contentDescription = model.opened.book.title
                    stateDescription = pageLabel(pager.currentPage, pageCount)
                }.pointerInput(isRightToLeft) {
                    detectTapGestures(
                        onDoubleTap = { zoom.toggle(it - Offset(size.width / 2f, size.height / 2f)) },
                        onTap = { tap ->
                            val side = if (zoom.isZoomed) 0 else (tap.x * 3 / size.width).toInt() - 1
                            if (side == 0) areBarsVisible = !areBarsVisible else turn(if (isRightToLeft) -side else side)
                        },
                    )
                },
        ) {
            ComicPages(pager, pageUrl, isRightToLeft, zoom)
        }
        ReaderBar(showsBars, Modifier.align(Alignment.TopCenter)) {
            ScreenHeader(model.opened.book.title, onBackClick, Modifier.background(BarColor)) {
                RoundIconButton(
                    icon = Icons.Rounded.SwapHoriz,
                    label = "Read from right to left",
                    onClick = { model.onRightToLeftChange(!isRightToLeft) },
                    modifier = Modifier.focusRequester(headerFocus).padding(end = Space.xs),
                    isFilled = isRightToLeft,
                    state = if (isRightToLeft) "On" else "Off",
                )
            }
        }
        ReaderBar(showsBars, Modifier.align(Alignment.BottomCenter)) { PageBar(pager, pageCount, isRightToLeft, sliderFocus) }
    }
}

@Composable
private fun ReaderBar(
    isVisible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) = AnimatedVisibility(isVisible, modifier, enter = fadeIn(tween(BAR_MILLIS)), exit = fadeOut(tween(BAR_MILLIS))) { content() }

private const val BAR_MILLIS = 200

private val SHOW_BARS_KEYS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionCenter, Key.Enter)

private fun pageLabel(
    page: Int,
    pageCount: Int,
) = "Page ${page + 1} of $pageCount"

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

@Composable
private fun ComicPages(
    pager: PagerState,
    pageUrl: String,
    isRightToLeft: Boolean,
    zoom: PageZoom,
) {
    val transforming = rememberTransformableState { centroid, zoomChange, panChange, _ -> zoom.change(centroid, zoomChange, panChange) }
    HorizontalPager(
        state = pager,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { zoom.size = it }
            // Without zoom a finger turns the page instead.
            .transformable(transforming, canPan = { zoom.isZoomed }),
        // The next page is there before the user turns to it.
        beyondViewportPageCount = 1,
        reverseLayout = isRightToLeft,
        userScrollEnabled = !zoom.isZoomed,
        key = { it },
    ) { page ->
        ComicPage(
            url = "$pageUrl$page",
            page = page,
            modifier = Modifier.graphicsLayer {
                if (page != pager.settledPage) return@graphicsLayer
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y
            },
        )
    }
}

@Composable
private fun ComicPage(
    url: String,
    page: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    var attempt by remember { mutableIntStateOf(0) }
    key(attempt) {
        var isLoading by remember { mutableStateOf(true) }
        var hasFailed by remember { mutableStateOf(false) }
        var size by remember { mutableStateOf(IntSize.Zero) }
        Box(modifier.fillMaxSize().onSizeChanged { size = it }, contentAlignment = Alignment.Center) {
            if (hasFailed) {
                ErrorState("Couldn't load page ${page + 1}.", onRetry = { attempt += 1 })
            } else if (size != IntSize.Zero) {
                AsyncImage(
                    model = remember(url, size) {
                        ImageRequest
                            .Builder(context)
                            .data(url)
                            // Text has to be readable when it is enlarged.
                            .size(size.width * 2, size.height * 2)
                            .build()
                    },
                    contentDescription = "Page ${page + 1}",
                    contentScale = ContentScale.Fit,
                    onSuccess = { isLoading = false },
                    onError = { hasFailed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (isLoading && !hasFailed) CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading" })
        }
    }
}

@Composable
private fun PageBar(
    pager: PagerState,
    pageCount: Int,
    isRightToLeft: Boolean,
    sliderFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    // While the slider is moved, the pages in between are not loaded.
    var chosen by remember { mutableStateOf<Float?>(null) }
    val shown = chosen?.roundToInt() ?: pager.currentPage
    Box(modifier.fillMaxWidth().background(BarColor)) {
        Column(Modifier.listWidth().padding(horizontal = Space.m), horizontalAlignment = Alignment.CenterHorizontally) {
            if (pageCount > 1) {
                CompositionLocalProvider(LocalLayoutDirection provides if (isRightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    ThinSlider(
                        value = chosen ?: pager.currentPage.toFloat(),
                        onValueChange = { chosen = it },
                        onValueChangeFinished = {
                            val page = chosen?.roundToInt()
                            chosen = null
                            if (page != null) scope.launch { pager.scrollToPage(page) }
                        },
                        valueRange = 0f..(pageCount - 1).toFloat(),
                        modifier = Modifier.focusRequester(sliderFocus).semantics {
                            contentDescription = "Page"
                            stateDescription = pageLabel(shown, pageCount)
                        },
                    )
                }
            }
            Text(
                text = pageLabel(shown, pageCount),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = Space.xs),
            )
        }
    }
}
