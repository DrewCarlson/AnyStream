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
package anystream.ui.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Troubleshoot
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.presentation.newepisodes.toBadge
import anystream.presentation.server.ActivityModel
import anystream.presentation.server.AttentionItem
import anystream.presentation.server.FilesModel
import anystream.presentation.server.HealthModel
import anystream.presentation.server.OptimizedModel
import anystream.presentation.server.OverviewModel
import anystream.presentation.server.OverviewPageModel
import anystream.presentation.server.OverviewText
import anystream.presentation.server.PlayingText
import anystream.presentation.server.ProblemsModel
import anystream.presentation.server.StorageModel
import anystream.routing.OverviewPage
import anystream.ui.components.ScreenHeader
import anystream.ui.settings.ICON_LINE
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.SettingsGroup
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.WindowSize
import anystream.ui.util.bottomInset
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsVertically
import anystream.ui.util.windowSize

private val MAX_WIDTH = 1160.dp

/** From this width on, what needs attention is side by side. */
private val SIDE_BY_SIDE_WIDTH = 540.dp
private val ATTENTION_HEIGHT = 48.dp

/** What the server does right now, and the way to everything else about it. */
@Composable
internal fun OverviewScreen(
    model: OverviewModel,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val hasAttention = model.attention.isNotEmpty()
    val hasCards = !model.playing?.sessions.isNullOrEmpty()
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = OverviewText.TITLE, onBackClick = onBackClick, modifier = Modifier.overviewWidth(), margin = Space.m)
        val scroll = rememberScrollState()
        Column(
            Modifier
                .fillMaxSize()
                .fadesAtEnds(scroll)
                .scrollsVertically(scroll)
                .overviewWidth()
                .bottomInset()
                .padding(bottom = Space.l),
        ) {
            if (hasAttention) AttentionCard(model.attention, model.onPageClicked)
            model.playing?.let { NowPlayingCards(it, PlayingText.TITLE, PlayingText.NOTHING, isFirst = hasCards && !hasAttention) }
            model.activity?.let {
                ActivityCard(
                    model = it,
                    onClick = { model.onPageClicked(OverviewPage.ACTIVITY) },
                    onTaskClick = { task -> model.onTaskClicked(task.id) },
                    isFirst = !hasCards && !hasAttention,
                )
            }
            if (model.pages.isNotEmpty()) {
                val isCompact = windowSize == WindowSize.COMPACT
                SettingsGroup(title = null, modifier = Modifier.padding(top = Space.xs), lineStart = ICON_LINE) {
                    model.pages.forEachIndexed { index, row ->
                        NavigationRow(
                            label = row.page.title,
                            onClick = { model.onPageClicked(row.page) },
                            icon = row.page.icon,
                            description = row.text.takeIf { isCompact },
                            value = row.text.takeUnless { isCompact },
                            badge = row.badge.toBadge(),
                            isDescriptionLoading = row.isLoading && isCompact,
                            isFirst = index == 0 && !hasAttention && !hasCards && model.activity == null,
                        )
                    }
                }
            }
        }
    }
}

/** One of the pages below the overview. */
@Composable
internal fun OverviewPageScreen(
    model: OverviewPageModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (model) {
        is ActivityModel -> ActivityPage(model, onBackClick, modifier)
        is FilesModel -> FilesPage(model, onBackClick, modifier)
        is StorageModel -> ServerPageBox(model.feedback, modifier) { StorageList(model, onMediaClick, onBackClick) }
        is OptimizedModel -> OptimizedPage(model, onBackClick, modifier)
        is ProblemsModel -> ServerPageBox(model.feedback, modifier) { ProblemList(model, onMediaClick, onBackClick) }
        is HealthModel -> HealthPage(model, onBackClick, modifier)
    }
}

/** Wide enough for four cards next to each other. */
private fun Modifier.overviewWidth(): Modifier =
    fillMaxWidth()
        .wrapContentWidth()
        .widthIn(max = MAX_WIDTH)
        .fillMaxWidth()

private val OverviewPage.icon: ImageVector
    get() = when (this) {
        OverviewPage.ACTIVITY -> Icons.Rounded.MonitorHeart
        OverviewPage.FILES -> Icons.Rounded.Folder
        OverviewPage.STORAGE -> Icons.Rounded.Storage
        OverviewPage.OPTIMIZED -> Icons.Rounded.HighQuality
        OverviewPage.PROBLEMS -> Icons.Rounded.Flag
        OverviewPage.HEALTH -> Icons.Rounded.Troubleshoot
    }

@Composable
private fun AttentionCard(
    items: List<AttentionItem>,
    onClick: (OverviewPage) -> Unit,
) {
    CardBox(Modifier.padding(horizontal = Space.m).padding(top = Space.xs)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val row = @Composable { index: Int, item: AttentionItem, modifier: Modifier ->
                key(item.page) { AttentionRow(item, onClick = { onClick(item.page) }, isFirst = index == 0, modifier = modifier) }
            }
            if (maxWidth >= SIDE_BY_SIDE_WIDTH) {
                Row { items.forEachIndexed { index, item -> row(index, item, Modifier.weight(1f)) } }
            } else {
                Column { items.forEachIndexed { index, item -> row(index, item, Modifier) } }
            }
        }
    }
}

@Composable
private fun AttentionRow(
    item: AttentionItem,
    onClick: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .keepsFocus(isFirst)
            .focusShape(Corners.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .fillMaxWidth()
            .heightIn(min = ATTENTION_HEIGHT)
            .padding(horizontal = Space.m, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = WarningColor)
        Text(item.text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
