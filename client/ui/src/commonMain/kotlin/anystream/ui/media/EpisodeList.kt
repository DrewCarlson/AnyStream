/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.key
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TvSeason
import anystream.models.UserMediaState
import anystream.models.asFriendlyString
import anystream.models.label
import anystream.presentation.media.EpisodeModel
import anystream.presentation.media.SeasonEpisodesModel
import anystream.presentation.media.description
import anystream.presentation.media.timeLabel
import anystream.presentation.media.toDateString
import anystream.ui.components.ActionMenu
import anystream.ui.components.BottomSheet
import anystream.ui.components.MENU_LABEL
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MenuRow
import anystream.ui.components.SheetTitle
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.components.SkeletonText
import anystream.ui.components.WatchedProgress
import anystream.ui.components.opensMenu
import anystream.ui.components.scrimColor
import anystream.ui.policies.EpisodeGroupLine
import anystream.ui.server.WarningColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.WindowSize
import anystream.ui.util.focusHighlight
import anystream.ui.util.focusInside
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize
import coil3.compose.AsyncImage

/** What can be done with the episodes of a list. */
@Immutable
internal class EpisodeActions(
    val onOpen: (MetadataId) -> Unit,
    val onPlay: (MediaLinkId) -> Unit,
    /** Null when the server can't. */
    val onSetWatched: ((mediaId: MetadataId, isWatched: Boolean) -> Unit)?,
)

