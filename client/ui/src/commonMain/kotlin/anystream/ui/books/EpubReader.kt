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

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.BookContentsEntry
import anystream.models.api.ReaderStyle
import anystream.models.api.ReaderTheme
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.EpubPages
import anystream.presentation.books.ReadingPosition
import anystream.ui.components.BottomSheet
import anystream.ui.components.ChoiceChip
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.SheetTitle
import anystream.ui.components.StatusScreen
import anystream.ui.forms.SidePanel
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.BackHandler
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_SIDE_MARGIN
import anystream.ui.util.arrowKeys
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.menuKeys
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.takesFocus
import anystream.util.ignoreFailure
import kotlinx.coroutines.flow.filterNotNull
import kotlin.math.roundToInt

private const val MAX_LEVEL = 4

private val PositionSaver = listSaver<ReadingPosition, Any>(
    save = { listOf(it.position, it.part) },
    restore = { ReadingPosition(it[0] as Int, it[1] as Float) },
)

/** One chapter after the other. */
@Composable
internal fun EpubReader(
    model: BookReaderScreenModel.Loaded,
    content: EpubContent,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    openOutside: MenuAction? = null,
) {
    val opened = model.opened
    val uriHandler = LocalUriHandler.current
    // The activity can be created again without opening the book again.
    var position by rememberSaveable(stateSaver = PositionSaver) { mutableStateOf(model.start) }
    val pages = remember {
        EpubPages(opened, position, model.style, onOpenLink = { ignoreFailure { uriHandler.openUri(it) } })
    }
    val onPositionChange by rememberUpdatedState(model.onPositionChange)
    LaunchedEffect(pages) {
        snapshotFlow { pages.position }.filterNotNull().collect {
            position = it
            onPositionChange(it)
        }
    }
    LaunchedEffect(model.style) { pages.changeStyle(model.style) }
    BackHandler(enabled = pages.canReturn, onBack = pages::goBack)
    var showsContents by remember { mutableStateOf(false) }
    var showsStyle by remember { mutableStateOf(false) }
    // Only a remote control needs to show and hide them.
    var showsBars by rememberSaveable { mutableStateOf(false) }
    val actions = @Composable { modifier: Modifier ->
        if (opened.contents.isNotEmpty()) {
            RoundIconButton(Icons.AutoMirrored.Rounded.List, "Contents", { showsContents = true }, modifier, isFilled = false)
        }
        RoundIconButton(
            icon = Icons.Rounded.FormatSize,
            label = "Text and colors",
            onClick = { showsStyle = true },
            modifier = if (opened.contents.isEmpty()) modifier else Modifier,
            isFilled = false,
        )
        if (isLandscape) TwoPagesButton(model)
        if (openOutside != null) OverflowMenu(listOf(MenuGroup(openOutside)), isFilled = false)
    }
    if (LocalKeyFocus.current.isTelevision) {
        RemoteLayout(model, pages, showsBars, { showsBars = it }, content, contentPadding, actions, modifier)
    } else {
        // The bars stay visible because taps belong to the links of the book.
        Column(modifier.fillMaxSize().keepsScreenOnToRead(lastInput = null)) {
            ScreenHeader(title = opened.book.title, onBackClick = onBackClick) { actions(Modifier) }
            ChapterContent(model, pages, content, Modifier.weight(1f).fillMaxWidth())
            ChapterBar(pages, chapterCount = opened.chapters.size)
        }
    }
    if (showsContents) {
        ContentsSheet(
            contents = opened.contents,
            chapter = pages.chapter,
            onSelect = {
                showsContents = false
                showsBars = false
                pages.open(it.chapter, it.anchor)
            },
            onDismiss = { showsContents = false },
        )
    }
    if (showsStyle) StyleSheet(model.style, model.onStyleChange, onDismiss = { showsStyle = false })
}

@Composable
private fun ChapterContent(
    model: BookReaderScreenModel.Loaded,
    pages: EpubPages,
    content: EpubContent,
    modifier: Modifier = Modifier,
) = Box(modifier.clipToBounds()) {
    content(pages, Modifier.fillMaxSize())
    when {
        pages.hasFailed -> StatusScreen(
            modifier = Modifier.background(MaterialTheme.colorScheme.background),
            message = "Couldn't load this chapter.",
            onRetry = { if (pages.isGone) model.onReopen() else pages.reload() },
        )

        !pages.isShown -> StatusScreen(Modifier.background(pages.style.theme.backgroundColor))
    }
}

