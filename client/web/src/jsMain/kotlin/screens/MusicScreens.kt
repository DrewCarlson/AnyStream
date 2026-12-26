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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.ContextMenuState
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.PosterCard
import anystream.components.media.ManagementDialogs
import anystream.components.media.MediaBackButton
import anystream.components.media.MediaPageError
import anystream.components.media.MediaPageLoading
import anystream.components.media.menuItems
import anystream.components.rememberContextMenuState
import anystream.components.show
import anystream.models.Genre
import anystream.models.MediaType
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicArtist
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicTrack
import anystream.models.asFriendlyString
import anystream.music.Cover
import anystream.music.LocalMusicPlayer
import anystream.music.MixMessage
import anystream.music.MusicMenuButton
import anystream.music.PlayMixButton
import anystream.music.RowNumber
import anystream.music.menuItem
import anystream.music.queueItems
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.manage.ManagementModel
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.music.albumCountLabel
import anystream.presentation.music.discs
import anystream.util.formatted
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration

@Composable
internal fun AlbumScreen(model: AlbumScreenModel) {
    val menu = rememberContextMenuState()
    MusicPage(model.state, "album") { AlbumPage(it, menu, model) }
    menu.Render()
    AddToMusicPlaylist(model.adding)
    MixMessage(model.mix)
    Management(model.management)
}

@Composable
internal fun ArtistScreen(model: ArtistScreenModel) {
    val menu = rememberContextMenuState()
    MusicPage(model.state, "artist") { ArtistPage(it, menu, model) }
    menu.Render()
    AddToMusicPlaylist(model.adding)
    MixMessage(model.mix)
    Management(model.management)
}

/** What was opened from a menu, and how it went. */
@Composable
private fun Management(model: ManagementModel) {
    val toaster = LocalToaster.current
    LaunchedEffect(model.feedback) {
        toaster.show(model.feedback ?: return@LaunchedEffect)
        model.onFeedbackShown()
    }
    ManagementDialogs(model)
}

@Composable
internal fun <T> MusicPage(
    state: MusicState<T>,
    name: String,
    content: @Composable (T) -> Unit,
) {
    when (state) {
        MusicState.Loading -> {
            MediaPageLoading("Loading $name")
        }

        MusicState.NotFound -> {
            val title = "${name.replaceFirstChar(Char::titlecaseChar)} not found"
            MediaPageError(title, "This $name is no longer in your library.", onRetry = null)
        }

        is MusicState.LoadingFailed -> {
            MediaPageError("Couldn't load this $name", "Check your connection and try again.", state.onRetry)
        }

        is MusicState.Loaded -> {
            Div({ classes("as-media-page", "as-media-page-plain") }) { content(state.content) }
        }
    }
}

@Composable
private fun AlbumPage(
    content: MusicAlbumResponse,
    menu: ContextMenuState,
    model: AlbumScreenModel,
) {
    val player = LocalMusicPlayer.current
    val toaster = LocalToaster.current
    val album = content.album
    Section({ classes("as-media-hero") }) {
        MediaBackButton()
        Div({ classes("as-music-header") }) {
            Cover(album.coverId, 600)
            Div {
                H1 { Text(album.title) }
                CardLink("/artist/${album.artistId}", { classes("as-music-artist") }) { Text(album.artist) }
                P({ classes("as-media-muted") }) { Text(content.summary()) }
                MusicActions(content.tracks) {
                    OverflowMenu(
                        listOf(
                            player.queueItems(content.tracks, toaster) + model.mix.menuItem(album.id, player),
                            listOf(model.adding.menuItem(album.id)),
                            model.management.menuItems(ManagedTitle(album.id, MediaType.MUSIC_ALBUM, album.title, album.artist)),
                        ),
                    )
                }
            }
        }
    }
    Div({ classes("as-person-titles") }) {
        content.discs().forEach { (disc, tracks) ->
            if (disc != null) H2({ classes("as-media-section-title") }) { Text("Disc $disc") }
            Ol({ classes("as-music-tracks") }) {
                tracks.forEach { track ->
                    TrackRow(
                        track = track,
                        subtitle = track.artist.takeIf { it != album.artist },
                        options = {
                            MusicMenuButton(track.title, menu) {
                                val managed = ManagedTitle(track.id, MediaType.MUSIC_TRACK, track.title, track.artist)
                                player.queueItems(listOf(track), toaster) + model.mix.menuItem(track.id, player) +
                                    model.adding.menuItem(track.id) + model.management.menuItems(managed)
                            }
                        },
                        onPlay = { player.play(content.tracks, content.tracks.indexOf(track)) },
                    )
                }
            }
        }
        content.overview?.let { About(it) }
    }
}

