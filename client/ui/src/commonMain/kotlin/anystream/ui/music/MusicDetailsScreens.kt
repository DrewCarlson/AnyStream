/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.Genre
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicTrack
import anystream.models.asFriendlyString
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.music.albumCountLabel
import anystream.presentation.music.discs
import anystream.ui.components.BackButton
import anystream.ui.components.MediaImage
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.contentWidth
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusInside
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.util.formatted
import kotlin.time.Duration

/** @param playingId the file that is playing, it is highlighted. */
@Composable
internal fun AlbumScreen(
    model: AlbumScreenModel,
    playingId: MediaLinkId?,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
    onShuffle: (tracks: List<MusicTrack>) -> Unit,
    onArtistClick: (MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayNext: (tracks: List<MusicTrack>) -> Unit = {},
    onAddToQueue: (tracks: List<MusicTrack>) -> Unit = {},
) = MusicDetails(model.state, "album", onBackClick, modifier) { content ->
    var message by remember { mutableStateOf<String?>(null) }

    fun options(
        id: MetadataId,
        tracks: List<MusicTrack>,
    ): List<Pair<String, () -> Unit>> {
        val playNext = "Play next" to {
            onPlayNext(tracks)
            message = "Plays next"
        }
        val addToQueue = "Add to queue" to {
            onAddToQueue(tracks)
            message = "Added to the queue"
        }
        val addToPlaylist = "Add to playlist" to { model.adding.onAdd(id) }
        val playMix = "Play mix" to { model.mix.onPlay(id) { onPlay(it, 0) } }
        return if (tracks.isEmpty()) listOf(addToPlaylist) else listOf(playNext, addToQueue, playMix, addToPlaylist)
    }

    LazyColumn(
        modifier = Modifier.contentWidth(),
        contentPadding = PaddingValues(bottom = 24.dp + navigationBarHeight()),
    ) {
        item(key = "album") {
            AlbumHeader(
                content = content,
                onPlay = onPlay,
                onShuffle = onShuffle,
                onArtistClick = onArtistClick,
                options = options(content.album.id, content.tracks),
            )
        }
        content.discs().forEach { (disc, tracks) ->
            if (disc != null) {
                item(key = "disc $disc") {
                    Text(
                        text = "Disc $disc",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                    )
                }
            }
            itemsIndexed(tracks, key = { _, track -> track.id.value }) { _, track ->
                TrackRow(
                    track = track,
                    isPlaying = track.mediaLinkId == playingId,
                    showsArtist = track.artist != content.album.artist,
                    onClick = { onPlay(content.tracks, content.tracks.indexOf(track)) },
                ) {
                    MusicOptions(track.title, options(track.id, listOf(track)))
                }
            }
        }
    }
    AddToMusicPlaylist(model.adding)
    MusicMessage(message, onDismiss = { message = null })
    MusicMessage(model.mix.message, model.mix.onMessageShown)
}

@Composable
internal fun ArtistScreen(
    model: ArtistScreenModel,
    onAlbumClick: (MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayMix: (tracks: List<MusicTrack>) -> Unit = {},
) = MusicDetails(model.state, "artist", onBackClick, modifier) { content: MusicArtistResponse ->
    CoverGrid(modifier = Modifier.contentWidth()) {
        item(key = "artist", span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = content.artist.name,
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(albumCountLabel(content.albums.size), color = SecondaryTextColor)
                    PlayMixButton(model.mix.isLoading) { model.mix.onPlay(content.artist.id, onPlayMix) }
                }
                MusicOptions(content.artist.name, listOf("Add to playlist" to { model.adding.onAdd(content.artist.id) }))
            }
        }
        albumItems(content.albums, onAlbumClick, subtitle = { it.year?.toString() })
    }
    AddToMusicPlaylist(model.adding)
    MusicMessage(model.mix.message, model.mix.onMessageShown)
}

@Composable
internal fun <T> MusicDetails(
    state: MusicState<T>,
    name: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    Column(modifier.fillMaxSize()) {
        BackButton(onClick = onBackClick)
        when (state) {
            is MusicState.Loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { content(state.content) }
            is MusicState.LoadingFailed -> StatusScreen(message = "Couldn't load this $name.", onRetry = state.onRetry)
            MusicState.Loading -> StatusScreen()
            MusicState.NotFound -> StatusScreen(message = "This $name isn't in your library anymore.")
        }
    }
}

@Composable
private fun AlbumHeader(
    content: MusicAlbumResponse,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
    onShuffle: (tracks: List<MusicTrack>) -> Unit,
    onArtistClick: (MetadataId) -> Unit,
    options: List<Pair<String, () -> Unit>>,
) {
    val album = content.album
    val images = LocalImageProvider.current
    FlowRow(
        modifier = Modifier
            .playsWithKey({ onPlay(content.tracks, 0) }.takeIf { content.tracks.isNotEmpty() })
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        MediaImage(
            urls = remember(album.coverId) { listOfNotNull(album.coverId?.let { images.url("poster", it, 600) }) },
            title = "",
            modifier = Modifier.size(180.dp).clip(RoundedCornerShape(6.dp)),
        )
        Column {
            Text(
                text = album.title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() },
            )
            TextButton(
                onClick = { onArtistClick(album.artistId) },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.keepsFocus(),
            ) {
                Text(album.artist, style = MaterialTheme.typography.titleMedium)
            }
            Text(content.summary(), color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium)
            MusicActions(content.tracks, onPlay, onShuffle) { MusicOptions(album.title, options) }
        }
    }
}

private fun MusicAlbumResponse.summary(): String {
    val length = tracks.fold(Duration.ZERO) { sum, track -> sum + track.duration }
    return listOfNotNull(
        album.year?.toString(),
        if (tracks.size == 1) "1 track" else "${tracks.size} tracks",
        length.asFriendlyString().ifBlank { null },
        genres.joinToString(transform = Genre::name).ifEmpty { null },
    ).joinToString(" · ")
}

@Composable
internal fun TrackRow(
    track: MusicTrack,
    isPlaying: Boolean,
    showsArtist: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    number: Int? = track.number,
    options: @Composable () -> Unit,
) {
    val color = if (isPlaying) MaterialTheme.colorScheme.primary else Color.White
    Row(
        modifier = modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusInside()
            .playsWithKey(onClick)
            .clickable(onClickLabel = "Play", role = Role.Button, onClick = onClick)
            .semantics { selected = isPlaying }
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = number?.toString().orEmpty(),
            textAlign = TextAlign.End,
            color = SecondaryTextColor,
            modifier = Modifier.width(28.dp).semantics { number?.let { contentDescription = "Track $it" } },
        )
        Column(Modifier.weight(1f)) {
            Text(track.title, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (showsArtist) {
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (track.duration > Duration.ZERO) Text(track.duration.formatted(), color = SecondaryTextColor)
        options()
    }
}
