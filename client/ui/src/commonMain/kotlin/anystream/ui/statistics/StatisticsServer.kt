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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.HistoryToggleOff
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.StatsLibrary
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsPerson
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsUnwatchedTitle
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsFilter
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.about
import anystream.presentation.statistics.detailsSinceText
import anystream.presentation.statistics.deviceBars
import anystream.presentation.statistics.hasDetails
import anystream.presentation.statistics.methodBars
import anystream.presentation.statistics.networkBars
import anystream.presentation.statistics.neverWatchedText
import anystream.presentation.statistics.ofShares
import anystream.presentation.statistics.peakChart
import anystream.presentation.statistics.peakTable
import anystream.presentation.statistics.peakText
import anystream.presentation.statistics.playedShare
import anystream.presentation.statistics.playedText
import anystream.presentation.statistics.reasonBars
import anystream.presentation.statistics.table
import anystream.presentation.statistics.text
import anystream.presentation.statistics.toPercent
import anystream.presentation.statistics.toShortDayText
import anystream.presentation.statistics.toStorage
import anystream.presentation.statistics.toText
import anystream.presentation.statistics.value
import anystream.ui.components.Avatar
import anystream.ui.components.EmptyState
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsWithKeys
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

private fun Instant.toDate(): LocalDate = toLocalDateTime(TimeZoneContext.System.currentTimeZone()).date

/** Everyone on the server, also those who have never watched anything. */
internal fun LazyListScope.peopleItems(
    model: StatsPageModel,
    content: StatsContent.People,
) {
    val people = content.people.people
    val measure = content.place.filter.measure
    val most = people.maxOfOrNull { it.amount.value(measure) } ?: 0.0
    card(model, "people") {
        StatsCard("People", table = { content.people.table(measure) }) {
            people.forEach { person ->
                PersonRow(
                    person = person,
                    share = if (most > 0) (person.amount.value(measure) / most).toFloat() else 0f,
                    measure = measure,
                    today = model.today,
                    onClick = { model.onAction(StatsAction.OpenUser(person.user)) },
                )
            }
        }
    }
}

@Composable
private fun PersonRow(
    person: StatsPerson,
    share: Float,
    measure: StatsMeasure,
    today: LocalDate,
    onClick: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val lastPlayed = person.lastPlayedAt?.toDate()?.toShortDayText(today) ?: "Never"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(person.user, 40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                Text(
                    text = person.user.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(person.amount.text(measure), style = MaterialTheme.typography.bodyMedium)
            }
            Bar(share, StatsColors.shows)
            Text(
                text = listOfNotNull(person.device?.let { "Mostly $it" }, "Last played: $lastPlayed").joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hasTwoColumns && person.months.any { it.isPositive() }) Spark(person.months, Modifier.width(120.dp).height(28.dp))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = muted)
    }
}

