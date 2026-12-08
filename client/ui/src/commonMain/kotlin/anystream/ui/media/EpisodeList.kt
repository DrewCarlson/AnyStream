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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.*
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
import anystream.presentation.media.EpisodeModel
import anystream.presentation.media.toDateString
import anystream.ui.components.WatchedProgress
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_play
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusInside
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import coil3.compose.AsyncImage
import org.jetbrains.compose.resources.painterResource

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
            .padding(start = 16.dp, top = 6.dp, end = screenEndMargin, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(if (isWide) 20.dp else 12.dp)) {
            EpisodeImage(
                item = item,
                onPlayClick = onPlayClick,
                modifier = Modifier.width(if (isWide) 240.dp else 128.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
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
                        text = facts.joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryTextColor,
                    )
                }
                if (isWide) EpisodeOverview(episode, maxLines = 4)
            }
            if (onToggleWatched != null) {
                IconToggleButton(checked = item.isWatched, onCheckedChange = onToggleWatched) {
                    Icon(
                        imageVector = if (item.isWatched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                        contentDescription = "Episode ${episode.number} watched",
                        tint = if (item.isWatched) Color.White else Color(0x80FFFFFF),
                    )
                }
            }
        }
        if (!isWide) EpisodeOverview(episode, maxLines = 2)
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
            .clip(RoundedCornerShape(6.dp))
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
                    containerColor = Color(0x99000000),
                    contentColor = Color.White,
                ),
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_play),
                    contentDescription = "Play episode ${item.episode.number}: ${item.episode.name}",
                    modifier = Modifier.size(20.dp),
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
        modifier = modifier.padding(start = 16.dp, end = screenEndMargin),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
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
        shape = RoundedCornerShape(6.dp),
        color = CardColor,
        modifier = modifier.keepsFocus(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = SecondaryTextColor,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "S${episode.seasonNumber} E${episode.number} • ${episode.name}",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = textAlign,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
