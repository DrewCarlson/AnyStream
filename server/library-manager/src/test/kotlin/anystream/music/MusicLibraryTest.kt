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
package anystream.music

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.MusicDetails
import anystream.db.MusicDetailsDao
import anystream.db.MusicFileDao
import anystream.db.TagsDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.metadata.core.MetadataImageStore
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText

class MusicLibraryTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val fs by bindFileSystem()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val musicDao by bindForTest({ MusicDao(db, MetadataDao(db), TagsDao(db), mediaLinkDao) })
        val images by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })
        val details by bindForTest({ MusicDetailsDao(db) })
        val tags = mutableMapOf<String, ReadTags>()
        val withPicture = mutableSetOf<String>()
        val readCovers = mutableListOf<String>()
        var coverFailure: Exception? = null
        val library by bindForTest({
            val reader = mockk<MusicTagReader> {
                coEvery { read(any(), any()) } answers {
                    val file = firstArg<Path>()
                    val names = parseNames(secondArg(), file.nameWithoutExtension)
                    tags[file.toString()]?.let { complete(it, names, hasPicture = file.toString() in withPicture) }
                }
            }
            val coverReader = mockk<MusicCoverReader> {
                coEvery { read(any()) } answers {
                    coverFailure?.let { throw it }
                    firstArg<Path>().toString().also(readCovers::add).encodeToByteArray()
                }
            }
            val dao = MusicFileDao(db)
            MusicLibrary(dao, mediaLinkDao, libraryDao, reader, MusicCovers(dao, CoverImages(images, coverReader), fs), details, fs)
        })
        var libraryId = LibraryId("")

        beforeTest {
            tags.clear()
            withPicture.clear()
            readCovers.clear()
            coverFailure = null
            libraryDao.insertDefaultLibraries()
            libraryId = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MUSIC }.id
            fs.getPath("/music").createDirectories()
            libraryDao.insertDirectory(null, libraryId, "/music")
        }

        suspend fun addFile(path: String): MediaLink {
            val file = fs.getPath("/music").resolve(path)
            file.parent.createDirectories()
            file.writeText(path)
            var directory = libraryDao.fetchDirectoryByPath("/music").shouldNotBeNull()
            fs.getPath("/music").relativize(file).toList().dropLast(1).forEach { folder ->
                val child = "${directory.filePath}/${folder.name}"
                directory = libraryDao.fetchDirectoryByPath(child) ?: libraryDao.insertDirectory(directory.id, libraryId, child)
            }
            val link = file.toMediaLink(MediaKind.MUSIC, Descriptor.AUDIO, directory.id)
            mediaLinkDao.insertLink(link)
            return link
        }

        /** Adds a file with [read], or reads it again. */
        suspend fun add(
            path: String,
            read: ReadTags = ReadTags(),
        ) {
            tags["/music/$path"] = read
            val link = mediaLinkDao.findByFilePath("/music/$path") ?: addFile(path)
            library.add(link).shouldBeInstanceOf<MusicFileResult.Added>()
        }

        suspend fun albums(): List<MusicAlbum> = musicDao.findAlbums(libraryId, ContentAccess.All).albums

        suspend fun names() = albums().map { "${it.artist}: ${it.title}" }

        suspend fun album(title: String): MusicAlbumResponse {
            val id = albums().single { it.title == title }.id
            return musicDao.findAlbum(id, ContentAccess.All).shouldNotBeNull()
        }

        fun rows(type: String) = db.fetchCount(DSL.table("metadata"), DSL.condition("media_type = '$type'"))

        test("files with and without tags are grouped") {
            add("Queen/Jazz/01 - Mustapha.mp3")
            add("Queen/Jazz/02 - Fat Bottomed Girls.mp3")
            add("mixed/a.flac", ReadTags("Song", "queen", "JAZZ", number = 3, year = 1978, genres = listOf("Rock")))
            add("The Wall/CD 1/01 - A.mp3", ReadTags(artist = "Pink Floyd", album = "The Wall"))
            add("The Wall/CD 2/01 - B.mp3", ReadTags(artist = "Pink Floyd", album = "The Wall"))
            add("no-idea.mp3")

            names() shouldBe listOf("queen: JAZZ", "Pink Floyd: The Wall", "$UNKNOWN_ARTIST: $UNKNOWN_ALBUM")
            album("JAZZ").run {
                tracks.map { it.title } shouldBe listOf("Mustapha", "Fat Bottomed Girls", "Song")
                album.year shouldBe 1978
                genres.map { it.name } shouldBe listOf("Rock")
            }
            album("The Wall").tracks.map { it.disc to it.title } shouldBe listOf(1 to "A", 2 to "B")
            val artists = musicDao.findArtists(libraryId, ContentAccess.All).artists
            artists.map { it.name } shouldBe listOf("Pink Floyd", "queen", UNKNOWN_ARTIST)
        }

        test("the same track in two formats has two files") {
            val song = ReadTags("Song", "Artist", "Album", number = 1)
            add("mp3/song.mp3", song)
            add("flac/song.flac", song)
            album("Album").tracks shouldHaveSize 1
            rows("MUSIC_TRACK") shouldBe 1
        }

        test("genres in tags replace those that were found online, which come back without them") {
            add("a/1.mp3", ReadTags("One", "Artist", "Album"))
            val id = album("Album").album.id
            details.save(id, MusicDetails("Album", foundId = "id", genres = listOf("Found")))
            library.fillDetails(id)
            album("Album").genres.map { it.name } shouldBe listOf("Found")
            add("a/2.mp3", ReadTags("Two", "Artist", "Album", genres = listOf("Own")))
            album("Album").genres.map { it.name } shouldBe listOf("Own")
            add("a/2.mp3", ReadTags("Two", "Artist", "Album"))
            album("Album").genres.map { it.name } shouldBe listOf("Found")
        }

        test("an album with several artists is a compilation") {
            add("Hits/1.mp3", ReadTags("One", "A feat. B", "Hits"))
            add("Hits/2.mp3", ReadTags("Two", "a", "Hits"))
            names() shouldBe listOf("a: Hits")
            add("Hits/3.mp3", ReadTags("Three", "C", "Hits"))
            names() shouldBe listOf("$VARIOUS_ARTISTS: Hits")
            album("Hits").tracks.map { it.artist } shouldBe listOf("A feat. B", "C", "a")
            // The one of the first artist is gone.
            rows("MUSIC_ALBUM") to rows("MUSIC_ARTIST") shouldBe (1 to 1)

            // Another album with that name isn't changed by it.
            add("D/Hits/1.mp3", ReadTags("Four", "D", "Hits"))
            names().toSet() shouldBe setOf("$VARIOUS_ARTISTS: Hits", "D: Hits")

            // The wrong tag was corrected.
            add("Hits/3.mp3", ReadTags("Three", "A", "Hits"))
            names().toSet() shouldBe setOf("a: Hits", "D: Hits")
            add("tagged/1.mp3", ReadTags("One", "X", "Best", albumArtist = "Various Artists"))
            add("tagged/2.mp3", ReadTags("Two", "Y", "Best", isCompilation = true))
            album("Best").run { tracks shouldHaveSize 2 }
        }

        test("many files of one album can be read at the same time") {
            val files = (1..40).map { number ->
                val path = "Mix/$number.mp3"
                tags["/music/$path"] = ReadTags("Track $number", "Artist ${number % 7}", "Mix", number = number, genres = listOf("Pop"))
                addFile(path)
            }
            coroutineScope { files.map { async(Dispatchers.IO) { library.add(it) } }.awaitAll() }
            album("Mix").tracks.map { it.number } shouldBe (1..40).toList()
            names() shouldBe listOf("$VARIOUS_ARTISTS: Mix")
            Triple(rows("MUSIC_ALBUM"), rows("MUSIC_ARTIST"), rows("MUSIC_TRACK")) shouldBe Triple(1, 1, 40)
        }

        test("a compilation stays together when its folder is renamed") {
            add("Old/1.mp3", ReadTags("One", "A", "Hits"))
            add("Old/2.mp3", ReadTags("Two", "B", "Hits"))
            db.execute("UPDATE media_link SET file_path = replace(file_path, '/Old/', '/New/'), renamed_at = 1")

            add("New/1.mp3", ReadTags("One", "A", "Hits"))
            // It is still read again.
            mediaLinkDao.findByFilePath("/music/New/2.mp3")?.renamedAt.shouldNotBeNull()
            add("New/2.mp3", ReadTags("Two", "B", "Hits"))
            names() shouldBe listOf("$VARIOUS_ARTISTS: Hits")
            album("Hits").tracks shouldHaveSize 2
            Triple(rows("MUSIC_ALBUM"), rows("MUSIC_ARTIST"), rows("MUSIC_TRACK")) shouldBe Triple(1, 1, 2)
        }

        test("changed tags move a file, and nothing is left of what has no files anymore") {
            add("a/1.mp3", ReadTags("One", "Wrong", "Albun", genres = listOf("Noise"), year = 1990))
            add("a/2.mp3", ReadTags("Two", "Wrong", "Albun", genres = listOf("Noise"), year = 1990))
            add("a/1.mp3", ReadTags("One", "Right", "Album", genres = listOf("Jazz"), year = 1991))
            names() shouldBe listOf("Right: Album", "Wrong: Albun")
            add("a/2.mp3", ReadTags("Two", "Right", "Album", genres = listOf("Jazz"), year = 1991))
            names() shouldBe listOf("Right: Album")
            Triple(rows("MUSIC_ALBUM"), rows("MUSIC_ARTIST"), rows("MUSIC_TRACK")) shouldBe Triple(1, 1, 2)

            add("a/2.mp3", ReadTags("Two", "Right", "Album", genres = listOf("Swing"), year = 1992))
            add("a/1.mp3", ReadTags("One", "Right", "Album", genres = listOf("Swing"), year = 1992))
            album("Album").run {
                genres.map { it.name } shouldBe listOf("Swing")
                album.year shouldBe 1992
            }
        }

        test("releases with the same name are told apart by their id") {
            add("a/1.mp3", ReadTags("Solsbury Hill", "Peter Gabriel", "Peter Gabriel", releaseId = "1", year = 1977))
            add("b/1.mp3", ReadTags("On the Air", "Peter Gabriel", "Peter Gabriel", releaseId = "2", year = 1978))
            albums().map { it.year } shouldBe listOf(1977, 1978)
        }

        test("a file that was renamed or can't be read isn't added") {
            val link = addFile("a.mp3")
            library.add(link) shouldBe MusicFileResult.Unreadable
            tags["/music/a.mp3"] = ReadTags("A")
            db.execute("UPDATE media_link SET file_path = '/music/b.mp3'")
            library.add(link) shouldBe MusicFileResult.Outdated
            albums().shouldBeEmpty()
            rows("MUSIC_TRACK") shouldBe 0
        }

        test("the cover is an image in the folder, or else inside of a file") {
            suspend fun cover(): String? = images.get(albums().single().id, ImageType.POSTER)?.path?.readText()
            withPicture += "/music/a/1.mp3"
            add("a/1.mp3", ReadTags("One", "Artist", "Album", number = 1))
            add("a/2.mp3", ReadTags("Two", "Artist", "Album", number = 2))
            cover() shouldBe "/music/a/1.mp3"
            readCovers shouldHaveSize 1

            val root = libraryDao.fetchDirectoryByPath("/music").shouldNotBeNull()
            library.refreshCovers(root)
            readCovers shouldHaveSize 1
            albums().single().coverId shouldBe albums().single().id

            val image = fs.getPath("/music/a/Cover.JPG").apply { writeText("image") }
            image.parent.setLastModifiedTime(FileTime.fromMillis(1))
            library.refreshCovers(root)
            library.refreshCovers(root)
            cover() shouldBe "/music/a/Cover.JPG"
            readCovers shouldHaveSize 2

            image.deleteExisting()
            image.parent.setLastModifiedTime(FileTime.fromMillis(2))
            library.refreshCovers(root)
            cover() shouldBe "/music/a/1.mp3"

            add("b/1.mp3", ReadTags("One", "Artist", "Without"))
            albums().single { it.title == "Without" }.coverId.shouldBeNull()
        }

        test("a cover is read again when the server stopped meanwhile or it couldn't be stored") {
            withPicture += "/music/a/1.mp3"
            tags["/music/a/1.mp3"] = ReadTags("One", "Artist", "Album")
            val link = addFile("a/1.mp3")
            coverFailure = CancellationException()
            shouldThrow<CancellationException> { library.add(link) }
            albums().single().coverId.shouldBeNull()

            coverFailure = null
            val root = libraryDao.fetchDirectoryByPath("/music").shouldNotBeNull()
            val blocked = fs.getPath("/data").apply { writeText("") }
            library.refreshCovers(root)
            albums().single().coverId.shouldBeNull()

            blocked.deleteExisting()
            library.refreshCovers(root)
            albums().single().coverId.shouldNotBeNull()
        }
    })
