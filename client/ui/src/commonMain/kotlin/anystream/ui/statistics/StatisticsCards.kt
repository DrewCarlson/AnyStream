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
package anystream.ui.statistics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.TableRows
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.StatsKind
import anystream.presentation.statistics.BarRow
import anystream.presentation.statistics.StatsFigure
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.TableModel
import anystream.ui.components.MediaImage
import anystream.ui.components.RoundIconButton
import anystream.ui.components.isVertical
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.WindowSize
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.windowSize

/** Keeps the charts from becoming too wide in large windows. Belongs inside of what scrolls, so the margins scroll too. */
@Composable
internal fun Modifier.pageWidth(hasMargins: Boolean = true): Modifier {
    // The same as on the other pages beside the list of the settings.
    return fillMaxWidth()
        .wrapContentWidth()
        .widthIn(max = 1160.dp + Space.m * 2)
        .fillMaxWidth()
        .then(if (hasMargins) Modifier.padding(horizontal = Space.m) else Modifier)
}

/** Whether fewer and larger parts and labels are needed. */
internal val hasCompactCharts: Boolean
    @Composable get() = windowSize == WindowSize.COMPACT || windowSize == WindowSize.TELEVISION

/** Whether two cards are next to each other. */
internal val hasTwoColumns: Boolean
    @Composable get() = windowSize >= WindowSize.TELEVISION

/** Whether all filters fit in one row. */
internal val hasWideFilters: Boolean
    @Composable get() = windowSize >= WindowSize.EXPANDED

internal val StatsKind?.icon: ImageVector
    get() = when (this) {
        StatsKind.SHOWS -> Icons.Rounded.Tv
        StatsKind.MOVIES -> Icons.Rounded.Movie
        StatsKind.MUSIC -> Icons.Rounded.MusicNote
        StatsKind.AUDIOBOOKS -> Icons.Rounded.Headphones
        null -> Icons.Rounded.VideoLibrary
    }

/**
 * A part of the statistics with its title.
 *
 * @param table the same values as in the [content], which it can be replaced with.
 */
@Composable
internal fun StatsCard(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    table: (() -> TableModel)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    var showsTable by rememberSaveable { mutableStateOf(false) }
    Column(
        // The box with a value can be higher than the chart, so nothing is cut off.
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, Corners.medium)
            .padding(horizontal = Space.m)
            .padding(top = Space.xxs, bottom = Space.m),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            actions()
            if (table != null) {
                RoundIconButton(
                    icon = if (showsTable) Icons.Rounded.BarChart else Icons.Rounded.TableRows,
                    label = "$title: ${if (showsTable) StatsText.SHOW_AS_CHART else StatsText.SHOW_AS_TABLE}",
                    onClick = { showsTable = !showsTable },
                    isFilled = false,
                )
            }
        }
        if (showsTable && table != null) TableView(table()) else content()
    }
}

/** Scrolls itself, as a year has many days. */
@Composable
private fun ColumnScope.TableView(table: TableModel) {
    val state = rememberLazyListState()
    TableLine(table.headers, isHeader = true)
    LazyColumn(state = state, modifier = Modifier.scrollsToEnds(state).fillMaxWidth().heightIn(max = 320.dp)) {
        items(table.rows) { row ->
            TableLine(
                cells = row,
                isHeader = false,
                modifier = Modifier.scrollsWithKeys().semantics(mergeDescendants = true) {
                    contentDescription = row.first() + row.drop(1).withIndex().joinToString("") { (index, value) ->
                        ", ${table.headers.getOrNull(index + 1).orEmpty()} $value"
                    }
                },
            )
        }
    }
}

@Composable
private fun TableLine(
    cells: List<String>,
    isHeader: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        cells.forEachIndexed { index, cell ->
            Text(
                text = cell,
                style = if (isHeader) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall,
                color = if (isHeader) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                textAlign = if (index == 0) TextAlign.Start else TextAlign.End,
                modifier = Modifier.weight(if (index == 0) 1.6f else 1f),
            )
        }
    }
}

