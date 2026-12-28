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
package anystream.library.jobs

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.pojos.toMediaLink
import anystream.models.Descriptor
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.time.Clock
import kotlin.time.Duration

class JobScopeResolverTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val wantedTitleDao by bindForTest({ WantedTitleDao(db) })
        val fs by bindFileSystem()

        suspend fun firstMovieLibrary() =
            run {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            }

        // ── Library ──────────────────────────────────────────────────────────

        test("Library with path on a fresh library materialises the directory and returns its id")
            .config(timeout = Duration.parse("10s")) {
                val library = firstMovieLibrary()
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()

                val target = CommandTarget.Library(library.id, rootPath)
                val scope = target
                    .resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao)
                    .shouldNotBeNull()

                scope.libraryId shouldBe library.id
                // The directory row now exists at that path.
                val directory = libraryDao.fetchDirectoryByPath(rootPath).shouldNotBeNull()
                scope.directoryId shouldBe directory.id
                directory.libraryId shouldBe library.id
            }

        test("Library with path that already has a directory reuses the existing row")
            .config(timeout = Duration.parse("10s")) {
                val library = firstMovieLibrary()
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
                val seeded = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = rootPath)

                val target = CommandTarget.Library(library.id, rootPath)
                val scope = target
                    .resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao)
                    .shouldNotBeNull()

                scope.directoryId shouldBe seeded.id
                // Sanity: nothing extra inserted.
                libraryDao.fetchDirectoriesByLibrary(library.id).map { it.id } shouldBe listOf(seeded.id)
            }

        test("Library with path owned by a different library returns null")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val movie = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val tv = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
                val rootPath = fs.getPath("/shared").createDirectory().absolutePathString()
                libraryDao.insertDirectory(parentId = null, libraryId = movie.id, path = rootPath)

                val target = CommandTarget.Library(tv.id, rootPath)
                target.resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao).shouldBeNull()
            }

        test("Library with null path on an empty library returns null")
            .config(timeout = Duration.parse("10s")) {
                val library = firstMovieLibrary()
                val target = CommandTarget.Library(library.id, path = null)
                target.resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao).shouldBeNull()
            }

        test("Library with null path returns the deterministic first root")
            .config(timeout = Duration.parse("10s")) {
                val library = firstMovieLibrary()
                val firstPath = fs.getPath("/a").createDirectory().absolutePathString()
                val secondPath = fs.getPath("/b").createDirectory().absolutePathString()
                val first = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = firstPath)
                val second = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = secondPath)

                val target = CommandTarget.Library(library.id, path = null)
                val scope = target
                    .resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao)
                    .shouldNotBeNull()
                // Smaller id wins so the bucket is stable across calls.
                scope.directoryId shouldBe minOf(first.id.value, second.id.value).let { id ->
                    if (id == first.id.value) first.id else second.id
                }
            }

        // ── Directory ────────────────────────────────────────────────────────

        test("Directory target resolves to its (library, directory) pair")
            .config(timeout = Duration.parse("10s")) {
                val library = firstMovieLibrary()
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
                val directory = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = rootPath)

                val target = CommandTarget.Directory(directory.id)
                val scope = target
                    .resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao)
                    .shouldNotBeNull()

                scope.libraryId shouldBe library.id
                scope.directoryId shouldBe directory.id
            }

        test("Directory target with unknown id returns null")
            .config(timeout = Duration.parse("10s")) {
                val target = CommandTarget.Directory(anystream.models.DirectoryId("nonexistent"))
                target.resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao).shouldBeNull()
            }

        // ── MediaLink ───────────────────────────────────────────────────────

        test("MediaLink target resolves to the link's containing folder")
            .config(timeout = Duration.parse("10s")) {
                val library = firstMovieLibrary()
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
                val directory = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = rootPath)
                val videoPath = fs.getPath("/movies/v.mkv").createFile()
                val link = videoPath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                mediaLinkDao.insertLink(link).shouldBeTrue()

                val target = CommandTarget.MediaLink(link.id)
                val scope = target
                    .resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao)
                    .shouldNotBeNull()

                scope.libraryId shouldBe library.id
                scope.directoryId shouldBe directory.id
            }

        test("MediaLink target with unknown id returns null")
            .config(timeout = Duration.parse("10s")) {
                val target = CommandTarget.MediaLink(anystream.models.MediaLinkId("nonexistent"))
                target.resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao).shouldBeNull()
            }

        // ── Metadata ────────────────────────────────────────────────────────

        test("Metadata target traces through a media link to its directory")
            .config(timeout = Duration.parse("10s")) {
                val library = firstMovieLibrary()
                val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
                val directory = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = rootPath)
                val metadataId = MetadataId(ObjectId.next())
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = metadataId,
                        title = "T",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                val videoPath = fs.getPath("/movies/v.mkv").createFile()
                val link = videoPath
                    .toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                    .copy(metadataId = metadataId)
                mediaLinkDao.insertLink(link).shouldBeTrue()

                val target = CommandTarget.Metadata(metadataId)
                val scope = target
                    .resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao)
                    .shouldNotBeNull()

                scope.libraryId shouldBe library.id
                scope.directoryId shouldBe directory.id
            }

        test("Show and season targets resolve through their episode files") {
            libraryDao.insertDefaultLibraries()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
            val rootPath = fs.getPath("/tv").createDirectory().absolutePathString()
            val directory = libraryDao.insertDirectory(parentId = null, libraryId = library.id, path = rootPath)
            val now = Clock.System.now()
            val show = Metadata(
                id = MetadataId(ObjectId.next()),
                title = "Show",
                mediaKind = MediaKind.TV,
                mediaType = MediaType.TV_SHOW,
                createdAt = now,
                updatedAt = now,
            )
            val season = show.copy(
                id = MetadataId(ObjectId.next()),
                parentId = show.id,
                rootId = show.id,
                mediaType = MediaType.TV_SEASON,
            )
            val episode = show.copy(
                id = MetadataId(ObjectId.next()),
                parentId = season.id,
                rootId = show.id,
                mediaType = MediaType.TV_EPISODE,
            )
            listOf(show, season, episode).forEach { metadataDao.insertMetadata(it) }
            val link = fs
                .getPath("/tv/episode.mkv")
                .createFile()
                .toMediaLink(MediaKind.TV, Descriptor.VIDEO, directory.id)
                .copy(metadataId = episode.id, rootMetadataId = show.id)
            mediaLinkDao.insertLink(link).shouldBeTrue()
            for (id in listOf(show.id, season.id, episode.id)) {
                CommandTarget.Metadata(id).resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao) shouldBe
                    JobScope(library.id, directory.id)
            }
        }

        test("A movie without a file resolves to where its file will go") {
            val library = firstMovieLibrary()
            val folders = listOf("/a", "/b").map { path ->
                libraryDao.insertDirectory(null, library.id, fs.getPath(path).createDirectory().absolutePathString())
            }
            val now = Clock.System.now()
            val movie = Metadata(
                id = MetadataId("movie"),
                title = "Movie",
                mediaKind = MediaKind.MOVIE,
                mediaType = MediaType.MOVIE,
                createdAt = now,
                updatedAt = now,
            )
            metadataDao.insertMetadata(movie)

            suspend fun findDirectory() =
                CommandTarget.Metadata(movie.id).resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao)?.directoryId

            findDirectory().shouldBeNull()
            wantedTitleDao.add(createWantedTitle(movie.id), createWantedVersion(movie.id, library.id).copy(directoryId = folders.last().id))
            findDirectory() shouldBe folders.last().id
        }

        test("Metadata target with no media link returns null")
            .config(timeout = Duration.parse("10s")) {
                val target = CommandTarget.Metadata(MetadataId("orphan"))
                target.resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao).shouldBeNull()
            }
    })
