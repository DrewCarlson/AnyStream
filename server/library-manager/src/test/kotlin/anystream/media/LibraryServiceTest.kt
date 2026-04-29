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
package anystream.media

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.media.analyzer.MediaFileAnalyzer
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.time.Clock

class LibraryServiceTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val fs by bindFileSystem()
        val libraryService by bindForTest({
            LibraryService(
                mediaFileAnalyzer = MediaFileAnalyzer({ error("not implemented!") }, mediaLinkDao),
                processors = emptySet(),
                mediaLinkDao = mediaLinkDao,
                libraryDao = libraryDao,
                fs = fs,
            )
        })

        fun mediaLink(
            directoryId: DirectoryId,
            filePath: String,
            metadataId: MetadataId? = null,
            rootMetadataId: MetadataId? = null,
        ): MediaLink {
            val now = Clock.System.now()
            return MediaLink(
                id = MediaLinkId(ObjectId.next()),
                directoryId = directoryId,
                filePath = filePath,
                descriptor = Descriptor.VIDEO,
                mediaKind = MediaKind.MOVIE,
                type = MediaLinkType.LOCAL,
                createdAt = now,
                updatedAt = now,
                metadataId = metadataId,
                rootMetadataId = rootMetadataId,
                hash = null,
            )
        }

        suspend fun insertMetadata(): MetadataId {
            val id = MetadataId(ObjectId.next())
            val now = Clock.System.now()
            metadataDao.insertMetadata(
                Metadata(
                    id = id,
                    title = "Test",
                    mediaType = MediaType.MOVIE,
                    mediaKind = MediaKind.MOVIE,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            return id
        }

        test("get empty library list") {
            libraryService.getLibraryFolders().shouldBeEmpty()
        }

        test("get library list without directory") {
            libraryDao.insertLibrary(MediaKind.MOVIE)

            libraryService.getLibraryFolders().shouldBeEmpty()
        }

        test("get library") {
            val library = libraryDao.insertLibrary(MediaKind.MOVIE)
            val directory = libraryDao.insertDirectory(null, library.id, "test")

            val libFolders = libraryService
                .getLibraryFolders()
                .shouldHaveSize(1)

            directory.parentId.shouldBeNull()
            libFolders.first().mediaKind shouldBe library.mediaKind
        }

        test("getLibraryFolders reports matched and unmatched counts for links in root dir") {
            val library = libraryDao.insertLibrary(MediaKind.MOVIE)
            val root = libraryDao.insertDirectory(null, library.id, "/movies")
            val metadataId = insertMetadata()

            mediaLinkDao.insertLink(mediaLink(root.id, "/movies/a.mp4", metadataId = metadataId))
            mediaLinkDao.insertLink(mediaLink(root.id, "/movies/b.mp4", metadataId = metadataId))
            mediaLinkDao.insertLink(mediaLink(root.id, "/movies/c.mp4"))

            val folder = libraryService.getLibraryFolders().single()
            folder.mediaMatchCount shouldBe 2
            folder.unmatchedCount shouldBe 1
        }

        test("getLibraryFolders includes links in subdirectories under a root") {
            val library = libraryDao.insertLibrary(MediaKind.MOVIE)
            val root = libraryDao.insertDirectory(null, library.id, "/movies")
            val sub = libraryDao.insertDirectory(root.id, library.id, "/movies/4K")
            val metadataId = insertMetadata()

            // 1 matched in root, 2 unmatched in sub
            mediaLinkDao.insertLink(mediaLink(root.id, "/movies/a.mp4", metadataId = metadataId))
            mediaLinkDao.insertLink(mediaLink(sub.id, "/movies/4K/b.mp4"))
            mediaLinkDao.insertLink(mediaLink(sub.id, "/movies/4K/c.mp4"))

            val folder = libraryService.getLibraryFolders().single()
            folder.mediaMatchCount shouldBe 1
            folder.unmatchedCount shouldBe 2
        }

        test("getLibraryFolders keeps counts independent per library") {
            val movies = libraryDao.insertLibrary(MediaKind.MOVIE)
            val tv = libraryDao.insertLibrary(MediaKind.TV)
            val movieRoot = libraryDao.insertDirectory(null, movies.id, "/movies")
            val tvRoot = libraryDao.insertDirectory(null, tv.id, "/tv")
            val metadataId = insertMetadata()

            mediaLinkDao.insertLink(mediaLink(movieRoot.id, "/movies/a.mp4", metadataId = metadataId))
            mediaLinkDao.insertLink(mediaLink(movieRoot.id, "/movies/b.mp4"))
            mediaLinkDao.insertLink(mediaLink(tvRoot.id, "/tv/x.mp4"))

            val byKind = libraryService.getLibraryFolders().associateBy { it.mediaKind }
            byKind.getValue(MediaKind.MOVIE).mediaMatchCount shouldBe 1
            byKind.getValue(MediaKind.MOVIE).unmatchedCount shouldBe 1
            byKind.getValue(MediaKind.TV).mediaMatchCount shouldBe 0
            byKind.getValue(MediaKind.TV).unmatchedCount shouldBe 1
        }
    })