/** Opens the episode, the button on its picture plays it right away. The rest is in a menu, like for the cards of other titles. */
@Composable
internal fun EpisodeRow(
    item: EpisodeModel,
    isWide: Boolean,
    actions: EpisodeActions,
    modifier: Modifier = Modifier,
    groups: List<EpisodeGroupLine> = emptyList(),
) {
    val episode = item.episode
    var isMenuOpen by remember { mutableStateOf(false) }
    val onMenu = remember { { isMenuOpen = true } }
    Row(
        modifier = modifier
            .keepsFocus()
            .focusInside()
            .pressable(
                item = item,
                actions = actions,
                onClickLabel = "Open details",
                onClick = { actions.onOpen(episode.id) },
                onMenu = onMenu,
            ).padding(start = screenMargin, top = Space.xxs, end = screenEndMargin, bottom = Space.xxs)
            .alpha(if (item.mediaLinkId == null) MISSING_ALPHA else 1f),
        horizontalArrangement = Arrangement.spacedBy(if (isWide) Space.m else Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EpisodeImage(item, Modifier.width(if (isWide) 200.dp else 128.dp)) {
            item.mediaLinkId?.let { mediaLinkId ->
                IconButton(
                    onClick = { actions.onPlay(mediaLinkId) },
                    colors = IconButtonDefaults.iconButtonColors(containerColor = scrimColor, contentColor = Color.White),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Play episode ${episode.number}: ${episode.name}")
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            EpisodeFacts(item, maxLines = 2)
            groups.forEach { GroupText(it) }
            if (episode.overview.isNotBlank()) {
                Text(
                    text = episode.overview,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (isMenuOpen) EpisodeMenu(item, actions, onDismiss = { isMenuOpen = false })
}

/** For TVs, where one press plays the episode and a list would be too long for a remote control. */
@Composable
internal fun EpisodeCard(
    item: EpisodeModel,
    actions: EpisodeActions,
    modifier: Modifier = Modifier,
    groups: List<EpisodeGroupLine> = emptyList(),
) {
    var isMenuOpen by remember { mutableStateOf(false) }
    val onMenu = remember { { isMenuOpen = true } }
    val mediaLinkId = item.mediaLinkId
    val description = remember(item, groups) {
        (listOfNotNull(item.title, item.facts().ifEmpty { null }, item.download?.label) + groups.map { it.text }).joinToString()
    }
    Column(
        modifier = modifier.width(windowSize.stillWidth).alpha(if (mediaLinkId == null) MISSING_ALPHA else 1f),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        EpisodeImage(
            item = item,
            modifier = Modifier
                .fillMaxWidth()
                .focusHighlight()
                .pressable(
                    item = item,
                    actions = actions,
                    onClickLabel = if (mediaLinkId == null) "Open details" else "Play",
                    onClick = { if (mediaLinkId == null) actions.onOpen(item.episode.id) else actions.onPlay(mediaLinkId) },
                    onMenu = onMenu,
                ).semantics { contentDescription = description },
        )
        Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            EpisodeFacts(item)
            groups.forEach { GroupText(it) }
        }
    }
    if (isMenuOpen) EpisodeMenu(item, actions, onDismiss = { isMenuOpen = false })
}

/** Episodes without a file are only listed. */
private const val MISSING_ALPHA = 0.5f

private val EpisodeModel.title: String get() = "${episode.number}. ${episode.name}"

/** A long press, a right click and the menu key open the menu. */
@Composable
private fun Modifier.pressable(
    item: EpisodeModel,
    actions: EpisodeActions,
    onClickLabel: String,
    onClick: () -> Unit,
    onMenu: () -> Unit,
): Modifier =
    this
        .playsWithKey(item.mediaLinkId?.let { { actions.onPlay(it) } })
        .opensMenu(onMenu)
        .focusShape(Corners.small)
        .combinedClickable(
            interactionSource = null,
            indication = ripple(focusRingShape = Corners.small),
            onClickLabel = onClickLabel,
            role = Role.Button,
            onLongClickLabel = MENU_LABEL,
            onLongClick = onMenu,
            onClick = onClick,
        ).semantics { if (item.isWatched) stateDescription = "Watched" }

@Composable
private fun EpisodeMenu(
    item: EpisodeModel,
    actions: EpisodeActions,
    onDismiss: () -> Unit,
) {
    val id = item.episode.id
    val mediaLinkId = item.mediaLinkId
    // Without a file there is nothing to watch, but an old mark can be removed.
    val marks = actions.onSetWatched
        ?.let { onSet -> watchedMarks(mediaLinkId != null && item.canMarkWatched, item.canMarkUnwatched) { onSet(id, it) } }
        .orEmpty()

    @Composable
    fun Action(
        label: String,
        icon: ImageVector?,
        isFirst: Boolean,
        onClick: () -> Unit,
    ) = MenuRow(
        label = label,
        icon = icon,
        onClick = {
            onDismiss()
            onClick()
        },
        modifier = Modifier.takesFocus(isFirst),
    )
    BottomSheet(onDismiss) {
        SheetTitle(item.title)
        if (mediaLinkId != null) {
            Action(if (item.progress == null) "Play" else "Resume", Icons.Rounded.PlayArrow, isFirst = true) { actions.onPlay(mediaLinkId) }
        }
        marks.forEachIndexed { index, mark ->
            Action(mark.label, mark.icon, isFirst = mediaLinkId == null && index == 0, mark.onClick)
        }
        Action("Open details", Icons.AutoMirrored.Rounded.ArrowForward, isFirst = mediaLinkId == null && marks.isEmpty()) {
            actions.onOpen(id)
        }
    }
}

@Composable
private fun GroupText(line: EpisodeGroupLine) {
    Text(
        text = line.text,
        style = MaterialTheme.typography.bodySmall,
        color = if (line.isPending) WarningColor else SecondaryTextColor,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** How long it is and whether it is on this device. */
@Composable
private fun EpisodeFacts(
    item: EpisodeModel,
    maxLines: Int = 1,
) {
    val facts = remember(item) { item.facts() }
    val download = item.download
    if (facts.isEmpty() && download == null) return
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xxs), verticalAlignment = Alignment.CenterVertically) {
        if (download != null) {
            Icon(
                imageVector = if (download.isComplete) Icons.Rounded.DownloadDone else Icons.Rounded.Downloading,
                contentDescription = download.label,
                tint = SecondaryTextColor,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = facts,
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryTextColor,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun EpisodeModel.facts(): String {
    val runtime = runtime
    val progress = progress
    val time = if (runtime != null && progress != null) {
        (runtime * (1.0 - progress)).asFriendlyString().takeIf(String::isNotEmpty)?.let { "$it left" }
    } else {
        runtime?.asFriendlyString()
    }
    if (mediaLinkId != null) return time.orEmpty()
    // The end is cut when there is no room for it.
    return listOfNotNull(status ?: "Not in your library", episode.airDate?.toDateString()).joinToString(" · ")
}

@Composable
private fun EpisodeImage(
    item: EpisodeModel,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit = {},
) {
    Box(
        modifier = modifier
            .aspectRatio(16f / 9f)
            .clip(Corners.small)
            .background(CardColor),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = LocalImageProvider.current.url("poster", item.episode.id, 480),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        content()
        if (item.isWatched) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(scrimColor, CircleShape)
                    .padding(Space.xxs)
                    .size(12.dp),
            )
        }
        item.progress?.let { WatchedProgress(it, Modifier.align(Alignment.BottomCenter).clearAndSetSemantics {}) }
    }
}

/** The name of the season, whose menu has the others and leads to its page. */
@Composable
internal fun SeasonHeader(
    model: SeasonEpisodesModel,
    seasons: List<TvSeason>,
    userStates: Map<MetadataId, UserMediaState>,
    onWatchedChange: ((mediaId: MetadataId, isWatched: Boolean) -> Unit)?,
    onOpen: (seasonId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(start = screenMargin - Space.xs, end = screenEndMargin),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { SeasonPicker(model, seasons, userStates, onWatchedChange, onOpen) }
        val episodes = model.episodes.orEmpty()
        if (episodes.isNotEmpty()) {
            Text(
                text = if (windowSize == WindowSize.COMPACT) countLabel(episodes) else episodesLabel(episodes),
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryTextColor,
                maxLines = 1,
            )
        }
    }
}

private fun countLabel(episodes: List<EpisodeModel>): String = if (episodes.size == 1) "1 episode" else "${episodes.size} episodes"

/** Also how long they take. */
internal fun episodesLabel(episodes: List<EpisodeModel>): String =
    listOfNotNull(countLabel(episodes), episodes.timeLabel).joinToString(" · ")

@Composable
private fun SeasonPicker(
    model: SeasonEpisodesModel,
    seasons: List<TvSeason>,
    userStates: Map<MetadataId, UserMediaState>,
    onWatchedChange: ((mediaId: MetadataId, isWatched: Boolean) -> Unit)?,
    onOpen: (seasonId: MetadataId) -> Unit,
) {
    val season = model.season
    val hasChoice = seasons.size > 1
    var isOpen by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .focusShape(Corners.small)
            .keepsFocus()
            .clickable(
                interactionSource = null,
                indication = ripple(focusRingShape = Corners.small),
                onClickLabel = if (hasChoice) "Choose a season" else MENU_LABEL,
                role = if (hasChoice) Role.DropdownList else Role.Button,
                onClick = { isOpen = true },
            ).heightIn(min = 48.dp)
            .padding(horizontal = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = season.label,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).semantics { heading() },
        )
        Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = SecondaryTextColor)
    }
    if (!isOpen) return
    val choices = if (!hasChoice) {
        emptyList()
    } else {
        seasons.map {
            MenuAction(it.label, isSelected = it.id == season.id, detail = userStates[it.id]?.description) { model.onSelect(it.id) }
        }
    }
    // A season without files can't be watched.
    val state = userStates[season.id]?.takeIf { it.unwatchedCount != null }
    val marks = if (state == null || onWatchedChange == null) {
        emptyList()
    } else {
        watchedMarks(state.canMarkWatched, state.canMarkUnwatched, name = "season") { onWatchedChange(season.id, it) }
    }
    val open = MenuAction("Open season", Icons.AutoMirrored.Rounded.ArrowForward) { onOpen(season.id) }
    ActionMenu(listOf(MenuGroup(choices), MenuGroup(marks + open)), onDismiss = { isOpen = false }, title = "Season")
}

/** The shape of the episodes while they are loading. */
@Composable
internal fun EpisodesSkeleton(
    isWide: Boolean,
    modifier: Modifier = Modifier,
) {
    Skeleton(modifier) {
        Column(Modifier.padding(horizontal = screenMargin, vertical = Space.xs), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            repeat(SKELETON_EPISODES) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
                    SkeletonBox(Modifier.width(if (isWide) 200.dp else 128.dp).aspectRatio(16f / 9f))
                    SkeletonText(Modifier.weight(1f), lines = 2)
                }
            }
        }
    }
}

private const val SKELETON_EPISODES = 3

@Composable
internal fun EpisodeNeighbors(
    previous: Episode?,
    next: Episode?,
    onEpisodeClick: (Episode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(start = screenMargin, end = screenEndMargin),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        NeighborCard("Previous episode", previous, TextAlign.Start, onEpisodeClick, Modifier.weight(1f))
        NeighborCard("Next episode", next, TextAlign.End, onEpisodeClick, Modifier.weight(1f))
    }
}

@Composable
private fun NeighborCard(
    label: String,
    episode: Episode?,
    textAlign: TextAlign,
    onEpisodeClick: (Episode) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (episode == null) {
        Spacer(modifier)
        return
    }
    Surface(
        onClick = { onEpisodeClick(episode) },
        shape = Corners.medium,
        color = CardColor,
        modifier = modifier.keepsFocus(),
    ) {
        Column(Modifier.padding(Space.s)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = SecondaryTextColor,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "S${episode.seasonNumber} E${episode.number} · ${episode.name}",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
