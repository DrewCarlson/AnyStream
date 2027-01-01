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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicListensResponse
import anystream.models.api.MusicTrack
import anystream.ui.components.PosterCard
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.windowSize

/** What the user has listened to, above all albums. */
@Composable
internal fun ListenShelves(
    listens: MusicListensResponse,
    onAlbumClick: (MetadataId) -> Unit,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
) {
    if (listens.isEmpty()) return
    val width = windowSize.posterWidth

    // The shelves can fill the viewport before the grid creates its first album.
    fun LazyListScope.albums(
        albums: List<MusicAlbum>,
        firstRow: Boolean,
    ) = itemsIndexed(albums, key = { _, album -> album.id.value }) { index, album ->
        AlbumCard(album, onAlbumClick, width = width, isFirst = firstRow && index == 0)
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (listens.recentAlbums.isNotEmpty()) {
            Shelf("Recently played") { albums(listens.recentAlbums, firstRow = true) }
        }
        if (listens.topAlbums.isNotEmpty()) {
            Shelf("Most played albums") {
                albums(listens.topAlbums, firstRow = listens.recentAlbums.isEmpty())
            }
        }
        if (listens.topTracks.isNotEmpty()) {
            Shelf("Most played tracks") {
                itemsIndexed(listens.topTracks, key = { _, track -> track.id.value }) { index, track ->
                    PosterCard(
                        title = track.title,
                        mediaId = track.coverId ?: track.albumId,
                        onClick = { onPlay(listens.topTracks, index) },
                        onPlayClick = null,
                        onClickLabel = "Play",
                        aspectRatio = 1f,
                        width = width,
                        subtitle = track.artist,
                        isFirst = index == 0 && listens.recentAlbums.isEmpty() && listens.topAlbums.isEmpty(),
                    )
                }
            }
        }
        ShelfTitle("All albums")
    }
}

@Composable
private fun Shelf(
    title: String,
    cards: LazyListScope.() -> Unit,
) {
    Column {
        ShelfTitle(title)
        LazyRow(
            modifier = Modifier.keepsFocusInside().focusRestorer(),
            horizontalArrangement = Arrangement.spacedBy(windowSize.cardSpacing),
            content = cards,
        )
    }
}

@Composable
private fun ShelfTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(vertical = 8.dp).semantics { heading() },
    )
}
