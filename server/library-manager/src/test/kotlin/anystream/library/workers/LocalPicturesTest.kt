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
package anystream.library.workers

import anystream.db.AudiobookFileDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicFile
import anystream.db.MusicFileDao
import anystream.db.MusicTags
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.testing.testPicture
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.LOCAL_IMAGE_PREFIX
import anystream.music.CoverImages
import anystream.music.MusicCoverReader
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes

class LocalPicturesTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val titles by bindForTest({ TestLibrary(db) })
        val musicFiles by bindForTest({ MusicFileDao(db) })
        val coverReader = mockk<MusicCoverReader> { coEvery { read(any()) } returns testPicture() }
        val pictures by bindForTest({
            val covers = CoverImages(MetadataImageStore(fs.getPath("/data"), db), coverReader)
            val audiobooks = AudiobookFileDao(db)
            LocalPictures(MediaLinkDao(db), musicFiles, audiobooks, testLocalArtwork(db, fs), covers, coverReader, fs)
        })

        fun draw(vararg paths: String) =
            paths.forEach { path ->
                val file = fs.getPath(path)
                file.parent.createDirectories()
                file.writeBytes(testPicture())
            }

        suspend fun addFile(
            path: String,
            id: MetadataId,
            showId: MetadataId? = null,
        ) {
            val file = titles.addFile(id, showId)
            db.execute("UPDATE media_link SET file_path = ? WHERE id = ?", path, file.value)
        }

        suspend fun find(id: String) =
            pictures.find(metadataDao.find(MetadataId(id)).shouldNotBeNull()).map {
                it.localPath?.substringAfterLast('/') to it.image.imageType
            }

        suspend fun findPosters(id: String) = find(id).map { (name, type) -> name.also { type shouldBe ImageType.POSTER } }

        test("a movie has the pictures in its folder") {
            titles.addMovie("alien", hasFile = false)
            addFile("/movies/Alien/Alien.mkv", MetadataId("alien"))
            draw("/movies/Alien/poster.jpg", "/movies/Alien/poster2.png", "/movies/Alien/Alien-fanart.jpg", "/movies/Alien/scan.jpg")
            draw("/movies/Alien/extrafanart/1.jpg", "/movies/poster.jpg")
            find("alien") shouldBe listOf(
                "Alien-fanart.jpg" to ImageType.BACKDROP,
                "poster.jpg" to ImageType.POSTER,
                "poster2.png" to ImageType.POSTER,
                "1.jpg" to ImageType.BACKDROP,
            )
        }

        test("in a folder with several movies the names tell whose pictures they are") {
            listOf("alien", "aliens").forEach { id ->
                titles.addMovie(id, hasFile = false)
                addFile("/movies/$id.mkv", MetadataId(id))
            }
            draw("/movies/poster.jpg", "/movies/alien-poster.jpg", "/movies/aliens-poster.jpg")
            findPosters("alien") shouldBe listOf("alien-poster.jpg")
        }

        test("shows, seasons and episodes have their own pictures") {
            val show = titles.addShow("show", mapOf(1 to 1, 2 to 1), hasFile = { _, _ -> false })
            addFile("/tv/Show/Season 1/Show S01E01.mkv", MetadataId("show-s1e1"), show)
            addFile("/tv/Show/Season 2/Show S02E01.mkv", MetadataId("show-s2e1"), show)
            draw("/tv/Show/poster.jpg", "/tv/Show/season02-poster.jpg")
            draw("/tv/Show/Season 1/folder.jpg", "/tv/Show/Season 1/Show S01E01-thumb.jpg")
            findPosters("show") shouldBe listOf("poster.jpg")
            findPosters("show-s1") shouldBe listOf("folder.jpg")
            findPosters("show-s2") shouldBe listOf("season02-poster.jpg")
            findPosters("show-s1e1") shouldBe listOf("Show S01E01-thumb.jpg")
        }

        test("an album has all pictures in its folder and the one in its files") {
            val album = titles.addAlbum("album")
            val track = MediaLinkDao(db).findByRootMetadataIds(listOf(album), ContentAccess.All).single()
            db.execute("UPDATE media_link SET file_path = '/music/album/1.flac' WHERE id = ?", track.id.value)
            val tags = MusicTags(title = "1", artist = "artist", album = "album", hasPicture = true)
            musicFiles.save(MusicFile(track.id, "/music/album", "album", null, "artist", tags))
            draw("/music/album/front.jpg", "/music/album/back.png", "/music/album/1.flac")
            findPosters("album") shouldBe listOf("back.png", "front.jpg", "1.flac")

            val other = titles.addAudiobook("book")
            val file: MediaLinkId = MediaLinkDao(db).findByMetadataId(other, ContentAccess.All).single().id
            db.execute("UPDATE media_link SET file_path = '/music/album/book.m4b' WHERE id = ?", file.value)
            findPosters("album") shouldBe listOf("1.flac")
        }

        test("only pictures of the title are loaded") {
            titles.addMovie("alien", hasFile = false)
            addFile("/movies/Alien/Alien.mkv", MetadataId("alien"))
            draw("/movies/Alien/poster.jpg")
            val movie = metadataDao.find(MetadataId("alien")).shouldNotBeNull()
            val key = pictures
                .find(movie)
                .single()
                .image.remoteUrl
                .removePrefix(LOCAL_IMAGE_PREFIX)
            pictures.load(movie, key)?.mimeType shouldBe "image/jpeg"
            pictures.load(movie, "/movies/Alien/poster.jpg").shouldBeNull()
            pictures.load(movie, "").shouldBeNull()
        }

        test("the pictures that were found are loaded without looking for them again, unless their file changes") {
            titles.addMovie("alien", hasFile = false)
            addFile("/movies/Alien/Alien.mkv", MetadataId("alien"))
            draw("/movies/Alien/poster.jpg", "/movies/Alien/fanart.jpg")
            val movie = metadataDao.find(MetadataId("alien")).shouldNotBeNull()
            val (fanart, poster) = pictures.find(movie).map { it.image.remoteUrl.removePrefix(LOCAL_IMAGE_PREFIX) }
            // Only a search notices this.
            db.execute("DELETE FROM media_link")
            pictures.load(movie, poster).shouldNotBeNull()
            fs.getPath("/movies/Alien/poster.jpg").writeBytes(testPicture() + 0)
            pictures.load(movie, poster).shouldBeNull()
            pictures.load(movie, fanart).shouldBeNull()
        }
    })
