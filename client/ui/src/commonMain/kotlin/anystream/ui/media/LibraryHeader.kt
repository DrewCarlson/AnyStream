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
package anystream.ui.media

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.Library
import anystream.models.LibraryId
import anystream.presentation.library.LibraryList
import anystream.ui.components.ActionMenu
import anystream.ui.components.BackButton
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.ScreenHeader
import anystream.ui.components.icon
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin

/** Another page of a library, which is opened from above its titles. */
@Immutable
internal class LibraryLink(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

internal val LibraryList.icon: ImageVector
    get() = when (this) {
        LibraryList.LIVE_TV -> Icons.Rounded.LiveTv
        LibraryList.NEW_EPISODES -> Icons.Rounded.CalendarMonth
        LibraryList.WATCHLIST -> Icons.Rounded.Bookmark
        LibraryList.REQUESTS -> Icons.Rounded.CloudDownload
        LibraryList.PLAYLISTS -> Icons.AutoMirrored.Rounded.PlaylistPlay
        LibraryList.MUSIC_PLAYLISTS -> Icons.AutoMirrored.Rounded.QueueMusic
        LibraryList.PODCASTS -> Icons.Rounded.Podcasts
        LibraryList.HISTORY -> Icons.Rounded.History
        LibraryList.SAVED -> Icons.Rounded.Download
    }

/**
 * Like a [ScreenHeader], but the name leads to the other [libraries] if there are any.
 *
 * @param libraryId null until it is known.
 * @param onBackClick null for the pages of the tabs.
 * @param actions at the end, at most two icon buttons.
 */
@Composable
internal fun LibraryHeader(
    title: String,
    libraryId: LibraryId?,
    libraries: List<Library>,
    onSwitchLibrary: (LibraryId) -> Unit,
    onBackClick: (() -> Unit)?,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    if (libraryId == null || libraries.none { it.id != libraryId }) {
        ScreenHeader(title = title, onBackClick = onBackClick, subtitle = subtitle, actions = actions)
        return
    }
    val hasBackButton = onBackClick != null && !LocalKeyFocus.current.isTelevision
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = if (hasBackButton) 0.dp else screenMargin, end = screenEndMargin - Space.s)
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasBackButton) BackButton(onClick = onBackClick)
        Column(Modifier.weight(1f).padding(end = Space.xs)) {
            LibraryName(title, libraryId, libraries, onSwitchLibrary)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        actions()
    }
}

@Composable
private fun LibraryName(
    title: String,
    libraryId: LibraryId,
    libraries: List<Library>,
    onSwitchLibrary: (LibraryId) -> Unit,
) {
    var isChoosing by rememberSaveable { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .keepsFocus()
                .focusShape(Corners.small)
                .clickable(onClickLabel = "Switch library", role = Role.Button) { isChoosing = true }
                .semantics { heading() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val style = MaterialTheme.typography.headlineMedium
            Text(
                text = title,
                style = style,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = MaterialTheme.typography.headlineSmall.fontSize,
                    maxFontSize = style.fontSize,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.xxs),
            )
        }
        if (isChoosing) {
            val actions = libraries.map { library ->
                val isCurrent = library.id == libraryId
                MenuAction(library.name, library.mediaKind.icon, isSelected = isCurrent) { if (!isCurrent) onSwitchLibrary(library.id) }
            }
            ActionMenu(listOf(MenuGroup(actions)), onDismiss = { isChoosing = false }, title = "Switch library")
        }
    }
}
