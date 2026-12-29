/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.CalendarKind
import anystream.models.api.StatsKind
import anystream.presentation.calendar.CalendarItem
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.CalendarState
import anystream.presentation.calendar.toNextRelease
import anystream.presentation.newepisodes.NewEpisodesNotice
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.newepisodes.toNotices
import anystream.ui.components.MediaImage
import anystream.ui.components.RoundIconButton
import anystream.ui.components.SectionHeader
import anystream.ui.server.DoneColor
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.statistics.color
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

internal const val LOADING_FAILED = "Couldn't load the calendar."

/** The colors of the statistics. */
internal val CalendarKind.color: Color
    get() = when (this) {
        CalendarKind.MOVIE -> StatsKind.MOVIES.color
        CalendarKind.EPISODE -> StatsKind.SHOWS.color
    }

/** A small mark for the kind of a release. */
@Composable
internal fun KindDot(
    kind: CalendarKind,
    modifier: Modifier = Modifier,
) = Spacer(modifier.size(6.dp).background(kind.color, Corners.full))

/** Nothing for what isn't out yet, that is clear from its day. */
internal val CalendarItem.shownStatus: String? get() = status.takeUnless { it == CalendarState.UPCOMING.label }

/** A release in the list of a day. */
@Composable
internal fun CalendarRow(
    item: CalendarItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .keepsFocus(isFirst)
            .focusShape(Corners.small)
            .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick)
            .padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowPoster(item.posterId)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
                KindDot(item.kind)
                Text(
                    text = item.details,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ItemStatus(item)
        }
        if (item.isNew) Text("New", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** For the start of a row in a list. */
@Composable
internal fun RowPoster(posterId: MetadataId) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    ItemPoster(posterId, Modifier.size(width = if (isTelevision) 56.dp else 48.dp, height = if (isTelevision) 84.dp else 72.dp))
}

@Composable
internal fun ItemPoster(
    posterId: MetadataId,
    modifier: Modifier = Modifier,
    title: String = "",
) {
    val images = LocalImageProvider.current
    MediaImage(remember(images, posterId) { listOf(images.url("poster", posterId, 300)) }, title, modifier.clip(Corners.small))
}

@Composable
private fun ItemStatus(item: CalendarItem) {
    val status = item.shownStatus
    val tag = item.tag
    if (status == null && tag == null) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xxs),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (tag != null) {
            Text(
                text = tag,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, Corners.full)
                    .padding(horizontal = Space.xs, vertical = 2.dp),
            )
        }
        if (status != null) StatusText(item.state, status)
    }
}

@Composable
internal fun StatusText(
    state: CalendarState,
    text: String,
) {
    val scheme = MaterialTheme.colorScheme
    val (icon, color) = when (state) {
        CalendarState.AVAILABLE -> Icons.Rounded.CheckCircle to DoneColor
        CalendarState.DOWNLOADING -> Icons.Rounded.Downloading to scheme.onSurfaceVariant
        CalendarState.MISSING -> Icons.Rounded.ErrorOutline to scheme.error
        CalendarState.MONITORED, CalendarState.UPCOMING, CalendarState.NOT_AVAILABLE -> null to scheme.onSurfaceVariant
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xxs), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (state == CalendarState.MISSING) scheme.error else scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The month or week with the buttons to the ones beside it. */
@Composable
internal fun PeriodBar(
    label: String,
    name: String,
    model: CalendarScreenModel,
    onMove: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
        )
        if (model.selected != model.today) {
            TextButton(onClick = model.onToday, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Today", color = MaterialTheme.colorScheme.onSurface)
            }
        }
        RoundIconButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Previous $name", { onMove(-1) }, isFilled = false)
        RoundIconButton(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Next $name", { onMove(1) }, isFilled = false)
    }
}

/** What there is instead of releases: a way to the next ones, or to try again. */
@Composable
internal fun CalendarMessage(
    model: CalendarScreenModel,
    text: String,
    nextDate: LocalDate?,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    if (model.monthState.hasFailed) {
        RetryMessage(LOADING_FAILED, model.onRetry, modifier, isFirst)
        return
    }
    Column(modifier) {
        SettingsMessage(text)
        FlowRow(Modifier.padding(horizontal = Space.xxs)) {
            nextDate?.toNextRelease(model.today)?.let { label ->
                TextButton(onClick = { model.onSelect(nextDate) }, modifier = Modifier.keepsFocus(isFirst)) { Text(label) }
            }
            if (model.isFiltered) TextButton(onClick = model::clearFilter) { Text("Clear filters") }
        }
    }
}

/** What has arrived since the user looked, above the calendar. There is no space for it without anything. */
@Composable
internal fun NewEpisodesRow(
    model: NewEpisodesScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    val notices = model.newShows()
    if (notices.isEmpty()) return
    Column(modifier.fillMaxWidth().padding(bottom = Space.s)) {
        SectionHeader("New episodes")
        LazyRow(
            modifier = Modifier.keepsFocusInside(),
            contentPadding = PaddingValues(start = screenMargin, end = screenEndMargin),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            itemsIndexed(notices, key = { _, notice -> notice.showId.value }) { index, notice ->
                NewShowTile(notice, onClick = { onMediaClick(notice.opens) }, isFirst = isFirst && index == 0)
            }
        }
    }
}

@Composable
internal fun NewEpisodesScreenModel.newShows(): List<NewEpisodesNotice> =
    remember(episodes) { episodes.orEmpty().toNotices(since = Instant.DISTANT_PAST) }

@Composable
private fun NewShowTile(
    notice: NewEpisodesNotice,
    onClick: () -> Unit,
    isFirst: Boolean,
) {
    Row(
        modifier = Modifier
            .width(248.dp)
            .keepsFocus(isFirst)
            .focusShape(Corners.medium)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick)
            .padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ItemPoster(notice.showId, Modifier.size(width = 40.dp, height = 60.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(notice.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = notice.text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
