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

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.CrewCredit
import anystream.models.MediaItem
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.StreamEncodingType
import anystream.models.asFriendlyString
import anystream.presentation.media.PlayModel
import anystream.ui.components.PosterCard
import anystream.ui.components.PosterCardWidth
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_play
import anystream.ui.generated.resources.tmdb_small
import anystream.ui.util.LocalImageProvider
import coil3.compose.AsyncImage
import org.jetbrains.compose.resources.painterResource

/** The backdrop with the poster, the title and the main button in front of it. */
@Composable
internal fun MediaHeader(
    mediaItem: MediaItem,
    play: PlayModel,
    isWide: Boolean,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Backdrop(
            metadataId = mediaItem.rootMetadataId ?: mediaItem.mediaId,
            modifier = Modifier.matchParentSize(),
        )
        Column(
            modifier = Modifier
                .contentWidth()
                .padding(WindowInsets.statusBars.asPaddingValues())
                .padding(top = if (isWide) 160.dp else 144.dp, start = 16.dp, end = 16.dp, bottom = if (isWide) 12.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (isWide) 24.dp else 16.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Poster(mediaItem, width = if (isWide) 200.dp else PosterCardWidth)
                Column(Modifier.weight(1f)) {
                    MediaMetadata(mediaItem, play, onMetadataClick)
                    if (isWide) {
                        MediaSummary(mediaItem)
                        PlayActions(play, onPlayClick, Modifier.padding(top = 8.dp).width(280.dp))
                    }
                }
            }
            if (!isWide) {
                PlayActions(play, onPlayClick, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Backdrop(
    metadataId: MetadataId,
    modifier: Modifier = Modifier,
) {
    val background = MaterialTheme.colorScheme.background
    Box(modifier) {
        AsyncImage(
            model = LocalImageProvider.current.url("backdrop", metadataId),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to background.copy(alpha = 0.1f),
                        0.6f to background.copy(alpha = 0.85f),
                        1f to background,
                    ),
                ),
        )
    }
}

@Composable
private fun Poster(
    mediaItem: MediaItem,
    width: Dp,
) {
    PosterCard(
        title = null,
        // The poster of an episode is a still image, the one of its show fits here.
        mediaId = mediaItem.rootMetadataId?.takeIf { mediaItem.mediaType == MediaType.TV_EPISODE } ?: mediaItem.mediaId,
        onClick = null,
        onPlayClick = null,
        width = width,
    )
}

@Composable
private fun MediaMetadata(
    mediaItem: MediaItem,
    play: PlayModel,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
) {
    Column {
        LinkText(
            text = mediaItem.contentTitle,
            style = MaterialTheme.typography.headlineMedium,
            onClick = mediaItem.rootMetadataId?.let { showId -> { onMetadataClick(showId) } },
        )
        mediaItem.subtitle1?.let { subtitle ->
            LinkText(
                text = subtitle,
                style = MaterialTheme.typography.titleLarge,
                onClick = mediaItem.parentMetadataId
                    ?.takeIf { mediaItem.mediaType == MediaType.TV_EPISODE }
                    ?.let { seasonId -> { onMetadataClick(seasonId) } },
            )
        }
        mediaItem.subtitle2?.let { subtitle ->
            Text(text = subtitle, style = MaterialTheme.typography.titleLarge)
        }

        val facts = remember(mediaItem, play) {
            val runtime = mediaItem.runtime
                ?: mediaItem.streamEncodings[(play as? PlayModel.Ready)?.mediaLinkId]
                    ?.firstOrNull { it.type == StreamEncodingType.VIDEO }
                    ?.duration
            listOfNotNull(
                mediaItem.releaseYear,
                runtime?.asFriendlyString(),
                mediaItem.contentRating,
            ).filter(String::isNotBlank)
        }
        if (facts.isNotEmpty()) {
            Text(
                text = facts.joinToString(" • "),
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        mediaItem.tmdbRating?.let { rating ->
            Row(
                modifier = Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$rating%",
                    color = SecondaryTextColor,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Image(
                    painter = painterResource(Res.drawable.tmdb_small),
                    contentDescription = "TMDB rating",
                    modifier = Modifier.height(12.dp),
                )
            }
        }
    }
}

/** A title of a parent, which opens its page. */
@Composable
private fun LinkText(
    text: String,
    style: TextStyle,
    onClick: (() -> Unit)?,
) {
    Text(
        text = text,
        style = style,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun PlayActions(
    play: PlayModel,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (play) {
        PlayModel.Loading -> {
            PlayButton(label = null, onClick = {}, modifier = modifier)
        }

        is PlayModel.Ready -> {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PlayButton(
                    label = play.label,
                    onClick = { onPlayClick(play.mediaLinkId) },
                    modifier = Modifier.fillMaxWidth(),
                )
                play.progress?.let { WatchedProgress(it) }
                play.remaining?.asFriendlyString()?.takeIf(String::isNotBlank)?.let { remaining ->
                    Text(
                        text = "$remaining left",
                        color = SecondaryTextColor,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        PlayModel.Unavailable -> {
            Text(
                text = "Not available in your library",
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodyLarge,
                modifier = modifier,
            )
        }

        is PlayModel.LoadingFailed -> {
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Couldn't find the episode to play.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = play.onRetry) { Text("Retry") }
            }
        }
    }
}

/** Shows a spinner while there is no [label]. */
@Composable
private fun PlayButton(
    label: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = label != null,
        colors = ButtonDefaults.buttonColors(contentColor = Color.White),
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        if (label == null) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(
                painter = painterResource(Res.drawable.ic_play),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(text = label, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
internal fun WatchedProgress(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    LinearProgressIndicator(
        progress = { progress },
        modifier = modifier.fillMaxWidth().height(3.dp),
        trackColor = Color(0x66FFFFFF),
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

/** The overview and the most important credits. */
@Composable
internal fun MediaSummary(
    mediaItem: MediaItem,
    modifier: Modifier = Modifier,
) {
    val credits = remember(mediaItem) {
        listOfNotNull(
            mediaItem.directors.toUiString("Directed by "),
            mediaItem.writers.toUiString("Written by ").takeIf { mediaItem.mediaType != MediaType.MOVIE },
            mediaItem.creators.toUiString("Created by ").takeIf { mediaItem.mediaType != MediaType.MOVIE },
        ).take(2)
    }
    Column(modifier) {
        if (mediaItem.overview.isNotBlank()) ExpandableText(mediaItem.overview)
        credits.forEach { credit ->
            Text(
                text = credit,
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (credits.isNotEmpty()) Spacer(Modifier.height(16.dp))
    }
}

private fun List<CrewCredit>.toUiString(prefix: String): String? =
    takeIf { it.isNotEmpty() }?.joinToString(
        separator = if (size > 2) ", " else " & ",
        prefix = prefix,
    ) { it.person.name }