/** The whole screen of a TV is for the text. Up and Down scroll, Left and Right turn the pages, and OK shows the bars. */
@Composable
private fun RemoteLayout(
    model: BookReaderScreenModel.Loaded,
    pages: EpubPages,
    showsBars: Boolean,
    onShowsBarsChange: (Boolean) -> Unit,
    content: EpubContent,
    contentPadding: PaddingValues,
    actions: @Composable (first: Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val chapterCount = model.opened.chapters.size
    val background = if (pages.hasFailed) MaterialTheme.colorScheme.background else pages.style.theme.backgroundColor
    val textFocus = remember { FocusRequester() }
    val barFocus = remember { FocusRequester() }
    val canFocusText = !showsBars && !pages.hasFailed
    var keyCount by remember { mutableIntStateOf(0) }
    var heldKey by remember { mutableStateOf<Key?>(null) }
    LaunchedEffect(showsBars, pages.hasFailed) {
        if (showsBars) {
            barFocus.requestFocus()
        } else if (!pages.hasFailed) {
            textFocus.requestFocus()
        }
    }
    BackHandler(enabled = showsBars) { onShowsBarsChange(false) }

    fun onKey(event: KeyEvent): Boolean {
        if (showsBars) return false
        val isForward = when (event.key) {
            Key.DirectionRight, Key.PageDown, Key.ChannelDown, Key.Spacebar -> true
            Key.DirectionLeft, Key.PageUp, Key.ChannelUp -> false
            else -> null
        }
        val isDown = when (event.key) {
            Key.DirectionDown -> true
            Key.DirectionUp -> false
            else -> null
        }
        // OK belongs to the button that tries again.
        val showsBarsNext = event.key in SHOW_BARS_KEYS || (isDown != null && pages.hasFailed)
        if (isForward == null && isDown == null && !showsBarsNext) return false
        val isHeld = heldKey == event.key
        heldKey = event.key.takeIf { event.type == KeyEventType.KeyDown }
        when {
            // Whole chapters would pass by.
            isForward != null -> if (event.type == KeyEventType.KeyDown && !isHeld) pages.turn(isForward)

            isDown != null && !showsBarsNext -> if (event.type == KeyEventType.KeyDown) pages.scroll(isDown, isHeld)

            // The button that gets the focus would be pressed by the release.
            event.type == KeyEventType.KeyUp && isHeld -> onShowsBarsChange(true)
        }
        return true
    }
    Box(
        modifier
            .fillMaxSize()
            .background(background)
            .keepsScreenOnToRead(keyCount)
            .onPreviewKeyEvent {
                keyCount += 1
                if (it.type == KeyEventType.KeyDown) model.onKeysSeen()
                false
            }.onKeyEvent(::onKey),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(textFocus)
                .keepsFocus(isFirst = canFocusText)
                .focusProperties { canFocus = canFocusText }
                .focusable()
                .semantics {
                    contentDescription = model.opened.book.title
                    stateDescription = pages.placeLabel(chapterCount)
                }.padding(contentPadding)
                .padding(horizontal = TV_SIDE_MARGIN),
        ) {
            ChapterContent(model, pages, content, Modifier.fillMaxSize())
            val part = pages.position?.part
            if (pages.isShown && part != null && !pages.isSideways) {
                // Lines aren't cut off in the middle, they are complete on the next page.
                if (part > 0f) Fade(background, isAtTop = true, Modifier.align(Alignment.TopCenter))
                if (part < 1f) Fade(background, isAtTop = false, Modifier.align(Alignment.BottomCenter))
            }
        }
        ReaderBar(showsBars, Modifier.align(Alignment.TopCenter)) {
            ReaderHeader(model.opened.book.title, onBackClick = {}, contentPadding) { actions(Modifier.focusRequester(barFocus)) }
        }
        ReaderBar(showsBars, Modifier.align(Alignment.BottomCenter)) {
            ReaderFooter(contentPadding) { ChapterBar(pages, chapterCount, Modifier.listWidth(), pages.placeLabel(chapterCount)) }
        }
        if (model.showsKeys && pages.isShown && !showsBars) {
            KeysHint(Modifier.align(Alignment.BottomCenter).padding(contentPadding).padding(bottom = Space.m))
        }
    }
}

private val FADE_HEIGHT = 24.dp

