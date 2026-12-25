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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.asFriendlyString
import anystream.presentation.downloads.DownloadActionModel
import anystream.presentation.downloads.KeepEpisodesModel
import anystream.presentation.downloads.keepEpisodesLabel
import anystream.presentation.downloads.keepEpisodesOptions
import anystream.presentation.media.FileModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.STANDARD_EDITION
import anystream.presentation.model.MenuOptionIcon
import anystream.ui.components.ActionMenu
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.RoundIconButton
import anystream.ui.components.WatchedProgress
import anystream.ui.theme.Space
import anystream.ui.util.endTimeLabel
import anystream.ui.util.focusHighlight
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey

internal class ShareAction(
    val label: String,
    val onClick: () -> Unit,
)

/** The main button with the most important actions beside it, and what was chosen or downloaded below. */
@Composable
internal fun MediaActions(
    model: MediaScreenModel.Loaded,
    isWide: Boolean,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onTrailerClick: (url: String) -> Unit,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val play = model.play
    val files = model.details.files
    val hasVersions = play != null && files.size > 1
    val download = model.download?.takeIf { it.isStarted }
    val onPlayKey = play?.let { { onPlayClick(it.mediaLinkId) } }
    Column(
        modifier = modifier.playsWithKey(onPlayKey),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        // Older servers don't tell whether a show has episodes.
        if (play == null && model.details.mediaType != MediaType.TV_SHOW) {
            Text(
                text = "Not available in your library",
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            if (play != null) PlayButton(play, onPlayClick, if (isWide) Modifier.width(220.dp) else Modifier.fillMaxWidth())
            IconActions(model, onTrailerClick, share, onShowDevices)
        }
        if (hasVersions || download != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                if (play != null && hasVersions) FileMenu(files, play.mediaLinkId, model.onSelectFile)
                if (download != null) DownloadState(download)
            }
        }
    }
}

