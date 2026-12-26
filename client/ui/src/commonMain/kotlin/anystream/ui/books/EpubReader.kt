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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.BackHandler
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.util.ignoreFailure
import kotlinx.coroutines.flow.filterNotNull

private const val MAX_LEVEL = 4

private val PositionSaver = listSaver<ReadingPosition, Any>(
    save = { listOf(it.position, it.part) },
    restore = { ReadingPosition(it[0] as Int, it[1] as Float) },
)

/** One chapter after the other, the bars stay visible because taps belong to the links of the book. */
@Composable
internal fun EpubReader(
    model: BookReaderScreenModel.Loaded,
    content: EpubContent,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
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
    Column(modifier.fillMaxSize().keepScreenOn()) {
        ScreenHeader(title = opened.book.title, onBackClick = onBackClick) {
            if (opened.contents.isNotEmpty()) {
                RoundIconButton(Icons.AutoMirrored.Rounded.List, "Contents", onClick = { showsContents = true }, isFilled = false)
            }
            RoundIconButton(Icons.Rounded.FormatSize, "Text and colors", onClick = { showsStyle = true }, isFilled = false)
            val openOutside = MenuAction("Open in another app", Icons.AutoMirrored.Rounded.OpenInNew) {
                ignoreFailure { uriHandler.openUri(opened.fileUrl) }
            }
            OverflowMenu(listOf(MenuGroup(openOutside)), isFilled = false)
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            content(pages, Modifier.fillMaxSize())
            when {
                pages.hasFailed -> StatusScreen(
                    modifier = Modifier.background(MaterialTheme.colorScheme.background),
                    message = "Couldn't load this chapter.",
                    actionLabel = "Try again",
                    onRetry = { if (pages.isGone) model.onReopen() else pages.reload() },
                )

                !pages.isShown -> StatusScreen(Modifier.background(pages.style.theme.backgroundColor))
            }
        }
        ChapterBar(pages, chapterCount = opened.chapters.size)
    }
    if (showsContents) {
        ContentsSheet(
            contents = opened.contents,
            chapter = pages.chapter,
            onSelect = {
                showsContents = false
                pages.open(it.chapter, it.anchor)
            },
            onDismiss = { showsContents = false },
        )
    }
    if (showsStyle) StyleSheet(model.style, model.onStyleChange, onDismiss = { showsStyle = false })
}

@Composable
private fun ChapterBar(
    pages: EpubPages,
    chapterCount: Int,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Space.xxs),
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
                    text = "Chapter ${pages.chapter + 1} of $chapterCount",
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
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.arrowKeys(),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = colors.surfaceContainer,
    ) {
        SheetTitle("Contents")
        LazyColumn(state = rememberLazyListState(current), contentPadding = PaddingValues(bottom = Space.m)) {
            items(contents) { entry ->
                val isCurrent = entry.chapter == chapter
                Text(
                    text = entry.title,
                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusShape(Corners.small)
                        .selectable(selected = isCurrent, role = Role.Button, onClick = { onSelect(entry) })
                        .heightIn(min = 48.dp)
                        .padding(horizontal = Space.l, vertical = Space.s)
                        .padding(start = Space.m * entry.level.coerceIn(0, MAX_LEVEL)),
                )
            }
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
