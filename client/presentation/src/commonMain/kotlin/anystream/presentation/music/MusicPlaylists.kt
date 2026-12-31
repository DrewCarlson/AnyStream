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
package anystream.presentation.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.downloads.Downloads
import anystream.client.downloads.toAudioDownload
import anystream.client.util.CommandFeedback
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicTrack
import anystream.models.asFriendlyString
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.downloads.AudioDownloadModel
import anystream.presentation.downloads.produceAudioDownload
import anystream.presentation.manage.TitleFiles
import anystream.presentation.manage.produceTitleFiles
import anystream.presentation.media.PlaylistEdit
import anystream.presentation.playlist.ListEdits
import anystream.presentation.playlist.PlaylistChangesEffect
import anystream.presentation.playlist.PlaylistPickerModel
import anystream.presentation.playlist.PlaylistSharingModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.playlist.PlaylistsScreenProps
import anystream.presentation.playlist.edit
import anystream.presentation.playlist.producePlaylistPicker
import anystream.presentation.playlist.producePlaylistSharing
import anystream.presentation.playlist.producePlaylists
import anystream.presentation.playlist.with
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.time.Duration

data class MusicPlaylistsScreenModel(
    val playlists: PlaylistsScreenModel,
) : ScreenModel

data class MusicPlaylistScreenModel(
    val state: MusicState<MusicPlaylistResponse>,
    val onEdit: (trackId: MetadataId, edit: PlaylistEdit) -> Unit = { _, _ -> },
    val onRename: (name: String) -> Unit = {},
    val onDelete: () -> Unit = {},
    /** Null when it can't be downloaded. */
    val download: AudioDownloadModel? = null,
    val sharing: PlaylistSharingModel = PlaylistSharingModel(),
    /** To another playlist. */
    val adding: AddToMusicPlaylistModel = AddToMusicPlaylistModel(),
    val mix: MusicMixModel = MusicMixModel(),
    /** Of its tracks. */
    val files: TitleFiles = TitleFiles(),
    /** Something that failed. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
) : ScreenModel

data class MusicPlaylistScreenProps(
    val playlistId: UserListId,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onDeleted: () -> Unit = {},
    val onDownloadsClicked: () -> Unit = {},
)

/** Lets the user add a track, album or artist to a playlist. */
data class AddToMusicPlaylistModel(
    val onAdd: (MetadataId) -> Unit = {},
    /** Null while nothing is added. */
    val picker: PlaylistPickerModel? = null,
    /** How it went. */
    val feedback: CommandFeedback? = null,
    val onFeedbackShown: () -> Unit = {},
)

@SingleIn(AppScope::class)
@Inject
class MusicPlaylistsScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<PlaylistsScreenProps, MusicPlaylistsScreenModel> {
    @Composable
    override fun model(props: PlaylistsScreenProps) = MusicPlaylistsScreenModel(producePlaylists(client, client.musicPlaylists))
}

@SingleIn(AppScope::class)
@Inject
class MusicPlaylistScreenPresenter(
    private val client: AnyStreamClient,
    private val downloads: Downloads? = null,
) : Presenter<MusicPlaylistScreenProps, MusicPlaylistScreenModel> {
    @Composable
    override fun model(props: MusicPlaylistScreenProps): MusicPlaylistScreenModel = key(props.playlistId) { producePlaylist(props) }

    @Composable
    private fun producePlaylist(props: MusicPlaylistScreenProps): MusicPlaylistScreenModel {
        val id = props.playlistId
        val scope = rememberCoroutineScope()
        val edits = remember { ListEdits<MusicPlaylistResponse>(scope, "Couldn't update the playlist.") }
        var changes by remember { mutableIntStateOf(0) }
        PlaylistChangesEffect(client, id) { changes += 1 }
        val state = loadDetails(client, id, props.lastLoaded, libraryId = { null }, revision = edits.settled + changes) {
            client.musicPlaylists.get(id).also { if (!edits.isPending) edits.edited = null }
        }
        val loaded = (state as? MusicState.Loaded)?.content ?: return MusicPlaylistScreenModel(state)
        val shown = edits.edited ?: loaded
        return MusicPlaylistScreenModel(
            state = MusicState.Loaded(shown),
            onEdit = { trackId, edit ->
                edits.edit(client.musicPlaylists, id, shown.tracks, trackId, edit, MusicTrack::id) { shown.with(tracks = it) }
            },
            onRename = { name -> edits.submit(shown.with(name = name)) { client.musicPlaylists.rename(id, name) } },
            onDelete = {
                scope.launch {
                    try {
                        client.musicPlaylists.delete(id)
                        props.onDeleted()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        edits.message = "Couldn't delete the playlist."
                    }
                }
            },
            download = produceAudioDownload(downloads, shown.toAudioDownload(), props.onDownloadsClicked),
            sharing = producePlaylistSharing(
                client = client,
                playlist = shown.playlist,
                onLeft = props.onDeleted,
                onFailure = { edits.message = it },
            ),
            adding = produceAddToMusicPlaylist(client),
            mix = produceMusicMix(client),
            files = produceTitleFiles(client),
            message = edits.message,
            onMessageShown = { edits.message = null },
        )
    }
}

/** How many tracks there are, and how long they play. */
fun MusicPlaylistResponse.summary(): String {
    val length = tracks.fold(Duration.ZERO) { sum, track -> sum + track.duration }
    return listOfNotNull(
        if (tracks.size == 1) "1 track" else "${tracks.size} tracks",
        length.asFriendlyString().ifBlank { null },
    ).joinToString(" · ")
}

@Composable
fun produceAddToMusicPlaylist(client: AnyStreamClient): AddToMusicPlaylistModel {
    var addedId by remember { mutableStateOf<MetadataId?>(null) }
    var feedback by remember { mutableStateOf<CommandFeedback?>(null) }
    val picker = addedId?.let { id ->
        producePlaylistPicker(
            playlists = client.musicPlaylists,
            mediaId = id,
            isOpen = true,
            onDismiss = { addedId = null },
            onFeedback = { feedback = it },
            titlesName = "tracks",
        )
    }
    return AddToMusicPlaylistModel(
        onAdd = { addedId = it },
        picker = picker,
        feedback = feedback,
        onFeedbackShown = { feedback = null },
    )
}

private fun MusicPlaylistResponse.with(
    name: String = playlist.name,
    tracks: List<MusicTrack> = this.tracks,
) = MusicPlaylistResponse(playlist.with(name, tracks.size), tracks)
