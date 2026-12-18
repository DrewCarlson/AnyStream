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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.asFriendlyString
import anystream.presentation.media.EpisodeDownloadModel
import anystream.presentation.media.EpisodeModel
import anystream.presentation.media.toDateString
import anystream.ui.components.WatchedProgress
import anystream.ui.components.scrimColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusInside
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import coil3.compose.AsyncImage

/** Opens the episode, the button on its image plays it right away. */
@Composable
internal fun EpisodeRow(
    item: EpisodeModel,
    isWide: Boolean,
    onClick: () -> Unit,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onWatchedChange: ((isWatched: Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val episode = item.episode
    // Without a file there is nothing to watch, but an old mark can be removed.
    val onToggleWatched = onWatchedChange?.takeIf { item.mediaLinkId != null || item.isWatched }
    Column(
        modifier = modifier
            .keepsFocus()
            .focusInside()
            .playsWithKey(item.mediaLinkId?.let { { onPlayClick(it) } })
            .clickable(onClickLabel = "Open details", onClick = onClick)
            .padding(start = screenMargin, top = Space.xxs, end = screenEndMargin, bottom = Space.xxs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(if (isWide) Space.l else Space.s)) {
            EpisodeImage(
                item = item,
                onPlayClick = onPlayClick,
                modifier = Modifier.width(if (isWide) 240.dp else 128.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Space.xxs),
            ) {
                Text(
                    text = "${episode.number}. ${episode.name}",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val facts = remember(item, onToggleWatched == null) { item.facts(showWatched = onToggleWatched == null) }
                if (facts.isNotEmpty()) {
                    Text(
                        text = facts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryTextColor,
                    )
                }
                item.download?.let { DownloadLabel(it) }
                if (isWide) EpisodeOverview(episode, maxLines = 3)
            }
            if (onToggleWatched != null) {
                IconToggleButton(checked = item.isWatched, onCheckedChange = onToggleWatched) {
                    Icon(
                        imageVector = if (item.isWatched) Icons.Rounded.CheckCircle else Icons.Outlined.CheckCircle,
                        contentDescription = "Episode ${episode.number} watched",
                        tint = if (item.isWatched) MaterialTheme.colorScheme.onSurface else SecondaryTextColor,
                    )
                }
            }
        }
        if (!isWide) EpisodeOverview(episode, maxLines = 2)
    }
}

@Composable
private fun DownloadLabel(download: EpisodeDownloadModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xxs), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = if (download.isComplete) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
            contentDescription = null,
            tint = SecondaryTextColor,
            modifier = Modifier.size(16.dp),
        )
        Text(download.label, style = MaterialTheme.typography.bodySmall, color = SecondaryTextColor)
    }
}

@Composable
private fun EpisodeOverview(
    episode: Episode,
    maxLines: Int,
) {
    if (episode.overview.isBlank()) return
    Text(
        text = episode.overview,
        style = MaterialTheme.typography.bodySmall,
        color = SecondaryTextColor,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun EpisodeModel.facts(showWatched: Boolean): List<String> {
    val runtime = runtime
    val progress = progress
    val time = if (runtime != null && progress != null) {
        (runtime * (1.0 - progress)).asFriendlyString().takeIf(String::isNotEmpty)?.let { "$it left" }
    } else {
        runtime?.asFriendlyString()
    }
    return listOfNotNull(
        time,
        episode.airDate?.toDateString(),
        "Watched".takeIf { showWatched && isWatched },
        "Not in your library".takeIf { mediaLinkId == null },
    ).filter(String::isNotBlank)
}

@Composable
private fun EpisodeImage(
    item: EpisodeModel,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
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
        item.mediaLinkId?.let { mediaLinkId ->
            IconButton(
                onClick = { onPlayClick(mediaLinkId) },
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = scrimColor,
                    contentColor = Color.White,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "Play episode ${item.episode.number}: ${item.episode.name}",
                )
            }
        }
        item.progress?.let { WatchedProgress(it, Modifier.align(Alignment.BottomCenter)) }
    }
}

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
