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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicTrack
import anystream.presentation.media.playlistEdits
import anystream.presentation.music.AddToMusicPlaylistModel
import anystream.presentation.music.MusicPlaylistScreenModel
import anystream.presentation.music.summary
import anystream.ui.components.EmptyState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MessageBar
import anystream.ui.components.OverflowMenu
import anystream.ui.components.RoundIconButton
import anystream.ui.components.icon
import anystream.ui.manage.TitleFilesSheet
import anystream.ui.manage.menuAction
import anystream.ui.media.SecondaryTextColor
import anystream.ui.playlist.NOTHING_SHARED
import anystream.ui.playlist.PlaylistOptions
import anystream.ui.playlist.PlaylistPicker
import anystream.ui.theme.Space
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.playsWithKey

/** @param playingId the file that is playing, it is highlighted. */
@Composable
internal fun MusicPlaylistScreen(
    model: MusicPlaylistScreenModel,
    playingId: MediaLinkId?,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
    onShuffle: (tracks: List<MusicTrack>) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayNext: (tracks: List<MusicTrack>) -> Unit = {},
    onAddToQueue: (tracks: List<MusicTrack>) -> Unit = {},
    onAlbumClick: (MetadataId) -> Unit = {},
) {
    var message by remember { mutableStateOf<String?>(null) }
    Box(modifier.fillMaxSize()) {
        CoverPage(model.state, "playlist", title = { it.playlist.name }, onBackClick) { content ->
            val tracks = content.tracks
            item(key = "playlist") { PlaylistHeader(content, model, onPlay, onShuffle) }
            if (tracks.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        message = if (model.sharing.canEdit) "Add tracks, albums and artists from their menus." else NOTHING_SHARED,
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    )
                }
            }
            itemsIndexed(tracks, key = { _, track -> track.id.value }, contentType = { _, _ -> "track" }) { index, track ->
                TrackRow(
                    track = track,
                    isPlaying = track.mediaLinkId == playingId,
                    showsArtist = true,
                    onClick = { onPlay(tracks, index) },
                    modifier = Modifier.rowMotion(),
                    number = index + 1,
                ) {
                    val edits = if (model.sharing.canEdit) playlistEdits(index, tracks.size) else emptyList()
                    val actions = edits.map { edit ->
                        MenuAction(edit.label, edit.icon) { model.onEdit(track.id, edit) }
                    }
                    val playing = listOf(
                        MenuAction("Play next", Icons.AutoMirrored.Rounded.PlaylistPlay) {
                            onPlayNext(listOf(track))
                            message = "Playing next"
                        },
                        MenuAction("Add to queue", Icons.AutoMirrored.Rounded.QueueMusic) {
                            onAddToQueue(listOf(track))
                            message = "Added to queue"
                        },
                        MenuAction("Play mix", Icons.Rounded.GraphicEq) { model.mix.onPlay(track.id) { onPlay(it, 0) } },
                        addToPlaylist { model.adding.onAdd(track.id) },
                    )
                    val details = listOf(
                        MenuAction("Go to album", Icons.Rounded.Album) { onAlbumClick(track.albumId) },
                        model.files.menuAction(track.managed),
                    )
                    MusicMenu(track.title, listOf(MenuGroup(playing), MenuGroup(details), MenuGroup(actions)))
                }
            }
        }
        AddToMusicPlaylist(model.adding)
        TitleFilesSheet(model.files)
        MusicMessage(message, onDismiss = { message = null })
        MusicMessage(model.mix.message, model.mix.onMessageShown)
        MusicMessage(model.message, model.onMessageShown)
        MusicMessage(model.download?.message, onDismiss = { model.download?.onMessageShown() })
    }
}

@Composable
private fun PlaylistHeader(
    content: MusicPlaylistResponse,
    model: MusicPlaylistScreenModel,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
    onShuffle: (tracks: List<MusicTrack>) -> Unit,
) {
    val tracks = content.tracks
    val name = content.playlist.name
    CoverHeader(
        coverId = tracks.firstNotNullOfOrNull { it.coverId },
        title = name,
        modifier = Modifier.playsWithKey({ onPlay(tracks, 0) }.takeIf { tracks.isNotEmpty() }),
        emptyIcon = Icons.AutoMirrored.Rounded.QueueMusic,
    ) { textAlign ->
        Text(
            text = listOfNotNull(content.summary(), model.sharing.label).joinToString(" · "),
            color = SecondaryTextColor,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = textAlign,
        )
        val options = @Composable {
            PlaylistOptions(
                name = name,
                isFirst = tracks.isEmpty(),
                onRename = model.onRename,
                onDelete = model.onDelete,
                download = model.download.headerMenuAction(),
                sharing = model.sharing,
            )
        }
        if (tracks.isEmpty()) {
            options()
        } else {
            MusicActions(tracks, onPlay, onShuffle, Modifier.padding(top = Space.s)) {
                HeaderDownload(model.download)
                options()
            }
            HeaderDownloadState(model.download)
        }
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
        RoundIconButton(Icons.Rounded.Shuffle, "Shuffle", onClick = { onShuffle(tracks) }, isFilled = false, isEnabled = hasTracks)
        options()
    }
}

/** Opens a menu with the [actions] for a track, album or artist. */
@Composable
internal fun MusicOptions(
    name: String,
    actions: List<MenuAction>,
    isFilled: Boolean = false,
) = MusicMenu(name, listOf(MenuGroup(actions)), isFilled)

@Composable
internal fun MusicMenu(
    name: String,
    groups: List<MenuGroup>,
    isFilled: Boolean = false,
) = OverflowMenu(groups, label = "More options for $name", title = name, isFilled = isFilled)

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