@Composable
private fun About(text: String) {
    H2({ classes("as-media-section-title") }) { Text("About") }
    P({ classes("as-media-overview", "as-book-description") }) { Text(text) }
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
    subtitle: String?,
    number: Int? = track.number,
    options: @Composable () -> Unit = {},
    onPlay: () -> Unit,
) {
    val isCurrent = LocalMusicPlayer.current.queue
        ?.current
        ?.id == track.id
    Li({ classes("as-music-item") }) {
        Button({
            classes("as-music-row")
            attr("type", "button")
            attr("aria-label", listOfNotNull("Play ${track.title}", subtitle).joinToString(", "))
            if (isCurrent) attr("aria-current", "true")
            onClick { onPlay() }
        }) {
            RowNumber(number?.toString().orEmpty())
            Span({ classes("as-music-names") }) {
                Span({ classes("as-music-title") }) { Text(track.title) }
                if (subtitle != null) Span({ classes("as-music-muted") }) { Text(subtitle) }
            }
            if (track.duration > Duration.ZERO) Span({ classes("as-music-muted") }) { Text(track.duration.formatted()) }
        }
        options()
    }
}

@Composable
private fun ArtistPage(
    content: MusicArtistResponse,
    menu: ContextMenuState,
    model: ArtistScreenModel,
) {
    Section({ classes("as-media-hero") }) {
        MediaBackButton()
        Div({ classes("as-music-header", "is-artist") }) {
            Cover(content.artist.coverId, 600)
            Div {
                H1 { Text(content.artist.name) }
                P({ classes("as-media-muted") }) { Text(albumCountLabel(content.albums.size)) }
                content.pictureCredit?.let { P({ classes("as-media-muted", "as-picture-credit") }) { Text("Photo: $it") } }
                Div({ classes("as-music-actions") }) {
                    PlayMixButton(model.mix, content.artist.id)
                    OverflowMenu(
                        listOf(
                            listOf(model.adding.menuItem(content.artist.id)),
                            model.management.menuItems(ManagedTitle(content.artist.id, MediaType.MUSIC_ARTIST, content.artist.name)),
                        ),
                    )
                }
            }
        }
    }
    Div({ classes("as-person-titles") }) {
        H2({ classes("as-media-section-title") }) { Text("Albums") }
        Div({ classes("as-poster-grid") }) {
            content.albums.forEach { AlbumCard(it, menu, subtitle = it.year?.toString() ?: "\u00A0") }
        }
        content.overview?.let { About(it) }
    }
}

@Composable
internal fun AlbumCard(
    album: MusicAlbum,
    menu: ContextMenuState,
    subtitle: String = album.artist,
) {
    PosterCard(
        title = album.title,
        url = "/album/${album.id}",
        images = listOfNotNull(album.coverId?.let(::CardImage)),
        menu = menu,
        subtitle = subtitle,
        isSquare = true,
    )
}

@Composable
internal fun ArtistCard(
    artist: MusicArtist,
    menu: ContextMenuState,
) {
    PosterCard(
        title = artist.name,
        url = "/artist/${artist.id}",
        images = listOfNotNull(artist.coverId?.let(::CardImage)),
        menu = menu,
        subtitle = albumCountLabel(artist.albumCount),
        isSquare = true,
    )
}
