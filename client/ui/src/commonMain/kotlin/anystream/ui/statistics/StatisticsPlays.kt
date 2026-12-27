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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.StatsPlay
import anystream.presentation.statistics.HistoryDay
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsHistory
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.byDay
import anystream.presentation.statistics.counted
import anystream.presentation.statistics.detail
import anystream.presentation.statistics.facts
import anystream.presentation.statistics.heading
import anystream.presentation.statistics.line
import anystream.presentation.statistics.timeText
import anystream.presentation.statistics.toAmount
import anystream.ui.components.DeleteDialog
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsVertically
import anystream.ui.util.takesFocus

/** Every entry, the newest is first. */
internal fun LazyListScope.historyItems(
    model: StatsPageModel,
    content: StatsContent.History,
) {
    val history = content.history
    if (history.plays.isEmpty()) {
        nothingItem(model)
        return
    }
    card(model, "count") { CountText("${history.total.plays.counted("play")} · ${history.total.time.toAmount()}") }
    history.byDay(model.today).forEach { day ->
        card(model, "day ${day.date}", contentType = "day") { DayHeading(day, model.onAction) }
        day.plays.forEach { play ->
            card(model, "play ${play.id}", contentType = "play") { PlayRow(play, model) }
        }
    }
    moreItem(model, history.paging)
}

@Composable
internal fun CountText(
    text: String,
    modifier: Modifier = Modifier,
) = Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Leads to the timeline of the day. */
@Composable
private fun DayHeading(
    day: HistoryDay,
    onAction: (StatsAction) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button) { onAction(StatsAction.OpenRange(StatsRange.Day(day.date))) }
            .heightIn(min = 48.dp)
            .padding(horizontal = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(day.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
        Text(day.total, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PlayList(
    plays: List<StatsPlay>,
    model: StatsPageModel,
) {
    Column { plays.forEach { PlayRow(it, model) } }
}

/** The history on the page of a title, which is already named there. */
@Composable
internal fun DaysOfTitle(
    history: StatsHistory,
    model: StatsPageModel,
) {
    Column {
        remember(history.plays, history.days, model.today) { history.byDay(model.today) }.forEach { day ->
            DayHeading(day, model.onAction)
            day.plays.forEach { PlayRow(it, model, isTitleShown = false) }
        }
    }
}

@Composable
internal fun PlayRow(
    play: StatsPlay,
    model: StatsPageModel,
    modifier: Modifier = Modifier,
    isTitleShown: Boolean = true,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button) { model.onAction(StatsAction.OpenPlay(play)) }
            .heightIn(min = 56.dp)
            .padding(horizontal = Space.xs, vertical = Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isTitleShown) StatsPoster(play.titleId, play.kind, play.exists, width = 32.dp)
        Column(Modifier.weight(1f)) {
            val line = play.line(model.isServer && model.person == null)
            val texts = if (isTitleShown) listOf(play.heading, line) else listOf(line.ifEmpty { play.heading })
            texts.filter(String::isNotEmpty).forEachIndexed { index, text ->
                val isFirst = index == 0
                Text(
                    text = text,
                    style = if (isFirst) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
                    color = if (isFirst) MaterialTheme.colorScheme.onSurface else muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(remember(play) { play.timeText() }, style = MaterialTheme.typography.bodyMedium)
            Text(play.played.toAmount(), style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

/** Everything about an entry. Only users themselves can remove it from their history. */
@Composable
internal fun PlayDialog(
    play: StatsPlay,
    model: StatsPageModel,
) {
    val onDismiss = { model.onAction(StatsAction.ClosePlay) }
    var isRemoving by rememberSaveable(play.id) { mutableStateOf(false) }
    if (isRemoving) {
        DeleteDialog(
            name = play.heading,
            text = "It doesn't count in your statistics anymore.",
            onDelete = { model.onAction(StatsAction.RemovePlay(play)) },
            onDismiss = onDismiss,
            verb = "Remove",
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.arrowKeys(),
        title = {
            Column {
                Text(play.heading)
                play.detail?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        text = {
            Column(Modifier.scrollsVertically(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                remember(play) { play.facts(model.isServer) }.forEach { fact ->
                    Row(
                        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                        horizontalArrangement = Arrangement.spacedBy(Space.m),
                    ) {
                        Text(fact.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.6f))
                        Text(
                            text = fact.value,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1.4f),
                        )
                    }
                }
                if (model.place.titleId != play.titleId) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            model.onAction(StatsAction.OpenTitle(play.titleId, withAllPlays = true))
                        },
                        modifier = Modifier.takesFocus(),
                    ) { Text(StatsText.ALL_PLAYS) }
                }
            }
        },
        dismissButton = if (model.isServer) {
            null
        } else {
            {
                TextButton(
                    onClick = { isRemoving = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(StatsText.REMOVE) }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.takesFocus(model.place.titleId == play.titleId)) { Text("Close") }
        },
    )
}
