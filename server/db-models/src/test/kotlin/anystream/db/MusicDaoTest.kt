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
package anystream.db

import anystream.models.ContentAccess
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicTrack
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class MusicDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val music by bindForTest({ MusicDao(db, metadataDao, TagsDao(db), MediaLinkDao(db)) })
        val search by bindForTest({ SearchableContentDao(db) })

        fun List<MusicAlbum>.ids() = map { it.id.value }

        test("albums are sorted, filtered and read in pages") {
            library.addAlbum("b", artist = "z", year = 1999)
            library.addAlbum("\u00c0", artist = "y", year = 2001)
            library.addAlbum("c", artist = "Z", year = 1980)
            library.addMovie("movie")
            val id = library.libraryId(MediaKind.MUSIC)

            suspend fun find(
                query: LibraryQuery,
                limit: Int = 0,
                offset: Int = 0,
            ) = music.findAlbums(id, ContentAccess.All, query, limit, offset)

            find(LibraryQuery()).albums.ids() shouldBe listOf("\u00c0", "b", "c")
            find(LibraryQuery(LibrarySort.ARTIST)).albums.ids() shouldBe listOf("\u00c0", "c", "b")
            find(LibraryQuery(LibrarySort.RELEASED)).albums.ids() shouldBe listOf("\u00c0", "b", "c")
            find(LibraryQuery(decade = 1990)).albums.single().run {
                year shouldBe 1999
                artist shouldBe "z"
            }
            val page = find(LibraryQuery(), limit = 1, offset = 1)
            page.albums.ids() shouldBe listOf("b")
            page.total shouldBe 3
            music.findAlbums(library.libraryId(MediaKind.MOVIE), ContentAccess.All).albums.shouldBeEmpty()

            music.findArtists(id, ContentAccess.All, limit = 2).run {
                artists.map { it.name } shouldBe listOf("y", "Z")
                total shouldBe 3
            }
            music.findArtists(id, ContentAccess.All, descending = true).artists.map { it.name } shouldBe listOf("z", "Z", "y")
        }

        test("only what the user can see is found") {
            library.addAlbum("shown", artist = "artist", minAge = 6)
            library.addAlbum("adult", artist = "artist", minAge = 18)
            library.addAlbum("other", artist = "artist", minAge = 6, directory = library.addDirectory(MediaKind.MUSIC))
            library.addAlbum("only-adult", artist = "hidden", minAge = 18)
            val id = library.libraryId(MediaKind.MUSIC)
            val access = ContentAccess(setOf(id), maxAge = 12)

            music.findAlbums(id, access).albums.ids() shouldBe listOf("shown")
            music.findArtists(id, access).artists.map { it.name to it.albumCount } shouldBe listOf("artist" to 1)
            val artist = music.findArtist(MetadataId("artist"), access).shouldNotBeNull()
            artist.albums.ids() shouldBe listOf("shown")
            artist.libraryId shouldBe id
            music.findArtist(MetadataId("hidden"), access).shouldBeNull()
            music.findAlbum(MetadataId("adult"), access).shouldBeNull()
            music.findAlbum(MetadataId("other"), access).shouldBeNull()
            music.findRecentAlbums(10, access).ids() shouldBe listOf("shown")
            music.findTracksById(listOf(MetadataId("adult-1"), MetadataId("shown-1")), access).map { it.id.value } shouldBe
                listOf("shown-1")

            suspend fun find(
                query: String,
                type: MediaType,
            ) = search.search("\"$query\"*", type, 10, access).map { it.value }
            find("hidden", MediaType.MUSIC_ARTIST).shouldBeEmpty()
            find("artist", MediaType.MUSIC_ARTIST) shouldBe listOf("artist")
            // Albums are also found by their artist.
            find("artist", MediaType.MUSIC_ALBUM) shouldBe listOf("shown")
            find("shown", MediaType.MUSIC_TRACK) shouldBe listOf("shown-1")
            find("adult", MediaType.MUSIC_TRACK).shouldBeEmpty()
        }

        test("an artist has the picture that was chosen for it") {
            val album = library.addAlbum("album", artist = "artist")
            val artist = MetadataId("artist")

            suspend fun addPicture(
                id: MetadataId,
                isSelected: Boolean,
            ) = db.execute(
                "INSERT INTO metadata_image (metadata_id, source, image_type, content_hash, fetched_at, selected, credit) " +
                    "VALUES (?, 'user', 'POSTER', ?, 1, ?, 'Bob')",
                id.value,
                id.value,
                isSelected,
            )

            suspend fun find() = music.findArtist(artist, ContentAccess.All).shouldNotBeNull()
            addPicture(album, isSelected = false)
            addPicture(artist, isSelected = false)
            find().let { it.artist.coverId to it.pictureCredit } shouldBe (album to null)
            db.execute("UPDATE metadata_image SET selected = 1 WHERE metadata_id = 'artist'")
            find().let { it.artist.coverId to it.pictureCredit } shouldBe (artist to "Bob")
        }

        test("artists are visible with one of their albums") {
            library.addAlbum("album", artist = "artist", minAge = 12)
            val id = library.libraryId(MediaKind.MUSIC)
            music.findTitle(MetadataId("artist"), ContentAccess(setOf(id), maxAge = 12))?.id shouldBe MetadataId("artist")
            music.findTitle(MetadataId("artist"), ContentAccess(setOf(id), maxAge = 6)).shouldBeNull()
        }

        test("the tracks of an album have their order and their best file") {
            val album = library.addAlbum("album", tracks = 12)
            db.execute("UPDATE metadata SET parent_index = 2 WHERE id = 'album-1'")
            db.execute("UPDATE metadata SET parent_index = 1 WHERE id LIKE 'album-%' AND id != 'album-1'")
            val lossless = library.addFile(MetadataId("album-2"), album, anystream.models.Descriptor.AUDIO, kind = MediaKind.MUSIC)
            db.execute("UPDATE media_link SET size_bytes = 100, lifecycle_state = 'READY' WHERE metadata_id = 'album-2'")
            db.execute("UPDATE media_link SET size_bytes = 900 WHERE id = ?", lossless.value)

            suspend fun tracks(): List<MusicTrack> = music.findAlbum(album, ContentAccess.All).shouldNotBeNull().tracks
            tracks().map { it.id.value } shouldBe (2..12).map { "album-$it" } + "album-1"
            tracks().first().mediaLinkId shouldBe lossless

            db.execute("UPDATE media_link SET missing_since = 1 WHERE id = ?", lossless.value)
            (tracks().first().mediaLinkId == MediaLinkId(lossless.value)) shouldBe false
            db.execute("UPDATE media_link SET missing_since = 1")
            music.findAlbum(album, ContentAccess.All).shouldBeNull()
            music.findArtists(library.libraryId(MediaKind.MUSIC), ContentAccess.All).total shouldBe 0
        }
    })
