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
package anystream.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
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
import anystream.models.MetadataId
import anystream.models.api.PersonalStats
import anystream.presentation.stats.StatsFact
import anystream.presentation.stats.StatsRow
import anystream.presentation.stats.StatsScreenModel
import anystream.presentation.stats.facts
import anystream.presentation.stats.sections
import anystream.presentation.stats.toSentence
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.SettingsHeading
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsWithKeys
import kotlin.time.Duration

@Composable
internal fun StatsScreen(
    model: StatsScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stats = model.stats
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = "Statistics", onBackClick = onBackClick, modifier = Modifier.listWidth())
        ChoiceRow(
            label = "Period",
            description = "Only you can see your statistics.",
            options = model.periods,
            selected = model.year,
            isEnabled = true,
            onSelect = model.onSelectYear,
            modifier = Modifier.listWidth(),
            isFirst = true,
        )
        when {
            stats == null && model.hasFailed -> {
                ErrorState("Couldn't load your statistics.", model.onRetry)
            }

            stats == null -> {
                StatusScreen()
            }

            stats.watched == Duration.ZERO -> {
                EmptyState("Nothing watched during this period.", Icons.Rounded.BarChart)
            }

            else -> {
                StatsList(model.year, stats, onMediaClick)
            }
        }
    }
}

@Composable
private fun StatsList(
    year: Int?,
    stats: PersonalStats,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val sections = remember(year, stats) { stats.sections(year) }
    val state = rememberLazyListState()
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
    ) {
        item(key = "watched") { WatchedTime(stats.watched) }
        items(stats.facts, key = { it.label }, contentType = { "fact" }) { FactRow(it) }
        sections.forEach { section ->
            item(key = section.title, contentType = "section") {
                SettingsHeading(section.title, Modifier.listWidth().padding(top = Space.m))
            }
            items(section.rows, contentType = { "row" }) { row ->
                SectionRow(row, onClick = row.metadataId?.let { { onMediaClick(it) } })
            }
        }
    }
}

@Composable
private fun WatchedTime(watched: Duration) {
    Column(
        Modifier
            .listWidth()
            .scrollsWithKeys()
            .semantics(mergeDescendants = true) {}
            .padding(Space.m),
    ) {
        Text("You watched", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(watched.toSentence(), style = MaterialTheme.typography.headlineMedium)
    }
}

@Composable
private fun FactRow(fact: StatsFact) {
    Row(
        modifier = Modifier
            .listWidth()
            .scrollsWithKeys()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Space.m, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(fact.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            text = "${fact.value} ${fact.detail}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionRow(
    row: StatsRow,
    /** Null for what has no page. */
    onClick: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .listWidth()
            .padding(horizontal = Space.xs)
            .then(
                if (onClick == null) {
                    Modifier.scrollsWithKeys().semantics(mergeDescendants = true) {}
                } else {
                    Modifier
                        .keepsFocus()
                        .focusShape(Corners.small)
                        .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick)
                },
            ).heightIn(min = 48.dp)
            .padding(Space.xs),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(
                text = row.label,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(row.value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        row.share?.let { ShareBar(it) }
    }
}

@Composable
private fun ShareBar(share: Float) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val shape = RoundedCornerShape(3.dp)
    Box(Modifier.fillMaxWidth().height(6.dp).background(color.copy(alpha = 0.15f), shape)) {
        Box(Modifier.fillMaxWidth(share).height(6.dp).background(color, shape))
    }
}
