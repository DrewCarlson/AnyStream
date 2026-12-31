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

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.Info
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
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.MoreHoriz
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
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.PersonalRating
import anystream.models.asFriendlyString
import anystream.presentation.downloads.DownloadActionModel
import anystream.presentation.downloads.KeepEpisodesModel
import anystream.presentation.downloads.keepEpisodesLabel
import anystream.presentation.downloads.keepEpisodesOptions
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.media.FileModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.STANDARD_EDITION
import anystream.presentation.model.MenuOptionIcon
import anystream.ui.components.ActionMenu
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.WatchedProgress
import anystream.ui.manage.menuActions
import anystream.ui.requests.RequestButton
import anystream.ui.requests.TitleStatus
import anystream.ui.requests.WaitButton
import anystream.ui.requests.WithdrawQuestion
import anystream.ui.requests.hasMainButton
import anystream.ui.requests.menuActions
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.endTimeLabel
import anystream.ui.util.focusHighlight
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.rememberLinkSharing
import anystream.ui.util.takesFocusFromFirst

internal class ShareAction(
    val label: String,
    val onClick: () -> Unit,
) {
    fun menuAction() = MenuAction(label, Icons.Rounded.Share, onClick = onClick)
}

/**
 * Null without a [url], or where nobody could receive it.
 *
 * @param onMessage tells how it went.
 */
@Composable
internal fun rememberShareAction(
    title: String,
    url: String?,
    onMessage: (String) -> Unit,
): ShareAction? {
    val sharing = rememberLinkSharing()
    if (url == null || sharing == null) return null
    return ShareAction(sharing.label) {
        val message = try {
            sharing.share(title, url)
            sharing.confirmation
        } catch (_: Exception) {
            "Couldn't share the link"
        }
        message?.let(onMessage)
    }
}

