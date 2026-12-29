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
package anystream.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import anystream.components.CardImage
import anystream.components.ContextMenuItem
import anystream.components.ContextMenuState
import anystream.components.LocalToaster
import anystream.components.MediaShelf
import anystream.components.PosterCard
import anystream.components.SectionHeader
import anystream.components.ToastLevel
import anystream.components.media.MediaIcon
import anystream.models.MetadataId
import anystream.models.api.MusicListensResponse
import anystream.presentation.music.MusicMixModel
import anystream.screens.AlbumCard
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.*

/** What the user has listened to, above all albums. */
@Composable
internal fun ListenShelves(
    listens: MusicListensResponse,
    menu: ContextMenuState,
) {
    if (listens.isEmpty()) return
    val player = LocalMusicPlayer.current
    Div({ classes("as-listen-shelves") }) {
        MediaShelf("Recently played", listens.recentAlbums, key = { it.id.value }) { AlbumCard(it, menu) }
        MediaShelf("Most played albums", listens.topAlbums, key = { it.id.value }) { AlbumCard(it, menu) }
        MediaShelf("Most played tracks", listens.topTracks, key = { it.id.value }) { track ->
            PosterCard(
                title = track.title,
                url = "/album/${track.albumId}",
                images = listOfNotNull(track.coverId?.let(::CardImage)),
                menu = menu,
                subtitle = track.artist,
                isSquare = true,
                onPlay = { player.play(listens.topTracks, listens.topTracks.indexOf(track)) },
            )
        }
        Div({ classes("as-shelf") }) { SectionHeader("All albums") }
    }
}

internal fun MusicMixModel.menuItem(
    from: MetadataId,
    player: MusicPlayer,
) = ContextMenuItem.action("Play mix", icon = "bi-soundwave") { onPlay(from) { player.play(it) } }

@Composable
internal fun PlayMixButton(
    mix: MusicMixModel,
    from: MetadataId,
) {
    val player = LocalMusicPlayer.current
    Button({
        classes("as-btn-primary")
        attr("type", "button")
        if (mix.isLoading) disabled()
        onClick { mix.onPlay(from) { player.play(it) } }
    }) {
        MediaIcon("soundwave")
        Text(" Play mix")
    }
}

/** Tells when there is no mix. */
@Composable
internal fun MixMessage(mix: MusicMixModel) {
    val toaster = LocalToaster.current
    LaunchedEffect(mix.message) {
        val message = mix.message ?: return@LaunchedEffect
        toaster.show(message, ToastLevel.Error)
        mix.onMessageShown()
    }
}