@Composable
private fun Fade(
    background: Color,
    isAtTop: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = listOf(background, background.copy(alpha = 0f))
    Box(modifier.fillMaxWidth().height(FADE_HEIGHT).background(Brush.verticalGradient(if (isAtTop) colors else colors.asReversed())))
}

@Composable
private fun KeysHint(modifier: Modifier = Modifier) =
    Surface(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = Corners.full,
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    ) {
        Text(
            text = "Scroll with Up and Down, or turn pages with Left and Right. Press OK for the contents and text size.",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
        )
    }

/** Like "Chapter 3 of 12 · 21%". */
private fun EpubPages.placeLabel(chapterCount: Int): String {
    val part = position?.takeIf { it.position == chapter }?.part ?: 0f
    return "${chapterLabel(chapterCount)} · ${((chapter + part) * 100 / chapterCount).roundToInt()}%"
}

private fun EpubPages.chapterLabel(chapterCount: Int) = "Chapter ${chapter + 1} of $chapterCount"

@Composable
private fun ChapterBar(
    pages: EpubPages,
    chapterCount: Int,
    modifier: Modifier = Modifier,
    label: String = pages.chapterLabel(chapterCount),
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundIconButton(
            icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            label = "Previous chapter",
            onClick = { pages.open(pages.chapter - 1) },
            isFilled = false,
            isEnabled = pages.chapter > 0,
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (pages.canReturn) {
                TextButton(onClick = pages::goBack) { Text("Back to where you were") }
            } else {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        RoundIconButton(
            icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            label = "Next chapter",
            onClick = { pages.open(pages.chapter + 1) },
            isFilled = false,
            isEnabled = pages.chapter < chapterCount - 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContentsSheet(
    contents: List<BookContentsEntry>,
    chapter: Int,
    onSelect: (BookContentsEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val current = remember { contents.indexOfFirst { it.chapter == chapter }.coerceAtLeast(0) }
    if (LocalKeyFocus.current.isTelevision) {
        SidePanel(onDismiss, Modifier.menuKeys()) {
            SheetTitle("Contents")
            ContentsList(contents, chapter, current, onSelect)
        }
        return
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.arrowKeys(),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = colors.surfaceContainer,
    ) {
        SheetTitle("Contents")
        ContentsList(contents, chapter, current, onSelect)
    }
}

/** @param current the first line of the [chapter]. */
@Composable
private fun ContentsList(
    contents: List<BookContentsEntry>,
    chapter: Int,
    current: Int,
    onSelect: (BookContentsEntry) -> Unit,
) {
    val state = rememberLazyListState(current)
    LazyColumn(
        modifier = Modifier.fadesAtEnds(state, colors.surfaceContainer).scrollsToEnds(state),
        state = state,
        contentPadding = PaddingValues(bottom = Space.m),
    ) {
        itemsIndexed(contents) { index, entry ->
            val isCurrent = entry.chapter == chapter
            Text(
                text = entry.title,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .takesFocus(index == current)
                    .focusShape(Corners.small)
                    .selectable(selected = isCurrent, role = Role.Button, onClick = { onSelect(entry) })
                    .heightIn(min = 48.dp)
                    .padding(horizontal = Space.l, vertical = Space.s)
                    .padding(start = Space.m * entry.level.coerceIn(0, MAX_LEVEL)),
            )
        }
    }
}

@Composable
private fun StyleSheet(
    style: ReaderStyle,
    onChange: (ReaderStyle) -> Unit,
    onDismiss: () -> Unit,
) {
    BottomSheet(onDismiss) {
        SheetTitle("Text and colors")
        Row(
            modifier = Modifier.padding(horizontal = Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(
                icon = Icons.Rounded.Remove,
                label = "Smaller text",
                onClick = { onChange(style.resized(-1)) },
                isFilled = false,
                isEnabled = style.canShrink,
            )
            Text(
                text = "${style.textSize}%",
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 56.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
            RoundIconButton(
                icon = Icons.Rounded.Add,
                label = "Larger text",
                onClick = { onChange(style.resized(1)) },
                modifier = Modifier.takesFocus(),
                isFilled = false,
                isEnabled = style.canGrow,
            )
        }
        FlowRow(
            modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            ReaderTheme.entries.forEach { theme ->
                ChoiceChip(
                    label = theme.label,
                    isSelected = theme == style.theme,
                    onClick = { onChange(style.copy(theme = theme)) },
                )
            }
        }
    }
}
