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
package anystream.ui.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.api.MusicTrack
import anystream.presentation.media.playlistEdits
import anystream.presentation.music.AddToMusicPlaylistModel
import anystream.presentation.music.MusicPlaylistScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.music.summary
import anystream.ui.components.EmptyState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MessageBar
import anystream.ui.components.OverflowMenu
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonList
import anystream.ui.components.icon
import anystream.ui.components.navigationBarHeight
import anystream.ui.downloads.AudioDownloadState
import anystream.ui.downloads.menuAction
import anystream.ui.media.contentWidth
import anystream.ui.playlist.NOTHING_SHARED
import anystream.ui.playlist.PlaylistOptions
import anystream.ui.playlist.PlaylistPicker
import anystream.ui.theme.Space
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin

/** @param playingId the file that is playing, it is highlighted. */
@Composable
internal fun MusicPlaylistScreen(
    model: MusicPlaylistScreenModel,
    playingId: MediaLinkId?,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
    onShuffle: (tracks: List<MusicTrack>) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loaded = (model.state as? MusicState.Loaded)?.content
    MusicDetails(
        state = model.state,
        name = "playlist",
        onBackClick = onBackClick,
        modifier = modifier,
        header = {
            ScreenHeader(
                title = loaded?.playlist?.name.orEmpty(),
                onBackClick = onBackClick,
                modifier = Modifier.contentWidth().align(Alignment.CenterHorizontally),
                subtitle = loaded?.let { listOfNotNull(it.summary(), model.sharing.label).joinToString(" · ") },
            ) {
                if (loaded != null) {
                    PlaylistOptions(
                        name = loaded.playlist.name,
                        isFirst = loaded.tracks.isEmpty(),
                        onRename = model.onRename,
                        onDelete = model.onDelete,
                        download = model.download?.menuAction(),
                        sharing = model.sharing,
                    )
                }
            }
        },
        loading = { Skeleton(Modifier.contentWidth()) { SkeletonList(minColumnWidth = 600.dp, pictureWidth = 28.dp, aspectRatio = 1f) } },
    ) { content ->
        val tracks = content.tracks
        if (tracks.isEmpty()) {
            EmptyState(
                message = if (model.sharing.canEdit) "Add tracks, albums and artists from their menus." else NOTHING_SHARED,
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
            )
        } else {
            LazyColumn(
                modifier = Modifier.contentWidth(),
                contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
            ) {
                item(key = "actions") {
                    MusicActions(
                        tracks = tracks,
                        onPlay = onPlay,
                        onShuffle = onShuffle,
                        modifier = Modifier
                            .playsWithKey { onPlay(tracks, 0) }
                            .padding(start = screenMargin, top = Space.xxs, end = screenEndMargin, bottom = Space.s),
                    )
                }
                if (model.download?.action?.isStarted == true) {
                    item(key = "download") { AudioDownloadState(model.download, Modifier.padding(horizontal = screenMargin)) }
                }
                itemsIndexed(tracks, key = { _, track -> track.id.value }) { index, track ->
                    TrackRow(
                        track = track,
                        isPlaying = track.mediaLinkId == playingId,
                        showsArtist = true,
                        onClick = { onPlay(tracks, index) },
                        modifier = Modifier.animateItem(),
                        number = index + 1,
                    ) {
                        val edits = if (model.sharing.canEdit) playlistEdits(index, tracks.size) else emptyList()
                        val actions = edits.map { edit ->
                            MenuAction(edit.label, edit.icon) { model.onEdit(track.id, edit) }
                        }
                        MusicOptions(track.title, actions)
                    }
                }
            }
        }
        MusicMessage(model.message, model.onMessageShown)
        MusicMessage(model.download?.message, onDismiss = { model.download?.onMessageShown() })
    }
}

/** Plays all [tracks], next to an [options] button. */
@Composable
internal fun MusicActions(
    tracks: List<MusicTrack>,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
    onShuffle: (tracks: List<MusicTrack>) -> Unit,
    modifier: Modifier = Modifier,
    options: @Composable () -> Unit = {},
) {
    val hasTracks = tracks.isNotEmpty()
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeaderButton("Play", Icons.Rounded.PlayArrow, onClick = { onPlay(tracks, 0) }, isEnabled = hasTracks)
        RoundIconButton(Icons.Rounded.Shuffle, "Shuffle", onClick = { onShuffle(tracks) }, isEnabled = hasTracks)
        options()
    }
}

/** Opens a menu with the [actions] for a track, album or artist. */
@Composable
internal fun MusicOptions(
    name: String,
    actions: List<MenuAction>,
    isFilled: Boolean = false,
) = OverflowMenu(listOf(MenuGroup(actions)), label = "More options for $name", title = name, isFilled = isFilled)

/** Shows the choice of a playlist, and then how it went. */
@Composable
internal fun AddToMusicPlaylist(model: AddToMusicPlaylistModel) {
    model.picker?.let { PlaylistPicker(it) }
    MusicMessage(model.feedback?.run { listOfNotNull(title, detail).joinToString("\n") }, model.onFeedbackShown)
}

@Composable
internal fun MusicMessage(
    message: String?,
    onDismiss: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        MessageBar(message, onDismiss, Modifier.padding(bottom = navigationBarHeight()))
    }
}
