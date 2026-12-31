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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.Genre
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicTrack
import anystream.models.asFriendlyString
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.music.albumCountLabel
import anystream.presentation.music.discs
import anystream.ui.components.BackButton
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.RoundIconButton
import anystream.ui.components.SectionHeader
import anystream.ui.manage.TitleOptionSheets
import anystream.ui.manage.TitleOptionsMenu
import anystream.ui.manage.TitleRatings
import anystream.ui.manage.menuGroup
import anystream.ui.manage.message
import anystream.ui.media.ExpandableText
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.TitleBar
import anystream.ui.media.fadesIn
import anystream.ui.media.isScrolledPast
import anystream.ui.media.rememberShareAction
import anystream.ui.media.titleBarHeight
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusInside
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.playsWithKey
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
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
) {
    var message by remember { mutableStateOf<String?>(null) }

    fun options(
        title: ManagedTitle,
        tracks: List<MusicTrack>,
        download: MenuAction? = null,
    ): MenuGroup {
        val playNext = MenuAction("Play next", Icons.AutoMirrored.Rounded.PlaylistPlay) {
            onPlayNext(tracks)
            message = "Playing next"
        }
        val addToQueue = MenuAction("Add to queue", Icons.AutoMirrored.Rounded.QueueMusic) {
            onAddToQueue(tracks)
            message = "Added to queue"
        }
        val playMix = MenuAction("Play mix", Icons.Rounded.GraphicEq) { model.mix.onPlay(title.id) { onPlay(it, 0) } }
        val addToPlaylist = addToPlaylist { model.adding.onAdd(title.id) }
        val playing = if (tracks.isEmpty()) listOf(addToPlaylist) else listOf(playNext, addToQueue, playMix, addToPlaylist)
        return MenuGroup(playing + listOfNotNull(download))
    }

    Box(modifier.fillMaxSize()) {
        CoverPage(model.state, "album", title = { it.album.title }, onBackClick) { content ->
            item(key = "album") {
                AlbumHeader(
                    content = content,
                    onPlay = onPlay,
                    onShuffle = onShuffle,
                    onArtistClick = onArtistClick,
                    options = {
                        val managed = content.album.managed
                        val first = options(managed, content.tracks, model.download.headerMenuAction())
                        TitleOptionsMenu(managed, model.options, first, onMessage = { message = it })
                    },
                    model = model,
                )
            }
            content.overview?.let { overview ->
                item(key = "overview") {
                    ExpandableText(overview, Modifier.padding(horizontal = screenMargin, vertical = Space.xs), isAlwaysReachable = true)
                }
            }
            content.discs().forEach { (disc, tracks) ->
                if (disc != null) {
                    item(key = "disc $disc", contentType = "disc") { SectionHeader("Disc $disc") }
                }
                items(tracks, key = { it.id.value }, contentType = { "track" }) { track ->
                    TrackRow(
                        track = track,
                        isPlaying = track.mediaLinkId == playingId,
                        showsArtist = track.artist != content.album.artist,
                        onClick = { onPlay(content.tracks, content.tracks.indexOf(track)) },
                    ) {
                        val managed = track.managed
                        val groups = listOf(
                            options(managed, listOf(track)),
                            model.options.menuGroup(managed),
                            model.options.management.menuGroup(managed),
                        )
                        MusicMenu(track.title, groups)
                    }
                }
            }
        }
        AddToMusicPlaylist(model.adding)
        MusicMessage(message, onDismiss = { message = null })
        MusicMessage(model.download?.message, onDismiss = { model.download?.onMessageShown() })
        MusicMessage(model.mix.message, model.mix.onMessageShown)
        TitleOptionSheets(model.options)
        MusicMessage(model.options.message, model.options.onFeedbackShown)
    }
}

private val MusicAlbum.managed get() = ManagedTitle(id, MediaType.MUSIC_ALBUM, title, artist)
internal val MusicTrack.managed get() = ManagedTitle(id, MediaType.MUSIC_TRACK, title, artist)

internal fun addToPlaylist(onClick: () -> Unit) = MenuAction("Add to playlist", Icons.AutoMirrored.Rounded.PlaylistAdd, onClick = onClick)