/** Text at the end of the title of a card, which leads on. */
@Composable
internal fun CardLink(
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun Hint(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(top = Space.xs),
    )
}

/** Numbers with a small title, as many next to each other as fit. */
@Composable
internal fun FigureItem(
    figure: StatsFigure,
    modifier: Modifier = Modifier,
) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(figure.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(figure.value, style = MaterialTheme.typography.titleMedium)
        figure.before?.let {
            Text("Before $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** @param share from 0 to 1. */
@Composable
internal fun Bar(
    share: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(3.dp)
    Box(modifier.fillMaxWidth().height(6.dp).background(StatsColors.nothing, shape)) {
        // Whatever was played has to be visible.
        if (share > 0) Box(Modifier.fillMaxWidth(share.coerceIn(0.01f, 1f)).fillMaxHeight().background(color, shape))
    }
}

/** Values that are compared by the length of their bars, each leads to what is behind it. */
@Composable
internal fun <T> BarList(
    rows: List<BarRow<T>>,
    onOpen: (T) -> Unit,
    modifier: Modifier = Modifier,
    color: Color = StatsColors.shows,
    leading: @Composable ((T) -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth()) {
        rows.forEach { row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .keepsFocus()
                    .focusShape(Corners.small)
                    .clickable(role = Role.Button) { onOpen(row.key) }
                    .heightIn(min = 48.dp)
                    .padding(vertical = Space.xxs, horizontal = Space.xxs),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leading?.invoke(row.key)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Text(
                            text = row.label,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = row.value,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Bar(row.size, color)
                }
            }
        }
    }
}

/** One of a few choices that are all visible. Scrolls sideways with large text. Up and Down lead to the selected one. */
@Composable
internal fun <T> SegmentChoice(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    padding: Dp = Space.m,
) {
    val scheme = MaterialTheme.colorScheme
    val selectedFocus = remember { FocusRequester() }
    Row(
        modifier
            .semantics { contentDescription = label }
            .background(scheme.surfaceContainerHighest, Corners.full)
            .clip(Corners.full)
            .horizontalScroll(rememberScrollState())
            .focusProperties { onEnter = { if (requestedFocusDirection.isVertical) selectedFocus.requestFocus() } }
            .focusGroup()
            .selectableGroup(),
    ) {
        options.forEach { (value, name) ->
            val isSelected = value == selected
            Box(
                modifier = Modifier
                    .then(if (isSelected) Modifier.focusRequester(selectedFocus) else Modifier)
                    .keepsFocus()
                    .focusShape(Corners.full)
                    .background(if (isSelected) scheme.onSurface else Color.Transparent, Corners.full)
                    .selectable(isSelected, role = Role.RadioButton) { onSelect(value) }
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .padding(horizontal = padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isSelected) scheme.surface else scheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

/** The poster or cover, or what stands for its kind when the title is gone. */
@Composable
internal fun StatsPoster(
    id: MetadataId,
    kind: StatsKind?,
    exists: Boolean,
    width: Dp?,
    modifier: Modifier = Modifier,
) {
    val images = LocalImageProvider.current
    val isSquare = kind == StatsKind.MUSIC || kind == StatsKind.AUDIOBOOKS
    val shape = Modifier
        .then(if (width == null) Modifier.fillMaxWidth() else Modifier.width(width))
        .aspectRatio(if (isSquare) 1f else 2 / 3f)
        .clip(Corners.small)
    Box(modifier.then(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        Icon(kind.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (exists) {
            MediaImage(
                urls = remember(images, id) { listOf(images.url("poster", id, if (width == null || width > 80.dp) 300 else 120)) },
                title = "",
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

/** Fills the rest of the row next to the first of two cards. */
@Composable
internal fun CardRow(
    first: @Composable ((Modifier) -> Unit)?,
    second: @Composable ((Modifier) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val cards = listOfNotNull(first, second)
    if (cards.isEmpty()) return
    if (hasTwoColumns && cards.size > 1) {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            cards.forEach { card -> card(Modifier.weight(1f)) }
        }
    } else {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.s)) {
            cards.forEach { card -> card(Modifier) }
        }
    }
}
