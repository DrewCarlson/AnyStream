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

import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicListensResponse
import anystream.models.api.MusicTrack
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.ListensRemoval
import anystream.presentation.music.MusicLibraryScreenModel
import anystream.presentation.music.MusicMixModel
import anystream.presentation.music.MusicState
import anystream.ui.ScreenFixture
import anystream.ui.settings.ListensRemovalRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe

private val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist")
private val tracks = listOf("One", "Two").map {
    MusicTrack(MetadataId(it), it, "Artist", album.id, album.title, mediaLinkId = MediaLinkId(it))
}

class MusicListensTest :
    FunSpec({
        fun library(listens: MusicListensResponse) =
            MusicLibraryScreenModel.Loaded(Library(LibraryId("music"), MediaKind.MUSIC, "Music"), albums = listOf(album), listens = listens)

        test("a library starts with what was played") {
            val played = mutableListOf<Int>()
            val model = library(MusicListensResponse(topTracks = tracks))
            ScreenFixture(isTelevision = false, hasTabs = false) {
                MusicLibraryScreen(model, {}, {}, {}, {}, onPlay = { _, index -> played += index })
            }.use { screen ->
                screen.names shouldContain "Most played tracks"
                screen.names shouldContain "All albums"
                screen.names shouldNotContain "Recently played"
                screen.click("Two, Artist")
                played shouldBe listOf(1)
            }
        }

        test("without listens there are only the albums") {
            ScreenFixture(isTelevision = false, hasTabs = false) {
                MusicLibraryScreen(library(MusicListensResponse()), {}, {}, {}, {})
            }.use { it.names shouldNotContain "All albums" }
        }

        test("an artist plays a mix") {
            var from: MetadataId? = null
            var played = emptyList<MusicTrack>()
            val mix = MusicMixModel(
                onPlay = { id, play ->
                    from = id
                    play(tracks)
                },
            )
            val content = MusicArtistResponse(MusicArtist(album.artistId, album.artist, albumCount = 1), listOf(album))
            ScreenFixture(isTelevision = false, hasTabs = false) {
                ArtistScreen(ArtistScreenModel(MusicState.Loaded(content), mix = mix), {}, {}, onPlayMix = { played = it })
            }.use { it.click("Play mix") }
            from shouldBe album.artistId
            played shouldBe tracks
        }

        test("the listening history is only cleared after a question") {
            var removals = 0
            ScreenFixture(isTelevision = false, hasTabs = false) {
                ListensRemovalRow(ListensRemoval(onRemove = { removals += 1 }))
            }.use { screen ->
                screen.click("Clear listening history")
                removals shouldBe 0
                screen.click("Clear")
                removals shouldBe 1
            }
        }
    })
