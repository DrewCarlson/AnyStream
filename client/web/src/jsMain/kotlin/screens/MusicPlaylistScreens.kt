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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ContextMenuItem
import anystream.components.ContextMenuState
import anystream.components.EmptyState
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.activity.BiIcon
import anystream.components.joinGroups
import anystream.components.media.TitleFilesDialog
import anystream.components.media.menuItem
import anystream.components.rememberContextMenuState
import anystream.components.show
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicTrack
import anystream.music.LocalMusicPlayer
import anystream.music.MixMessage
import anystream.music.MusicMenuButton
import anystream.music.menuItem
import anystream.music.queueItems
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.playlistEdits
import anystream.presentation.music.AddToMusicPlaylistModel
import anystream.presentation.music.MusicPlaylistScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.music.summary
import anystream.routing.Routes
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.Text

@Composable
internal fun MusicPlaylistScreen(model: MusicPlaylistScreenModel) {
    PlaylistMessage(model.message, model.onMessageShown)
    when (val state = model.state) {
        MusicState.Loading -> PlaylistLoading()
        MusicState.NotFound -> PlaylistNotFound(Routes.MusicPlaylists)
        is MusicState.LoadingFailed -> ListPageError("Playlist", "Couldn't load this playlist", hasBackButton = true, state.onRetry)
        is MusicState.Loaded -> MusicPlaylistPage(model, state.content)
    }
}

@Composable
private fun MusicPlaylistPage(
    model: MusicPlaylistScreenModel,
    content: MusicPlaylistResponse,
) {
    val name = content.playlist.name
    val menu = rememberContextMenuState()
    var isRenaming by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    var isLeaving by remember { mutableStateOf(false) }
    Div({ classes("as-list-page") }) {
        ListHeader(
            title = name,
            details = listOfNotNull(content.summary(), model.sharing.label).joinToString(" · "),
            posterIds = content.tracks.mapNotNull(MusicTrack::coverId).distinct(),
            icon = PLAYLIST_ICON,
        ) {
            PlayTracksButtons(content.tracks)
            OverflowMenu(
                model.sharing.menuItems(
                    onRename = { isRenaming = true },
                    onDelete = { isDeleting = true },
                    onLeave = { isLeaving = true },
                ),
            )
        }
        Div({ classes("as-list-body") }) {
            if (content.tracks.isEmpty()) {
                EmptyState(
                    icon = PLAYLIST_ICON,
                    title = "This playlist is empty",
                    body = "Open an album and choose \"Add to playlist\" in a track's menu.".takeIf { model.sharing.canEdit },
                )
            } else {
                PlaylistTracks(model, content.tracks, menu)
            }
        }
    }
    menu.Render()
    if (isRenaming) PlaylistNameDialog("Rename playlist", "Rename", model.onRename, onClose = { isRenaming = false }, name = name)
    if (isDeleting) DeletePlaylistDialog(name, model.onDelete, onClose = { isDeleting = false })
    if (isLeaving) LeavePlaylistDialog(name, model.sharing.onLeave, onClose = { isLeaving = false })
    model.sharing.people?.let { PlaylistPeopleDialog(it) }
    AddToMusicPlaylist(model.adding)
    MixMessage(model.mix)
    TitleFilesDialog(model.files)
}

@Composable
private fun PlaylistTracks(
    model: MusicPlaylistScreenModel,
    tracks: List<MusicTrack>,
    menu: ContextMenuState,
) {
    val player = LocalMusicPlayer.current
    val toaster = LocalToaster.current
    val router = Router.current
    var movedId by remember { mutableStateOf<MetadataId?>(null) }
    Ol({ classes("as-music-tracks") }) {
        tracks.forEachIndexed { index, track ->
            key(track.id) {
                TrackRow(
                    track = track,
                    subtitle = "${track.artist} · ${track.album}",
                    number = index + 1,
                    options = {
                        MusicMenuButton(track.title, menu, place = index, isMoved = track.id == movedId) {
                            val changes = if (model.sharing.canEdit) playlistEdits(index, tracks.size) else emptyList()
                            val edits = changes.map { MediaCardAction.EditPlaylist(track.id, it) }
                            val editItems = edits.toMenu { action ->
                                movedId = track.id
                                model.onEdit(track.id, (action as MediaCardAction.EditPlaylist).edit)
                            }
                            listOf(
                                player.queueItems(listOf(track), toaster) + model.mix.menuItem(track.id, player) +
                                    model.adding.menuItem(track.id),
                                listOf(
                                    ContextMenuItem.action("Go to album", icon = "bi-disc") { router.navigate("/album/${track.albumId}") },
                                    model.files.menuItem(ManagedTitle(track.id, MediaType.MUSIC_TRACK, track.title, track.artist)),
                                ),
                                editItems,
                            ).joinGroups()
                        }
                    },
                    onPlay = { player.play(tracks, index) },
                )
            }
        }
    }
}

/** Plays all [tracks], next to an [options] button. */
@Composable
internal fun MusicActions(
    tracks: List<MusicTrack>,
    options: @Composable () -> Unit,
) {
    Div({ classes("as-music-actions") }) {
        PlayTracksButtons(tracks)
        options()
    }
}

@Composable
private fun PlayTracksButtons(tracks: List<MusicTrack>) {
    if (tracks.isEmpty()) return
    val player = LocalMusicPlayer.current
    PlayAllButton("Play") { player.play(tracks) }
    Button({
        classes("as-btn-secondary")
        attr("type", "button")
        onClick { player.shuffle(tracks) }
    }) {
        BiIcon("bi-shuffle")
        Text("Shuffle")
    }
}

internal fun AddToMusicPlaylistModel.menuItem(id: MetadataId) =
    ContextMenuItem.action("Add to playlist", icon = PLAYLIST_ICON) { onAdd(id) }

/** Shows the choice of a playlist, and then how it went. */
@Composable
internal fun AddToMusicPlaylist(model: AddToMusicPlaylistModel) {
    val toaster = LocalToaster.current
    model.picker?.let { PlaylistPicker(it) }
    LaunchedEffect(model.feedback) {
        val feedback = model.feedback ?: return@LaunchedEffect
        toaster.show(feedback, link = null)
        model.onFeedbackShown()
    }
}