@Composable
private fun PlayButton(
    play: PlayModel,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Button(
            onClick = { onPlayClick(play.mediaLinkId) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).focusHighlight(isFirst = true),
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
            Text(text = play.label, modifier = Modifier.padding(start = Space.xs))
        }
        play.progress?.let { WatchedProgress(it) }
        val remaining = play.remaining
            ?.asFriendlyString()
            ?.takeIf(String::isNotBlank)
            ?.let { "$it left" }
        val times = listOfNotNull(remaining, play.timeLeft?.let { endTimeLabel(it) })
        if (times.isNotEmpty()) {
            Text(
                text = times.joinToString(" · "),
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun IconActions(
    model: MediaScreenModel.Loaded,
    onTrailerClick: (url: String) -> Unit,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
) {
    val details = model.details
    val isInWatchlist = model.isInWatchlist
    val isWatched = model.isWatched
    val onSetWatched = model.onSetWatched
    val canSetWatched = isWatched != null && onSetWatched != null
    val rating = model.personalRating
    val trailerUrl = details.trailerUrl
    var isRating by rememberSaveable { mutableStateOf(false) }

    // Without anything to play the focus starts at the first of the others.
    val buttons = listOf(model.play != null, isInWatchlist != null, canSetWatched, rating != null, trailerUrl != null)

    fun isFirst(index: Int) = buttons.take(index).none { it }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        if (isInWatchlist != null) {
            RoundIconButton(
                icon = if (isInWatchlist) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                label = if (isInWatchlist) "Remove from watchlist" else "Add to watchlist",
                onClick = { model.onSetInWatchlist(!isInWatchlist) },
                isFirst = isFirst(1),
            )
        }
        if (isWatched != null && onSetWatched != null) {
            RoundIconButton(
                icon = if (isWatched) Icons.Rounded.CheckCircle else Icons.Outlined.CheckCircle,
                label = if (isWatched) "Mark as unwatched" else "Mark as watched",
                onClick = { onSetWatched(details.mediaId, !isWatched) },
                isFirst = isFirst(2),
            )
        }
        if (rating != null) {
            RoundIconButton(
                icon = if (rating.value == null) Icons.Outlined.StarOutline else Icons.Rounded.Star,
                label = rating.value?.let { "Rated $it" } ?: "Rate",
                onClick = { isRating = true },
                isFirst = isFirst(3),
            )
            if (isRating) RatingSheet(details.name, rating, model.onRate, onDismiss = { isRating = false })
        }
        if (trailerUrl != null) {
            RoundIconButton(Icons.Rounded.Movie, "Watch trailer", { onTrailerClick(trailerUrl) }, isFirst = isFirst(4))
        }
        MoreMenu(model, share, onShowDevices, isFirst = isFirst(5))
    }
}

@Composable
private fun MoreMenu(
    model: MediaScreenModel.Loaded,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
    isFirst: Boolean,
) {
    var isKeepingEpisodes by rememberSaveable { mutableStateOf(false) }
    val groups = listOf(
        MenuGroup(
            model.onStartOver?.let { MenuAction("Start over", Icons.Rounded.Replay, onClick = it) },
            model.onPlayRandomEpisode?.let { MenuAction("Play a random episode", Icons.Rounded.Casino, onClick = it) },
            model.onShuffle?.let { MenuAction("Shuffle episodes", Icons.Rounded.Shuffle, onClick = it) },
            onShowDevices?.let { MenuAction("Play on another device or together", Icons.Rounded.Devices, onClick = it) },
        ),
        MenuGroup(
            model.onMarkPreviousWatched?.let { MenuAction("Mark earlier episodes as watched", Icons.Rounded.DoneAll, onClick = it) },
            model.download?.takeUnless { it.isStarted }?.let { MenuAction(it.label, Icons.Rounded.Download, onClick = it.onClick) },
            model.keepEpisodes?.let {
                MenuAction(
                    label = "Keep episodes on this device",
                    icon = Icons.Rounded.DownloadForOffline,
                    detail = keepEpisodesLabel(it.count),
                    onClick = { isKeepingEpisodes = true },
                )
            },
            model.follow?.let { follow ->
                MenuAction(
                    label = if (follow.isFollowing) "Stop following" else "Follow new episodes",
                    icon = if (follow.isFollowing) Icons.Rounded.Notifications else Icons.Outlined.Notifications,
                    onClick = { follow.onSetFollowing(!follow.isFollowing) },
                )
            },
        ),
        MenuGroup(
            MenuAction("Add to playlist", Icons.AutoMirrored.Rounded.PlaylistAdd, onClick = model.onAddToPlaylist),
            model.onAddToCollection?.let { MenuAction("Add to collection", Icons.Rounded.VideoLibrary, onClick = it) },
            share?.let { MenuAction(it.label, Icons.Rounded.Share, onClick = it.onClick) },
        ),
        MenuGroup(MenuAction("Report a problem", Icons.Rounded.Flag, onClick = model.onReportProblem)),
        MenuGroup(
            actions = model.menuOptions.map { MenuAction(it.label, it.icon?.vector, onClick = it.onClick) },
            title = "Manage",
        ),
    )
    Box {
        OverflowMenu(groups, title = model.details.name, isFirst = isFirst)
        model.keepEpisodes?.takeIf { isKeepingEpisodes }?.let { KeepEpisodesMenu(it, onDismiss = { isKeepingEpisodes = false }) }
    }
}

private val MenuOptionIcon.vector: ImageVector
    get() = when (this) {
        MenuOptionIcon.SUBTITLES -> Icons.Rounded.Subtitles
        MenuOptionIcon.REFRESH -> Icons.Rounded.Refresh
        MenuOptionIcon.PREVIEW -> Icons.Rounded.PhotoLibrary
        MenuOptionIcon.VERSIONS -> Icons.Rounded.HighQuality
    }

/** Chooses how many of the next episodes are always on this device. */
@Composable
private fun KeepEpisodesMenu(
    model: KeepEpisodesModel,
    onDismiss: () -> Unit,
) {
    val actions = keepEpisodesOptions(model.count).map { (count, label) ->
        MenuAction(label, isSelected = count == model.count) { model.onSelect(count) }
    }
    ActionMenu(listOf(MenuGroup(actions, title = "Keep on this device")), onDismiss)
}

/** Chooses which of several files the main button plays. */
@Composable
private fun FileMenu(
    files: List<FileModel>,
    selected: MediaLinkId,
    onSelectFile: (MediaLinkId) -> Unit,
) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { isOpen = true },
            contentPadding = PaddingValues(),
            modifier = Modifier.keepsFocus().semantics { stateDescription = "Choose the version to play" },
        ) {
            Text(
                text = files.firstOrNull { it.id == selected }?.fullLabel.orEmpty(),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        }
        if (isOpen) {
            val editions = files.groupBy(FileModel::edition)
            val groups = editions.map { (edition, versions) ->
                MenuGroup(
                    actions = versions.map { file ->
                        MenuAction(
                            label = file.label,
                            isSelected = file.id == selected,
                            detail = file.name.takeIf { it != file.label },
                            onClick = { onSelectFile(file.id) },
                        )
                    },
                    title = (edition ?: STANDARD_EDITION).takeIf { editions.size > 1 },
                )
            }
            ActionMenu(groups, onDismiss = { isOpen = false }, title = "Version")
        }
    }
}

/** How far the download is, leads to all of them. */
@Composable
internal fun DownloadState(download: DownloadActionModel) {
    TextButton(onClick = download.onClick, contentPadding = PaddingValues(), modifier = Modifier.keepsFocus()) {
        Icon(
            imageVector = if (download.isComplete) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
            contentDescription = null,
            tint = SecondaryTextColor,
            modifier = Modifier.size(20.dp),
        )
        Text(download.label, color = SecondaryTextColor, modifier = Modifier.padding(start = Space.xs))
    }
}
