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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.presentation.music.albumCountLabel
import anystream.ui.components.PosterCard
import anystream.ui.components.navigationBarHeight
import anystream.ui.util.windowSize

@Composable
internal fun CoverGrid(
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    content: LazyGridScope.() -> Unit,
) {
    val size = windowSize
    LazyVerticalGrid(
        columns = GridCells.Adaptive(size.posterWidth),
        state = state,
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(size.cardSpacing + 4.dp),
        horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp + navigationBarHeight()),
        content = content,
    )
}

internal fun LazyGridScope.albumItems(
    albums: List<MusicAlbum>,
    onAlbumClick: (MetadataId) -> Unit,
    subtitle: (MusicAlbum) -> String? = MusicAlbum::artist,
) = itemsIndexed(albums, key = { _, album -> album.id.value }) { index, album ->
    AlbumCard(album, onAlbumClick, Modifier.animateItem(), isFirst = index == 0, subtitle = subtitle(album))
}

internal fun LazyGridScope.artistItems(
    artists: List<MusicArtist>,
    onArtistClick: (MetadataId) -> Unit,
) = itemsIndexed(artists, key = { _, artist -> artist.id.value }) { index, artist ->
    PosterCard(
        title = artist.name,
        mediaId = artist.coverId ?: artist.id,
        onClick = { onArtistClick(artist.id) },
        onPlayClick = null,
        onClickLabel = "Open artist",
        aspectRatio = 1f,
        width = Dp.Unspecified,
        isFirst = index == 0,
        subtitle = albumCountLabel(artist.albumCount),
        modifier = Modifier.animateItem(),
    )
}

@Composable
internal fun AlbumCard(
    album: MusicAlbum,
    onAlbumClick: (MetadataId) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = Dp.Unspecified,
    isFirst: Boolean = false,
    subtitle: String? = album.artist,
) {
    PosterCard(
        title = album.title,
        mediaId = album.coverId ?: album.id,
        onClick = { onAlbumClick(album.id) },
        onPlayClick = null,
        onClickLabel = "Open album",
        aspectRatio = 1f,
        width = width,
        isFirst = isFirst,
        subtitle = subtitle,
        modifier = modifier,
    )
}