@Composable
internal fun ArtistScreen(
    model: ArtistScreenModel,
    onAlbumClick: (MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayMix: (tracks: List<MusicTrack>) -> Unit = {},
) {
    val content = (model.state as? MusicState.Loaded)?.content
    val hadSkeleton = remember { content == null }
    val gridState = rememberLazyGridState()
    val grid = remember { FocusRequester() }
    var message by remember { mutableStateOf<String?>(null) }
    Box(modifier.fillMaxSize()) {
        MusicDetails(
            state = model.state,
            name = "artist",
            onBackClick = onBackClick,
            header = { Spacer(Modifier.height(titleBarHeight)) },
            loading = { LoadingCovers() },
        ) { artist ->
            CoverGrid(Modifier.fadesIn(hadSkeleton).focusRequester(grid), gridState) {
                item(key = "artist", span = { GridItemSpan(maxLineSpan) }) {
                    ArtistHeader(artist, model, onPlayMix, onMessage = {
                        message =
                            it
                    })
                }
                artist.overview?.let { overview ->
                    item(key = "overview", span = { GridItemSpan(maxLineSpan) }) { ExpandableText(overview, isAlwaysReachable = true) }
                }
                albumItems(artist.albums, onAlbumClick, subtitle = { it.year?.toString() })
            }
        }
        TitleBar(
            title = content?.artist?.name.orEmpty(),
            isCollapsed = gridState.isScrolledPast(coverTitleOffset - Space.xxl),
            content = grid.takeIf { content != null },
            onBackClick = onBackClick,
        )
        AddToMusicPlaylist(model.adding)
        MusicMessage(message, onDismiss = { message = null })
        MusicMessage(model.mix.message, model.mix.onMessageShown)
        TitleOptionSheets(model.options)
        MusicMessage(model.options.message, model.options.onFeedbackShown)
    }
}

@Composable
private fun ArtistHeader(
    content: MusicArtistResponse,
    model: ArtistScreenModel,
    onPlayMix: (tracks: List<MusicTrack>) -> Unit,
    onMessage: (String) -> Unit,
) {
    val artist = content.artist
    CoverHeader(
        coverId = artist.coverId,
        title = artist.name,
        emptyIcon = Icons.Rounded.Person,
        isRound = true,
        hasMargins = false,
    ) { textAlign ->
        Text(albumCountLabel(content.albums.size), color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium)
        content.pictureCredit?.let {
            Text("Photo: $it", color = SecondaryTextColor, style = MaterialTheme.typography.bodySmall, textAlign = textAlign)
        }
        Row(
            modifier = Modifier.padding(top = Space.s),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Disabled, it would lose the focus of a remote control.
            HeaderButton(
                label = "Play mix",
                icon = Icons.Rounded.GraphicEq,
                onClick = { if (!model.mix.isLoading) model.mix.onPlay(artist.id, onPlayMix) },
            )
            RoundIconButton(
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                label = "Add to playlist",
                onClick = { model.adding.onAdd(artist.id) },
                isFilled = false,
            )
            val managed = ManagedTitle(artist.id, MediaType.MUSIC_ARTIST, artist.name)
            val share = rememberShareAction(artist.name, model.options.shareUrl, onMessage)
            MusicMenu(artist.name, listOf(MenuGroup(share?.menuAction()), model.options.management.menuGroup(managed)))
        }
    }
}

/**
 * @param name what is loaded, for messages.
 * @param loading has the shape of the [content].
 */
@Composable
internal fun <T> MusicDetails(
    state: MusicState<T>,
    name: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable ColumnScope.() -> Unit = { BackButton(onClick = onBackClick) },
    loading: @Composable () -> Unit = { CoverPageSkeleton(coverRatio = 1f) },
    content: @Composable (T) -> Unit,
) {
    Column(modifier.fillMaxSize()) {
        header()
        when (state) {
            is MusicState.Loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { content(state.content) }
            is MusicState.LoadingFailed -> ErrorState("Couldn't load this $name.", state.onRetry)
            MusicState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { loading() }
            MusicState.NotFound -> EmptyState("This $name isn't in your library anymore.", Icons.Rounded.SearchOff)
        }
    }
}

@Composable
private fun AlbumHeader(
    content: MusicAlbumResponse,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
    onShuffle: (tracks: List<MusicTrack>) -> Unit,
    onArtistClick: (MetadataId) -> Unit,
    options: @Composable () -> Unit,
    model: AlbumScreenModel,
) {
    val download = model.download
    val album = content.album
    val hasTracks = content.tracks.isNotEmpty()
    CoverHeader(
        coverId = album.coverId,
        title = album.title,
        modifier = Modifier.playsWithKey({ onPlay(content.tracks, 0) }.takeIf { hasTracks }),
    ) { textAlign ->
        HeaderLink(album.artist, onClick = { onArtistClick(album.artistId) })
        Text(content.summary(), color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium, textAlign = textAlign)
        TitleRatings(album.title, model.options, if (textAlign == TextAlign.Center) Alignment.CenterHorizontally else Alignment.Start)
        MusicActions(content.tracks, onPlay, onShuffle, Modifier.padding(top = Space.s)) {
            HeaderDownload(download)
            options()
        }
        HeaderDownloadState(download)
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
    val color = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusInside()
            .playsWithKey(onClick)
            .focusShape(Corners.small)
            .clickable(onClickLabel = "Play", role = Role.Button, onClick = onClick)
            .semantics { selected = isPlaying }
            .heightIn(min = 48.dp)
            // The button at the end has room around its icon.
            .padding(start = screenMargin, top = Space.xxs, end = screenEndMargin - Space.s, bottom = Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp)) {
            if (isPlaying) {
                Icon(Icons.Rounded.GraphicEq, contentDescription = "Playing", tint = color, modifier = Modifier.size(20.dp))
            } else {
                Text(
                    text = number?.toString().orEmpty(),
                    color = SecondaryTextColor,
                    modifier = Modifier.semantics { number?.let { contentDescription = "Track $it" } },
                )
            }
        }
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
        if (track.duration > Duration.ZERO) {
            Text(track.duration.formatted(), color = SecondaryTextColor, style = MaterialTheme.typography.bodySmall)
        }
        options()
    }
}
