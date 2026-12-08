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
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.asFriendlyString
import anystream.presentation.downloads.KeepEpisodesModel
import anystream.presentation.downloads.keepEpisodesLabel
import anystream.presentation.downloads.keepEpisodesOptions
import anystream.presentation.media.FileModel
import anystream.presentation.media.MediaDetailsModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.RatingModel
import anystream.presentation.media.STANDARD_EDITION
import anystream.ui.components.PosterCard
import anystream.ui.components.WatchedProgress
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.ic_play
import anystream.ui.generated.resources.tmdb_small
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusHighlight
import anystream.ui.util.isShortWindow
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize
import coil3.compose.AsyncImage
import org.jetbrains.compose.resources.painterResource

internal class ShareAction(
    val label: String,
    val onClick: () -> Unit,
)

/** The backdrop with the poster, the title and the actions in front of it. */
@Composable
internal fun MediaHeader(
    model: MediaScreenModel.Loaded,
    isWide: Boolean,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onTrailerClick: (url: String) -> Unit,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
) {
    val details = model.details
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Backdrop(
            metadataId = details.showId ?: details.mediaId,
            modifier = Modifier.matchParentSize(),
        )
        Column(
            modifier = Modifier
                .contentWidth()
                .padding(WindowInsets.statusBars.asPaddingValues())
                .padding(
                    top = when {
                        // The play button has to be in sight.
                        isShortWindow -> 64.dp

                        isWide -> 160.dp

                        else -> 144.dp
                    },
                    start = 16.dp,
                    end = screenEndMargin,
                    bottom = if (isWide) 12.dp else 0.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (isWide) 24.dp else 16.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                PosterCard(
                    title = null,
                    // The poster of an episode is a still image, the one of its show fits here.
                    mediaId = details.showId?.takeIf { details.mediaType == MediaType.TV_EPISODE } ?: details.mediaId,
                    onClick = null,
                    onPlayClick = null,
                    width = if (isWide) 200.dp else windowSize.posterWidth,
                )
                Column(Modifier.weight(1f)) {
                    MediaMetadata(details, model.personalRating?.value, onMetadataClick)
                    if (isWide) {
                        // A long summary would move the play button out of sight on phones.
                        val isSummaryLast = isShortWindow && !LocalKeyFocus.current.isTelevision
                        if (!isSummaryLast) MediaSummary(details)
                        MediaActions(model, isWide, onPlayClick, onTrailerClick, share, onShowDevices, Modifier.padding(top = 8.dp))
                        if (isSummaryLast) MediaSummary(details)
                    }
                }
            }
            if (!isWide) MediaActions(model, isWide, onPlayClick, onTrailerClick, share, onShowDevices)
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
private fun MediaMetadata(
    details: MediaDetailsModel,
    personalRating: Int?,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
) {
    Column {
        TitleText(
            text = details.title,
            style = MaterialTheme.typography.headlineMedium,
            onClick = details.showId?.let { showId -> { onMetadataClick(showId) } },
            modifier = Modifier.semantics { heading() },
        )
        details.seasonTitle?.let { title ->
            TitleText(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                onClick = details.seasonId?.let { seasonId -> { onMetadataClick(seasonId) } },
            )
        }
        details.episodeTitle?.let { TitleText(text = it, style = MaterialTheme.typography.titleLarge, onClick = null) }

        listOf(details.facts, details.genres).filter { it.isNotEmpty() }.forEach { facts ->
            Text(
                text = facts.joinToString(" • "),
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        val ownRating = personalRating?.let { RatingModel("My rating", "$it/${PersonalRating.MAX}") }
        val ratings = details.ratings + listOfNotNull(ownRating)
        if (ratings.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ratings.forEach { Rating(it) }
            }
        }
    }
}

@Composable
private fun Rating(rating: RatingModel) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = rating.value, style = MaterialTheme.typography.bodyLarge)
        if (rating.isTmdb) {
            Image(
                painter = painterResource(Res.drawable.tmdb_small),
                contentDescription = "TMDB rating",
                modifier = Modifier.height(12.dp),
            )
        } else {
            Text(text = rating.source, color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The title of a parent opens its page. */
@Composable
private fun TitleText(
    text: String,
    style: TextStyle,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = style,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = if (onClick == null) modifier else modifier.keepsFocus().clickable(onClickLabel = "Open details", onClick = onClick),
    )
}

@Composable
private fun MediaActions(
    model: MediaScreenModel.Loaded,
    isWide: Boolean,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onTrailerClick: (url: String) -> Unit,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val details = model.details
    val play = model.play
    val isWatched = model.isWatched
    val onSetWatched = model.onSetWatched
    val hasPlay = play != null || model.onStartOver != null
    val canSetWatched = isWatched != null && onSetWatched != null
    val onPlayKey = play?.let { { onPlayClick(it.mediaLinkId) } }
    Column(modifier.playsWithKey(onPlayKey), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            play != null -> {
                PlayButton(play, onPlayClick, if (isWide) Modifier.width(280.dp) else Modifier.fillMaxWidth())
                if (details.files.size > 1) FileMenu(details.files, play.mediaLinkId, model.onSelectFile)
            }

            // Older servers don't tell whether a show has episodes.
            details.mediaType != MediaType.TV_SHOW -> {
                Text(
                    text = "Not available in your library",
                    color = SecondaryTextColor,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            model.onStartOver?.let { ActionButton("Start over", Icons.Default.Replay, it, isFirst = play == null) }
            if (isWatched != null && onSetWatched != null) {
                ActionButton(
                    text = if (isWatched) "Watched" else "Mark as watched",
                    icon = if (isWatched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                    onClick = { onSetWatched(details.mediaId, !isWatched) },
                    isFirst = !hasPlay,
                    modifier = Modifier.semantics {
                        if (isWatched) stateDescription = "Activate to mark as unwatched"
                    },
                )
            }
            model.isInWatchlist?.let { isListed ->
                ActionButton(
                    text = if (isListed) "In watchlist" else "Add to watchlist",
                    icon = if (isListed) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                    onClick = { model.onSetInWatchlist(!isListed) },
                    isFirst = !hasPlay && !canSetWatched,
                    modifier = Modifier.semantics {
                        if (isListed) stateDescription = "Activate to remove"
                    },
                )
            }
            model.personalRating?.let { RateButton(details.title, it, model.onRate) }
            model.follow?.let { follow ->
                ActionButton(
                    text = if (follow.isFollowing) "Following" else "Follow",
                    icon = if (follow.isFollowing) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                    onClick = { follow.onSetFollowing(!follow.isFollowing) },
                    modifier = Modifier.semantics {
                        stateDescription = if (follow.isFollowing) "Activate to stop following" else "Activate to see new episodes"
                    },
                )
            }
            model.download?.let {
                ActionButton(it.label, if (it.isComplete) Icons.Default.DownloadDone else Icons.Default.Download, it.onClick)
            }
            model.keepEpisodes?.let { KeepEpisodesMenu(it) }
            ActionButton(
                text = "Add to playlist",
                icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                onClick = model.onAddToPlaylist,
                isFirst = !hasPlay && !canSetWatched && model.isInWatchlist == null,
            )
            model.onAddToCollection?.let { ActionButton("Add to collection", Icons.Outlined.VideoLibrary, it) }
            details.trailerUrl?.let { url ->
                ActionButton("Trailer", Icons.Outlined.Movie, onClick = { onTrailerClick(url) })
            }
            onShowDevices?.let { ActionButton("Play on or with", Icons.Default.Devices, it) }
            share?.let { ActionButton(it.label, Icons.Default.Share, it.onClick) }
        }
    }
}

@Composable
private fun RateButton(
    title: String,
    rating: PersonalRating,
    onRate: (Int?) -> Unit,
) {
    var isRating by remember { mutableStateOf(false) }
    ActionButton(
        text = rating.value?.let { "Rated $it" } ?: "Rate",
        icon = if (rating.value == null) Icons.Outlined.StarOutline else Icons.Filled.Star,
        onClick = { isRating = true },
        modifier = Modifier.semantics {
            if (rating.value != null) stateDescription = "Activate to change"
        },
    )
    if (isRating) RatingSheet(title, rating, onRate, onDismiss = { isRating = false })
}

@Composable
private fun PlayButton(
    play: PlayModel,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(
            onClick = { onPlayClick(play.mediaLinkId) },
            colors = ButtonDefaults.buttonColors(contentColor = Color.White),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).focusHighlight(isFirst = true),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_play),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(text = play.label, modifier = Modifier.padding(start = 8.dp))
        }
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

@Composable
private fun ActionButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = CardColor, contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 14.dp),
        modifier = modifier.focusHighlight(isFirst),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(text = text, modifier = Modifier.padding(start = 6.dp))
    }
}

/** Chooses how many of the next episodes are always on this device. */
@Composable
private fun KeepEpisodesMenu(model: KeepEpisodesModel) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        ActionButton(
            text = if (model.count == 0) "Keep episodes" else keepEpisodesLabel(model.count),
            icon = Icons.Default.DownloadForOffline,
            onClick = { isOpen = true },
            modifier = Modifier.semantics { stateDescription = "Choose which episodes to keep on this device" },
        )
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }, containerColor = CardColor) {
            keepEpisodesOptions(model.count).forEach { (count, label) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .takesFocus(count == model.count)
                        .selectable(selected = count == model.count, role = Role.RadioButton) {
                            isOpen = false
                            model.onSelect(count)
                        }.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = count == model.count, onClick = null)
                    Text(label, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

/** Chooses which of several files the main button plays. */
@Composable
private fun FileMenu(
    files: List<FileModel>,
    selected: MediaLinkId,
    onSelectFile: (MediaLinkId) -> Unit,
) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { isOpen = true },
            contentPadding = PaddingValues(),
            modifier = Modifier.keepsFocus().semantics { stateDescription = "Choose the version to play" },
        ) {
            Text(
                text = files.firstOrNull { it.id == selected }?.fullLabel.orEmpty(),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = Color.White)
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }, containerColor = CardColor) {
            val editions = files.groupBy(FileModel::edition)
            editions.forEach { (edition, versions) ->
                if (editions.size > 1) {
                    Text(
                        text = edition ?: STANDARD_EDITION,
                        style = MaterialTheme.typography.labelLarge,
                        color = SecondaryTextColor,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
                    )
                }
                versions.forEach { file ->
                    FileOption(file, isSelected = file.id == selected) {
                        isOpen = false
                        onSelectFile(file.id)
                    }
                }
            }
        }
    }
}

@Composable
private fun FileOption(
    file: FileModel,
    isSelected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .takesFocus(isSelected)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = isSelected, onClick = null)
        Column(Modifier.widthIn(max = 280.dp)) {
            Text(file.label, style = MaterialTheme.typography.titleMedium)
            if (file.label != file.name) {
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryTextColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The overview and the most important credits. */
@Composable
internal fun MediaSummary(
    details: MediaDetailsModel,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        details.tagline?.let { tagline ->
            Text(
                text = tagline,
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic),
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        if (details.overview.isNotBlank()) ExpandableText(details.overview)
        details.credits.forEach { credit ->
            Text(
                text = credit,
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (details.credits.isNotEmpty()) Spacer(Modifier.height(16.dp))
    }
}