internal fun LazyListScope.playbackItems(
    model: StatsPageModel,
    content: StatsContent.Playback,
) {
    val playback = content.playback
    val filter = content.place.filter
    if (playback.total.plays == 0) {
        nothingItem(model)
        return
    }
    val since = model.options?.detailsSince
    val isPartly = since != null && (filter.range.days(model.today)?.start ?: model.options?.first ?: since) < since
    if (playback.hasDetails && isPartly) {
        model.options?.detailsSinceText(isPartly = true, hasPeak = filter.userId == null)?.let { text ->
            card(model, "note") { Hint(text) }
        }
    }
    // One person can't tell much about how many streams the server has at once.
    if (filter.userId == null && playback.peak > 0) card(model, "peak") { PeakCard(model, content) }
    if (!playback.hasDetails) {
        item(key = "not recorded") {
            EmptyState(
                message = listOfNotNull("${StatsText.NOT_RECORDED}.", model.options?.detailsSinceText(isPartly = false)).joinToString(" "),
                icon = Icons.Rounded.HistoryToggleOff,
                actionLabel = StatsText.SHOW_SINCE_THEN,
                onAction = since?.let { { model.onAction(StatsAction.SetRange(StatsRange.of(it, model.today))) } },
            )
        }
        return
    }
    val hasReasons = playback.reasons.any { it.reason != null }
    card(model, "methods") {
        CardRow(
            first = { MethodCard(playback, filter, model.onAction, it) },
            second = if (hasReasons) ({ ReasonCard(playback, filter, model.onAction, it) }) else null,
        )
    }
    card(model, "devices") {
        val bars = remember(playback, filter.measure) { playback.deviceBars(filter.measure) }
        if (bars.isNotEmpty()) {
            StatsCard(StatsText.DEVICES, table = { bars.table("Device", filter.measure) }) {
                BarList(
                    rows = bars,
                    onOpen = { model.onAction(StatsAction.OpenHistory(filter.copy(device = it))) },
                    leading = {
                        Icon(Icons.Rounded.Devices, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                )
            }
        }
    }
}

@Composable
private fun PeakCard(
    model: StatsPageModel,
    content: StatsContent.Playback,
) {
    val playback = content.playback
    val isCompact = hasCompactCharts
    val chart = remember(playback, isCompact) { playback.peakChart(isCompact, model.today, content.place.filter.range) }
    StatsCard(StatsText.AT_THE_SAME_TIME, table = { chart.peakTable() }) {
        playback.peakText()?.let { Hint(it, Modifier.padding(bottom = Space.xs)) }
        if (chart.columns.size > 1) {
            ColumnsView(
                name = StatsText.AT_THE_SAME_TIME,
                chart = chart,
                today = model.today,
                onOpen = { model.onAction(StatsAction.OpenRange(it)) },
                onSelect = { model.onAction(StatsAction.OpenRange(it)) },
                height = 120.dp,
            )
        }
    }
}

/** One bar with all methods, below it their names and shares. */
@Composable
private fun MethodCard(
    playback: StatsPlayback,
    filter: StatsFilter,
    onAction: (StatsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bars = remember(playback, filter.measure) { playback.methodBars(filter.measure) }
    StatsCard(StatsText.HOW_IT_WAS_PLAYED, modifier, table = { bars.table("Method", filter.measure.ofShares) }) {
        Row(Modifier.fillMaxWidth().padding(vertical = Space.xs).height(16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            bars.filter { it.share > 0 }.forEach { bar ->
                Box(
                    Modifier
                        .weight(bar.share.toFloat().coerceAtLeast(0.01f))
                        .height(16.dp)
                        .background(bar.key.color, RoundedCornerShape(3.dp)),
                )
            }
        }
        bars.forEach { bar ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .keepsFocus()
                    .focusShape(Corners.small)
                    .clickable(role = Role.Button) { onAction(StatsAction.OpenHistory(filter.copy(method = bar.key))) }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = Space.xxs),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(12.dp).background(bar.key.color, RoundedCornerShape(3.dp)))
                Text(bar.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Text(bar.value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(bar.share.toPercent(), style = MaterialTheme.typography.titleSmall)
            }
        }
        NetworkTiles(playback, filter, onAction)
    }
}

@Composable
private fun NetworkTiles(
    playback: StatsPlayback,
    filter: StatsFilter,
    onAction: (StatsAction) -> Unit,
) {
    val bars = remember(playback, filter.measure) { playback.networkBars(filter.measure) }
    if (bars.isEmpty()) return
    Row(Modifier.padding(top = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        bars.forEach { bar ->
            Row(
                modifier = Modifier
                    .weight(1f)
                    .keepsFocus()
                    .focusShape(Corners.small)
                    .clickable(role = Role.Button) { onAction(StatsAction.OpenHistory(filter.copy(isRemote = bar.key))) }
                    .heightIn(min = 56.dp)
                    .padding(Space.xs),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (bar.key) Icons.Rounded.Public else Icons.Rounded.Home,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column {
                    Text(bar.share.toPercent(), style = MaterialTheme.typography.titleMedium)
                    Text(bar.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun ReasonCard(
    playback: StatsPlayback,
    filter: StatsFilter,
    onAction: (StatsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bars = remember(playback, filter.measure) { playback.reasonBars(filter.measure) }
    StatsCard(StatsText.WHY_TRANSCODED, modifier, table = { bars.table("Reason", filter.measure) }) {
        BarList(bars, onOpen = { onAction(StatsAction.OpenHistory(filter.copy(reason = it))) }, color = StatsColors.method)
    }
}

internal fun LazyListScope.libraryItems(
    model: StatsPageModel,
    content: StatsContent.Library,
) {
    val filter = content.place.filter
    if (content.libraries.isNotEmpty()) {
        card(model, "libraries") {
            StatsCard(StatsText.LIBRARIES) {
                content.libraries.chunked(if (hasTwoColumns) 3 else 1).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        row.forEach { library ->
                            LibraryItem(
                                library = library,
                                measure = filter.measure,
                                onClick = {
                                    val limited = filter.copy(kind = null, libraryId = library.library.id)
                                    model.onAction(StatsAction.OpenTitles(limited))
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (hasTwoColumns) repeat(3 - row.size) { Box(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
    card(model, "never") {
        StatsCard(
            title = StatsText.NEVER_WATCHED,
            detail = if (content.neverWatchedCount > 0) neverWatchedText(content.neverWatchedCount, content.neverWatchedBytes) else null,
        ) {
            if (content.neverWatched.isEmpty()) {
                Hint(StatsText.ALL_WATCHED)
            } else {
                content.neverWatched.forEach { UnwatchedRow(it, model) }
            }
        }
    }
    moreItem(model, content.paging)
}

@Composable
private fun LibraryItem(
    library: StatsLibrary,
    measure: StatsMeasure,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = modifier
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(Space.xs),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(
                text = library.library.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(library.amount.text(measure), style = MaterialTheme.typography.bodySmall, color = muted)
        }
        Bar(library.playedShare, StatsColors.shows)
        Text(library.playedText, style = MaterialTheme.typography.bodySmall, color = muted)
    }
}

@Composable
private fun UnwatchedRow(
    unwatched: StatsUnwatchedTitle,
    model: StatsPageModel,
) {
    val title = unwatched.title
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val pressable = if (title.exists) {
        Modifier
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button) { model.onAction(StatsAction.LeaveToTitle(title.id)) }
    } else {
        Modifier.scrollsWithKeys().semantics(mergeDescendants = true) {}
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(pressable)
            .heightIn(min = 56.dp)
            .padding(horizontal = Space.xs, vertical = Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatsPoster(title.id, title.kind, title.exists, width = 32.dp)
        Column(Modifier.weight(1f)) {
            Text(title.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = "${title.about()} · Added ${unwatched.addedAt.toDate().toText()}",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(unwatched.sizeBytes.toStorage(), style = MaterialTheme.typography.bodyMedium)
    }
}