/** The main button with the most important actions, and what was chosen or downloaded below. */
@Composable
internal fun MediaActions(
    model: MediaScreenModel.Loaded,
    isWide: Boolean,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onTrailerClick: (url: String) -> Unit,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
    onRequestsClick: () -> Unit,
    onPlayWhenReady: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val play = model.play
    val status = model.status
    val files = model.details.files
    val hasVersions = play != null && files.size > 1
    // Elsewhere the button tells it.
    val download = model.download?.takeIf { it.isStarted && LocalKeyFocus.current.isTelevision }
    val onPlayKey = play?.let { { onPlayClick(it.mediaLinkId) } }
    Column(
        modifier = modifier.playsWithKey(onPlayKey),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        if (status != null) {
            TitleStatus(status, onRequestsClick)
        } else if (play == null && model.details.mediaType != MediaType.TV_SHOW) {
            // Older servers don't tell whether a show has episodes.
            Text(
                text = "Not available in your library",
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            val width = if (isWide) Modifier.width(220.dp) else Modifier.fillMaxWidth()
            if (play != null) PlayButton(play, onPlayClick, width) else status?.let { RequestButton(it, onPlayWhenReady, width) }
            if (play != null && status?.isPlayExpected == true) WaitButton(onPlayWhenReady, width)
            QuietActions(model, isWide, onPlayClick, onTrailerClick, share, onShowDevices)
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
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .takesFocusFromFirst()
                .focusHighlight(isFirst = true),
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

/** What has a button of its own, everything else is in the menu. */
private enum class QuietActionType {
    WATCHLIST,
    WATCHED,
    DOWNLOAD,
}

private const val MAX_QUIET_ACTIONS = 2

/** Nothing is downloaded to a TV with a remote control, the others mostly mark titles by playing them. */
private fun MediaScreenModel.Loaded.quietActions(isTelevision: Boolean): List<QuietActionType> {
    val watchlist = QuietActionType.WATCHLIST.takeIf { isInWatchlist != null }
    val watched = QuietActionType.WATCHED.takeIf { isWatched != null && onSetWatched != null }
    val download = QuietActionType.DOWNLOAD.takeIf { download != null && !isTelevision }
    val order = if (watchlist == null) listOf(watched, download) else listOf(watchlist, download, watched)
    return order.filterNotNull().take(MAX_QUIET_ACTIONS)
}

@Composable
private fun QuietActions(
    model: MediaScreenModel.Loaded,
    isWide: Boolean,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onTrailerClick: (url: String) -> Unit,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
) {
    val actions = model.quietActions(LocalKeyFocus.current.isTelevision)
    val hasMainButton = model.play != null || model.status?.hasMainButton == true
    Row(if (isWide) Modifier else Modifier.fillMaxWidth()) {
        val size = if (isWide) Modifier.width(88.dp) else Modifier.weight(1f)
        actions.forEachIndexed { index, action ->
            // Without a main button the focus starts at the first of the others.
            val isFirst = !hasMainButton && index == 0
            when (action) {
                QuietActionType.WATCHLIST -> {
                    val isListed = model.isInWatchlist == true
                    QuietAction(
                        icon = if (isListed) Icons.Rounded.Bookmark else Icons.Outlined.BookmarkBorder,
                        text = "Watchlist",
                        label = if (isListed) "Remove from watchlist" else "Add to watchlist",
                        onClick = { model.onSetInWatchlist(!isListed) },
                        modifier = size,
                        isFirst = isFirst,
                    )
                }

                QuietActionType.WATCHED -> {
                    WatchedAction(model, isFirst, size)
                }

                QuietActionType.DOWNLOAD -> {
                    model.download?.let { download ->
                        QuietAction(
                            icon = download.icon,
                            text = download.label,
                            label = download.label,
                            onClick = download.onClick,
                            modifier = size,
                            isFirst = isFirst,
                        )
                    }
                }
            }
        }
        MoreMenu(
            model = model,
            shownActions = actions,
            onPlayClick = onPlayClick,
            onTrailerClick = onTrailerClick,
            share = share,
            onShowDevices = onShowDevices,
            isFirst = !hasMainButton && actions.isEmpty(),
            modifier = size,
        )
    }
}

/** Asks which mark it should be when both are possible. */
@Composable
private fun WatchedAction(
    model: MediaScreenModel.Loaded,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    val marks = model.watchedMarks()
    Box(modifier) {
        QuietAction(
            icon = if (model.isWatched == true) Icons.Rounded.CheckCircle else Icons.Outlined.CheckCircle,
            text = "Watched",
            label = marks.singleOrNull()?.label ?: "Mark as watched or unwatched",
            onClick = { marks.singleOrNull()?.onClick?.invoke() ?: run { isOpen = true } },
            modifier = Modifier.fillMaxWidth(),
            isFirst = isFirst,
        )
        if (isOpen) ActionMenu(listOf(MenuGroup(marks)), onDismiss = { isOpen = false }, title = model.details.name)
    }
}

private fun MediaScreenModel.Loaded.watchedMarks(): List<MenuAction> =
    watchedMarks(canMarkWatched, canMarkUnwatched) { onSetWatched?.invoke(details.mediaId, it) }

/** @param name of what is marked, when the menu is also about something else. */
internal fun watchedMarks(
    canMarkWatched: Boolean,
    canMarkUnwatched: Boolean,
    name: String = "",
    onSetWatched: (isWatched: Boolean) -> Unit,
): List<MenuAction> {
    val mark = if (name.isEmpty()) "Mark" else "Mark $name"
    return listOfNotNull(
        MenuAction("$mark as watched", Icons.Outlined.CheckCircle) { onSetWatched(true) }.takeIf { canMarkWatched },
        MenuAction("$mark as unwatched", Icons.Rounded.VisibilityOff) { onSetWatched(false) }.takeIf { canMarkUnwatched },
    )
}

internal val DownloadActionModel.icon: ImageVector
    get() = when {
        isComplete -> Icons.Rounded.DownloadDone
        isStarted -> Icons.Rounded.Downloading
        else -> Icons.Rounded.Download
    }

/**
 * An icon with a word below it.
 *
 * @param label what screen readers say, which also tells what a press does.
 */
@Composable
internal fun QuietAction(
    icon: ImageVector,
    text: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    Column(
        modifier = modifier
            .focusHighlight(isFirst)
            .focusShape(Corners.medium)
            .clickable(
                interactionSource = null,
                indication = ripple(focusRingShape = Corners.medium),
                role = Role.Button,
                onClick = onClick,
            ).semantics { contentDescription = label }
            .heightIn(min = 56.dp)
            .padding(horizontal = Space.xxs, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xxs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ChangingIcon(icon)
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = SecondaryTextColor,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/** Another icon grows a little while it appears. */
@Composable
private fun ChangingIcon(icon: ImageVector) {
    val hasMotion = !prefersReducedMotion()
    AnimatedContent(
        targetState = icon,
        transitionSpec = {
            if (hasMotion) {
                (fadeIn(Motion.enter()) + scaleIn(Motion.enter(), initialScale = 0.7f)) togetherWith fadeOut(Motion.exit()) using null
            } else {
                EnterTransition.None togetherWith ExitTransition.None using null
            }
        },
    ) { Icon(it, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface) }
}

@Composable
private fun MoreMenu(
    model: MediaScreenModel.Loaded,
    shownActions: List<QuietActionType>,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onTrailerClick: (url: String) -> Unit,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    var isRating by rememberSaveable { mutableStateOf(false) }
    var isKeepingEpisodes by rememberSaveable { mutableStateOf(false) }
    var isShowingFiles by rememberSaveable { mutableStateOf(false) }
    var isWithdrawing by rememberSaveable { mutableStateOf(false) }
    Box(modifier) {
        QuietAction(
            icon = Icons.Rounded.MoreHoriz,
            text = "More",
            label = "More",
            onClick = { isOpen = true },
            modifier = Modifier.fillMaxWidth(),
            isFirst = isFirst,
        )
        if (isOpen) {
            ActionMenu(
                groups = moreActions(
                    model = model,
                    shownActions = shownActions,
                    onTrailerClick = onTrailerClick,
                    share = share,
                    onShowDevices = onShowDevices,
                    onRateClick = { isRating = true },
                    onKeepEpisodesClick = { isKeepingEpisodes = true },
                    onFilesClick = { isShowingFiles = true },
                    requestActions = model.status?.menuActions(model.onChooseRelease) { isWithdrawing = true }.orEmpty(),
                ),
                onDismiss = { isOpen = false },
                title = model.details.name,
            )
        }
        model.keepEpisodes?.takeIf { isKeepingEpisodes }?.let { KeepEpisodesMenu(it, onDismiss = { isKeepingEpisodes = false }) }
        model.personalRating?.takeIf { isRating }?.let { rating ->
            RatingSheet(model.details.name, rating, model.onRate, onDismiss = { isRating = false })
        }
        if (isShowingFiles) FilesSheet(model.details.files, onPlayClick, onDismiss = { isShowingFiles = false })
        if (isWithdrawing) model.status?.let { WithdrawQuestion(it, onDismiss = { isWithdrawing = false }) }
    }
}

private fun moreActions(
    model: MediaScreenModel.Loaded,
    shownActions: List<QuietActionType>,
    onTrailerClick: (url: String) -> Unit,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
    onRateClick: () -> Unit,
    onKeepEpisodesClick: () -> Unit,
    onFilesClick: () -> Unit,
    requestActions: List<MenuAction>,
): List<MenuGroup> {
    val details = model.details
    val watchedMarks = if (QuietActionType.WATCHED in shownActions) emptyList() else model.watchedMarks()
    val download = model.download?.takeIf { !it.isStarted && QuietActionType.DOWNLOAD !in shownActions }
    return listOf(
        MenuGroup(
            model.onStartOver?.let { MenuAction("Start over", Icons.Rounded.Replay, onClick = it) },
            model.onPlayRandomEpisode?.let { MenuAction("Play a random episode", Icons.Rounded.Casino, onClick = it) },
            model.onShuffle?.let { MenuAction("Shuffle episodes", Icons.Rounded.Shuffle, onClick = it) },
            details.trailerUrl?.let { url -> MenuAction("Watch trailer", Icons.Rounded.Movie) { onTrailerClick(url) } },
            onShowDevices?.let { MenuAction("Play on another device or together", Icons.Rounded.Devices, onClick = it) },
        ),
        MenuGroup(
            *watchedMarks.toTypedArray(),
            model.onMarkPreviousWatched?.let { MenuAction("Mark earlier episodes as watched", Icons.Rounded.DoneAll, onClick = it) },
            model.personalRating?.let { rating ->
                MenuAction(
                    label = rating.value?.let { "Your rating: ${PersonalRating.starsText(it)}" } ?: "Rate",
                    icon = if (rating.value == null) Icons.Outlined.StarOutline else Icons.Rounded.Star,
                    onClick = onRateClick,
                )
            },
        ),
        MenuGroup(
            download?.let { MenuAction(it.label, Icons.Rounded.Download, onClick = it.onClick) },
            model.keepEpisodes?.let {
                MenuAction(
                    label = "Keep episodes on this device",
                    icon = Icons.Rounded.DownloadForOffline,
                    detail = keepEpisodesLabel(it.count),
                    onClick = onKeepEpisodesClick,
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
        MenuGroup(requestActions),
        MenuGroup(
            MenuAction("Add to playlist", Icons.AutoMirrored.Rounded.PlaylistAdd, onClick = model.onAddToPlaylist),
            model.onAddToCollection?.let { MenuAction("Add to collection", Icons.Rounded.VideoLibrary, onClick = it) },
            share?.menuAction(),
        ),
        MenuGroup(
            MenuAction("File details", Icons.Outlined.Info, onClick = onFilesClick).takeIf { details.files.isNotEmpty() },
            MenuAction("Report a problem", Icons.Rounded.Flag, onClick = model.onReportProblem),
        ),
        MenuGroup(
            actions =
                model.management.menuActions(ManagedTitle(details.mediaId, details.mediaType, details.name)) +
                    model.menuOptions.map { MenuAction(it.label, it.icon?.vector, onClick = it.onClick) },
            title = "Manage",
        ),
    )
}

private val MenuOptionIcon.vector: ImageVector
    get() = when (this) {
        MenuOptionIcon.SUBTITLES -> Icons.Rounded.Subtitles
        MenuOptionIcon.REFRESH -> Icons.Rounded.Refresh
        MenuOptionIcon.PREVIEW -> Icons.Rounded.PhotoLibrary
        MenuOptionIcon.VERSIONS -> Icons.Rounded.HighQuality
        MenuOptionIcon.EPISODE_ORDER -> Icons.Rounded.FormatListNumbered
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
            imageVector = download.icon,
            contentDescription = null,
            tint = SecondaryTextColor,
            modifier = Modifier.size(20.dp),
        )
        Text(download.label, color = SecondaryTextColor, modifier = Modifier.padding(start = Space.xs))
    }
}
