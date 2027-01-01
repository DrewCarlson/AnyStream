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
package anystream.db

import anystream.models.*
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class MediaLinkDaoTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })

        suspend fun setupLibraryAndDirectory(): DirectoryId {
            libraryDao.insertDefaultLibraries()
            val library = libraryDao.all().first { it.mediaKind == MediaKind.MOVIE }
            return libraryDao.insertDirectory(null, library.id, "/movies").id
        }

        fun createMediaLink(
            directoryId: DirectoryId,
            filePath: String = "/movies/test.mp4",
            descriptor: Descriptor = Descriptor.VIDEO,
            mediaKind: MediaKind = MediaKind.MOVIE,
            metadataId: MetadataId? = null,
            rootMetadataId: MetadataId? = null,
        ): MediaLink {
            val now = Clock.System.now()
            return MediaLink(
                id = MediaLinkId(ObjectId.next()),
                directoryId = directoryId,
                filePath = filePath,
                descriptor = descriptor,
                mediaKind = mediaKind,
                type = MediaLinkType.LOCAL,
                createdAt = now,
                updatedAt = now,
                metadataId = metadataId,
                rootMetadataId = rootMetadataId,
                hash = null,
            )
        }

        fun createMetadata(
            id: String = ObjectId.next(),
            type: MediaType = MediaType.MOVIE,
        ): Metadata {
            val now = Clock.System.now()
            return Metadata(
                id = MetadataId(id),
                title = "Test",
                mediaType = type,
                mediaKind = MediaKind.MOVIE,
                createdAt = now,
                updatedAt = now,
            )
        }

        test("insertLink and findById") {
            val dirId = setupLibraryAndDirectory()
            val link = createMediaLink(dirId)

            mediaLinkDao.insertLink(link).shouldBeTrue()

            val found = mediaLinkDao.findById(link.id).shouldNotBeNull()
            found.id shouldBe link.id
            found.filePath shouldBe link.filePath
            found.descriptor shouldBe Descriptor.VIDEO
        }

        test("ready states are restored quickly while a large library is imported") {
            val dirId = setupLibraryAndDirectory()
            val movie = createMetadata()
            metadataDao.insertMetadata(movie)
            val analyzed = createMediaLink(dirId, metadataId = movie.id)
            mediaLinkDao.insertLink(analyzed)
            mediaLinkDao.setLifecycleState(analyzed.id, LifecycleState.MATCHED)
            db.transaction { transaction ->
                val columns = "directory_id, descriptor, media_kind, type, created_at, updated_at, metadata_id, lifecycle_state"
                transaction.dsl().execute(
                    """
                    WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 4000)
                    INSERT INTO media_link (id, file_path, $columns)
                    SELECT 'waiting' || i, '/movies/' || i || '.mp4', $columns FROM media_link, n WHERE id = '${analyzed.id.value}'
                    """.trimIndent(),
                )
                transaction.dsl().execute(
                    """
                    WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 100000)
                    INSERT INTO stream_encoding (id, codec_name, type, `index`, `default`, media_link_id)
                    SELECT 'stream' || i, 'aac', 'AUDIO', i, 0, '${analyzed.id.value}' FROM n
                    """.trimIndent(),
                )
            }

            // Other writes wait for it. One search of the encodings per file takes many times as long.
            measureTime { mediaLinkDao.restoreReadyStates() } shouldBeLessThan 3.seconds
            mediaLinkDao.getLifecycleState(analyzed.id) shouldBe LifecycleState.READY
            mediaLinkDao.getLifecycleState(MediaLinkId("waiting1")) shouldBe LifecycleState.MATCHED
        }

        test("findAnalyzedVideos returns the newest first") {
            val dirId = setupLibraryAndDirectory()

            suspend fun insert(
                name: String,
                state: LifecycleState,
                descriptor: Descriptor = Descriptor.VIDEO,
            ): MediaLinkId {
                val link = createMediaLink(dirId, filePath = "/movies/$name", descriptor = descriptor)
                mediaLinkDao.insertLink(link)
                mediaLinkDao.setLifecycleState(link.id, state)
                return link.id
            }
            val first = insert("1.mkv", LifecycleState.READY)
            insert("2.mkv", LifecycleState.MATCHED)
            insert("3.srt", LifecycleState.READY, Descriptor.SUBTITLE)
            val last = insert("4.mkv", LifecycleState.ENRICHED)
            mediaLinkDao.findAnalyzedVideos().map { it.id } shouldBe listOf(last, first)
        }

        test("findById returns null for nonexistent") {
            mediaLinkDao.findById(MediaLinkId("nonexistent")).shouldBeNull()
        }

        test("all returns all links") {
            val dirId = setupLibraryAndDirectory()
            val link1 = createMediaLink(dirId, filePath = "/movies/a.mp4")
            val link2 = createMediaLink(dirId, filePath = "/movies/b.mp4")

            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)

            mediaLinkDao.all().shouldHaveSize(2)
        }

        test("findByIds") {
            val dirId = setupLibraryAndDirectory()
            val link1 = createMediaLink(dirId, filePath = "/movies/a.mp4")
            val link2 = createMediaLink(dirId, filePath = "/movies/b.mp4")
            val link3 = createMediaLink(dirId, filePath = "/movies/c.mp4")

            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)
            mediaLinkDao.insertLink(link3)

            val found = mediaLinkDao.findByIds(listOf(link1.id, link3.id))
            found.shouldHaveSize(2)
            found.map { it.id }.shouldContainExactlyInAnyOrder(link1.id, link3.id)
        }

        test("findByFilePath") {
            val dirId = setupLibraryAndDirectory()
            val link = createMediaLink(dirId, filePath = "/movies/unique.mp4")
            mediaLinkDao.insertLink(link)

            mediaLinkDao.findByFilePath("/movies/unique.mp4").shouldNotBeNull().id shouldBe link.id
            mediaLinkDao.findByFilePath("/movies/nope.mp4").shouldBeNull()
        }

        test("findByMetadataId") {
            val dirId = setupLibraryAndDirectory()
            val metadata = createMetadata()
            metadataDao.insertMetadata(metadata)

            val link = createMediaLink(dirId, metadataId = metadata.id)
            mediaLinkDao.insertLink(link)

            val found = mediaLinkDao.findByMetadataId(metadata.id, ContentAccess.All)
            found.shouldHaveSize(1)
            found.first().id shouldBe link.id
        }

        test("findByMetadataIds") {
            val dirId = setupLibraryAndDirectory()
            val meta1 = createMetadata(id = ObjectId.next())
            val meta2 = createMetadata(id = ObjectId.next())
            metadataDao.insertMetadata(meta1)
            metadataDao.insertMetadata(meta2)

            val link1 = createMediaLink(dirId, filePath = "/movies/m1.mp4", metadataId = meta1.id)
            val link2 = createMediaLink(dirId, filePath = "/movies/m2.mp4", metadataId = meta2.id)
            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)

            val found = mediaLinkDao.findByMetadataIds(listOf(meta1.id, meta2.id), ContentAccess.All)
            found.shouldHaveSize(2)
        }

        test("findByMetadataIds with empty list returns empty") {
            mediaLinkDao.findByMetadataIds(emptyList(), ContentAccess.All).shouldBeEmpty()
        }

        test("findByRootMetadataIds") {
            val dirId = setupLibraryAndDirectory()
            val metadata = createMetadata()
            metadataDao.insertMetadata(metadata)

            val link = createMediaLink(dirId, rootMetadataId = metadata.id, metadataId = metadata.id)
            mediaLinkDao.insertLink(link)

            val found = mediaLinkDao.findByRootMetadataIds(listOf(metadata.id), ContentAccess.All)
            found.shouldHaveSize(1)
            found.first().id shouldBe link.id
        }

        test("findByDirectoryId") {
            val dirId = setupLibraryAndDirectory()
            val link1 = createMediaLink(dirId, filePath = "/movies/a.mp4")
            val link2 = createMediaLink(dirId, filePath = "/movies/b.mp4")
            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)

            val found = mediaLinkDao.findByDirectoryId(dirId)
            found.shouldHaveSize(2)
        }

        test("findByDirectoryIdAndDescriptor") {
            val dirId = setupLibraryAndDirectory()
            val video = createMediaLink(dirId, filePath = "/movies/a.mp4", descriptor = Descriptor.VIDEO)
            val subtitle = createMediaLink(dirId, filePath = "/movies/a.srt", descriptor = Descriptor.SUBTITLE)
            mediaLinkDao.insertLink(video)
            mediaLinkDao.insertLink(subtitle)

            mediaLinkDao.findByDirectoryIdAndDescriptor(dirId, Descriptor.VIDEO).shouldHaveSize(1)
            mediaLinkDao.findByDirectoryIdAndDescriptor(dirId, Descriptor.SUBTITLE).shouldHaveSize(1)
            mediaLinkDao.findByDirectoryIdAndDescriptor(dirId, Descriptor.AUDIO).shouldBeEmpty()
        }

        test("findByBasePathAndDescriptor") {
            val dirId = setupLibraryAndDirectory()
            val video = createMediaLink(dirId, filePath = "/movies/dir1/a.mp4", descriptor = Descriptor.VIDEO)
            val subtitle = createMediaLink(dirId, filePath = "/movies/dir1/a.srt", descriptor = Descriptor.SUBTITLE)
            val otherVideo = createMediaLink(dirId, filePath = "/movies/dir2/b.mp4", descriptor = Descriptor.VIDEO)
            mediaLinkDao.insertLink(video)
            mediaLinkDao.insertLink(subtitle)
            mediaLinkDao.insertLink(otherVideo)

            mediaLinkDao.findByBasePathAndDescriptor("/movies/dir1", Descriptor.VIDEO).shouldHaveSize(1)
            mediaLinkDao.findByBasePathAndDescriptor("/movies/dir1", Descriptor.SUBTITLE).shouldHaveSize(1)
            mediaLinkDao.findByBasePathAndDescriptor("/movies/", Descriptor.VIDEO).shouldHaveSize(2)
        }

        test("findByBasePathAndDescriptors") {
            val dirId = setupLibraryAndDirectory()
            val video = createMediaLink(dirId, filePath = "/movies/dir1/a.mp4", descriptor = Descriptor.VIDEO)
            val subtitle = createMediaLink(dirId, filePath = "/movies/dir1/a.srt", descriptor = Descriptor.SUBTITLE)
            mediaLinkDao.insertLink(video)
            mediaLinkDao.insertLink(subtitle)

            val found = mediaLinkDao.findByBasePathAndDescriptors(
                "/movies/dir1",
                listOf(Descriptor.VIDEO, Descriptor.SUBTITLE),
            )
            found.shouldHaveSize(2)
        }

        test("the first ready file of a title is noticed") {
            val library = TestLibrary(db)
            val movie = library.addMovie("movie", hasFile = false)
            val (first, second) = List(2) { library.addFile(movie) }
            db.execute("UPDATE media_link SET root_metadata_id = 'movie'")
            mediaLinkDao.setLifecycleState(first, LifecycleState.READY)
            mediaLinkDao.hasOtherReadyFile(movie, exceptId = first) shouldBe false
            mediaLinkDao.hasOtherReadyFile(movie, exceptId = second) shouldBe true
            db.execute("UPDATE media_link SET extra_type = 'TRAILER'")
            mediaLinkDao.hasOtherReadyFile(movie, exceptId = second) shouldBe false
        }

        test("findByBasePath") {
            val dirId = setupLibraryAndDirectory()
            val link1 = createMediaLink(dirId, filePath = "/movies/dir1/a.mp4")
            val link2 = createMediaLink(dirId, filePath = "/movies/dir1/b.srt", descriptor = Descriptor.SUBTITLE)
            val link3 = createMediaLink(dirId, filePath = "/movies/dir2/c.mp4")
            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)
            mediaLinkDao.insertLink(link3)

            mediaLinkDao.findByBasePath("/movies/dir1").shouldHaveSize(2)
            mediaLinkDao.findByBasePath("/movies/").shouldHaveSize(3)
            mediaLinkDao.findByBasePath("/other").shouldBeEmpty()
            mediaLinkDao.findScannedFiles("/movies/dir1").map { it.id to it.filePath } shouldBe
                listOf(link1, link2).map { it.id to it.filePath }
        }

        test("findAllFilePaths") {
            val dirId = setupLibraryAndDirectory()
            val link1 = createMediaLink(dirId, filePath = "/movies/a.mp4")
            val link2 = createMediaLink(dirId, filePath = "/movies/b.mp4")
            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)

            val paths = mediaLinkDao.findAllFilePaths()
            paths.shouldHaveSize(2)
            paths.shouldContainExactlyInAnyOrder("/movies/a.mp4", "/movies/b.mp4")
        }

        test("descriptorForId") {
            val dirId = setupLibraryAndDirectory()
            val link = createMediaLink(dirId, descriptor = Descriptor.SUBTITLE)
            mediaLinkDao.insertLink(link)

            mediaLinkDao.descriptorForId(link.id) shouldBe Descriptor.SUBTITLE
            mediaLinkDao.descriptorForId(MediaLinkId("nope")).shouldBeNull()
        }

        test("updateMetadataIds - single update") {
            val dirId = setupLibraryAndDirectory()
            val metadata = createMetadata()
            metadataDao.insertMetadata(metadata)

            val link = createMediaLink(dirId)
            mediaLinkDao.insertLink(link)

            link.metadataId.shouldBeNull()

            mediaLinkDao.updateMetadataIds(
                MediaLinkMetadataUpdate(
                    mediaLinkId = link.id,
                    metadataId = metadata.id,
                    rootMetadataId = metadata.id,
                ),
            )

            val updated = mediaLinkDao.findById(link.id).shouldNotBeNull()
            updated.metadataId shouldBe metadata.id
            updated.rootMetadataId shouldBe metadata.id
        }

        test("updateMetadataIds - batch update") {
            val dirId = setupLibraryAndDirectory()
            val meta1 = createMetadata(id = ObjectId.next())
            val meta2 = createMetadata(id = ObjectId.next())
            metadataDao.insertMetadata(meta1)
            metadataDao.insertMetadata(meta2)

            val link1 = createMediaLink(dirId, filePath = "/movies/a.mp4")
            val link2 = createMediaLink(dirId, filePath = "/movies/b.mp4")
            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)

            mediaLinkDao.updateMetadataIds(
                listOf(
                    MediaLinkMetadataUpdate(link1.id, meta1.id, meta1.id),
                    MediaLinkMetadataUpdate(link2.id, meta2.id, meta2.id),
                ),
            )

            mediaLinkDao.findById(link1.id).shouldNotBeNull().metadataId shouldBe meta1.id
            mediaLinkDao.findById(link2.id).shouldNotBeNull().metadataId shouldBe meta2.id
        }

        test("positions follow a file to its new title") {
            val library = TestLibrary(db)
            val user = library.addUser("user")
            val (wrong, right) = listOf("wrong", "right").map { library.addMovie(it) }
            library.addPosition(user, wrong)
            val link = mediaLinkDao.findByMetadataId(wrong, ContentAccess.All).single()
            val playbackStatesDao = PlaybackStatesDao(db)
            val position = playbackStatesDao.findByUserIdAndMetadataId(user, wrong, ContentAccess.All).shouldNotBeNull()

            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(link.id, right, right))
            playbackStatesDao.findByUserIdAndMetadataId(user, wrong, ContentAccess.All).shouldBeNull()
            playbackStatesDao.findByUserIdAndMetadataId(user, right, ContentAccess.All) shouldBe position.copy(metadataId = right)

            mediaLinkDao.updateMetadataIds(listOf(MediaLinkMetadataUpdate(link.id)))
            playbackStatesDao.findByUserIdAndMetadataId(user, right, ContentAccess.All).shouldNotBeNull()
            mediaLinkDao.updateMetadataIds(listOf(MediaLinkMetadataUpdate(link.id, wrong, wrong)))
            playbackStatesDao.findByUserIdAndMetadataId(user, wrong, ContentAccess.All) shouldBe position
        }

        test("deleteById") {
            val dirId = setupLibraryAndDirectory()
            val link = createMediaLink(dirId)
            mediaLinkDao.insertLink(link)

            mediaLinkDao.deleteById(link.id).shouldBeTrue()
            mediaLinkDao.findById(link.id).shouldBeNull()
        }

        test("deleteById returns false for nonexistent") {
            mediaLinkDao.deleteById(MediaLinkId("nonexistent")).shouldBeFalse()
        }

        test("deleteByBasePath") {
            val dirId = setupLibraryAndDirectory()
            val link1 = createMediaLink(dirId, filePath = "/movies/dir1/a.mp4")
            val link2 = createMediaLink(dirId, filePath = "/movies/dir1/b.mp4")
            val link3 = createMediaLink(dirId, filePath = "/movies/dir2/c.mp4")
            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)
            mediaLinkDao.insertLink(link3)

            val deleted = mediaLinkDao.deleteByBasePath("/movies/dir1")
            deleted.shouldHaveSize(2)
            deleted.shouldContainExactlyInAnyOrder(link1.id, link2.id)

            mediaLinkDao.all().shouldHaveSize(1)
        }

        test("deleteByMetadataId") {
            val dirId = setupLibraryAndDirectory()
            val metadata = createMetadata()
            metadataDao.insertMetadata(metadata)

            val link = createMediaLink(dirId, metadataId = metadata.id)
            mediaLinkDao.insertLink(link)

            mediaLinkDao.deleteByMetadataId(metadata.id)
            mediaLinkDao.findById(link.id).shouldBeNull()
        }

        test("deleteByRootMetadataId") {
            val dirId = setupLibraryAndDirectory()
            val metadata = createMetadata()
            metadataDao.insertMetadata(metadata)

            val link1 = createMediaLink(dirId, filePath = "/movies/a.mp4", rootMetadataId = metadata.id, metadataId = metadata.id)
            val link2 = createMediaLink(dirId, filePath = "/movies/b.mp4", rootMetadataId = metadata.id, metadataId = metadata.id)
            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)

            mediaLinkDao.deleteByRootMetadataId(metadata.id)
            mediaLinkDao.all().shouldBeEmpty()
        }

        fun createStreamEncoding(
            mediaLinkId: MediaLinkId,
            codecName: String = "h264",
            type: StreamEncodingType = StreamEncodingType.VIDEO,
            width: Int? = 1920,
            height: Int? = 1080,
        ): StreamEncoding {
            return StreamEncoding(
                id = StreamEncodingId(ObjectId.next()),
                mediaLinkId = mediaLinkId,
                codecName = codecName,
                type = type,
                width = width,
                height = height,
                default = true,
            )
        }

        test("insertStreamDetails and findStreamEncodings") {
            val dirId = setupLibraryAndDirectory()
            val link = createMediaLink(dirId)
            mediaLinkDao.insertLink(link)

            val stream = createStreamEncoding(link.id, codecName = "h264")
            mediaLinkDao.insertStreamDetails(listOf(stream))

            val found = mediaLinkDao.findStreamEncodings(link.id)
            found.shouldHaveSize(1)
            found.first().codecName shouldBe "h264"
        }

        test("countStreamDetails") {
            val dirId = setupLibraryAndDirectory()
            val link = createMediaLink(dirId)
            mediaLinkDao.insertLink(link)

            mediaLinkDao.countStreamDetails(link.id) shouldBe 0

            val streams = listOf(
                createStreamEncoding(link.id, codecName = "h264", type = StreamEncodingType.VIDEO),
                createStreamEncoding(link.id, codecName = "aac", type = StreamEncodingType.AUDIO, width = null, height = null),
            )
            mediaLinkDao.insertStreamDetails(streams)

            mediaLinkDao.countStreamDetails(link.id) shouldBe 2
        }

        test("findStreamEncodings by multiple ids") {
            val dirId = setupLibraryAndDirectory()
            val link1 = createMediaLink(dirId, filePath = "/movies/a.mp4")
            val link2 = createMediaLink(dirId, filePath = "/movies/b.mp4")
            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)

            mediaLinkDao.insertStreamDetails(
                listOf(
                    createStreamEncoding(link1.id, codecName = "h264"),
                    createStreamEncoding(link2.id, codecName = "h265"),
                ),
            )

            val result = mediaLinkDao.findStreamEncodings(listOf(link1.id, link2.id))
            result.keys.shouldHaveSize(2)
            result[link1.id]!!.first().codecName shouldBe "h264"
            result[link2.id]!!.first().codecName shouldBe "h265"
        }

        test("findLinksToAnalyze returns links without stream details") {
            val dirId = setupLibraryAndDirectory()
            val link1 = createMediaLink(dirId, filePath = "/movies/a.mp4")
            val link2 = createMediaLink(dirId, filePath = "/movies/b.mp4")
            mediaLinkDao.insertLink(link1)
            mediaLinkDao.insertLink(link2)

            // Both should need analysis initially
            mediaLinkDao.findLinksToAnalyze().shouldHaveSize(2)

            // Add stream details for link1
            mediaLinkDao.insertStreamDetails(
                listOf(createStreamEncoding(link1.id)),
            )

            // Only link2 should need analysis now
            val toAnalyze = mediaLinkDao.findLinksToAnalyze()
            toAnalyze.shouldHaveSize(1)
            toAnalyze.first() shouldBe link2.id
        }

        test("findLinksToAnalyze with limit") {
            val dirId = setupLibraryAndDirectory()
            (1..5).forEach { i ->
                mediaLinkDao.insertLink(createMediaLink(dirId, filePath = "/movies/$i.mp4"))
            }

            mediaLinkDao.findLinksToAnalyze(limit = 2).shouldHaveSize(2)
        }

        test("countMatchedUnmatchedByDirectoryIds - empty collection returns zeros") {
            mediaLinkDao.countMatchedUnmatchedByDirectoryIds(emptyList()) shouldBe (0 to 0)
        }

        test("countMatchedUnmatchedByDirectoryIds - no links returns zeros") {
            val dirId = setupLibraryAndDirectory()
            mediaLinkDao.countMatchedUnmatchedByDirectoryIds(listOf(dirId)) shouldBe (0 to 0)
        }

        test("countMatchedUnmatchedByDirectoryIds - all matched via metadataId") {
            val dirId = setupLibraryAndDirectory()
            val metadata = createMetadata()
            metadataDao.insertMetadata(metadata)

            mediaLinkDao.insertLink(
                createMediaLink(dirId, filePath = "/movies/a.mp4", metadataId = metadata.id),
            )
            mediaLinkDao.insertLink(
                createMediaLink(dirId, filePath = "/movies/b.mp4", metadataId = metadata.id),
            )

            mediaLinkDao.countMatchedUnmatchedByDirectoryIds(listOf(dirId)) shouldBe (2 to 0)
        }

        test("countMatchedUnmatchedByDirectoryIds - rootMetadataId only counts as matched") {
            val dirId = setupLibraryAndDirectory()
            val metadata = createMetadata()
            metadataDao.insertMetadata(metadata)

            mediaLinkDao.insertLink(
                createMediaLink(
                    dirId,
                    filePath = "/movies/a.mp4",
                    rootMetadataId = metadata.id,
                ),
            )

            mediaLinkDao.countMatchedUnmatchedByDirectoryIds(listOf(dirId)) shouldBe (1 to 0)
        }

        test("countMatchedUnmatchedByDirectoryIds - all unmatched when both nulls") {
            val dirId = setupLibraryAndDirectory()
            mediaLinkDao.insertLink(createMediaLink(dirId, filePath = "/movies/a.mp4"))
            mediaLinkDao.insertLink(createMediaLink(dirId, filePath = "/movies/b.mp4"))
            mediaLinkDao.insertLink(createMediaLink(dirId, filePath = "/movies/c.mp4"))

            mediaLinkDao.countMatchedUnmatchedByDirectoryIds(listOf(dirId)) shouldBe (0 to 3)
        }

        test("countMatchedUnmatchedByDirectoryIds - mixed matched and unmatched") {
            val dirId = setupLibraryAndDirectory()
            val metadata = createMetadata()
            metadataDao.insertMetadata(metadata)

            mediaLinkDao.insertLink(
                createMediaLink(dirId, filePath = "/movies/matched.mp4", metadataId = metadata.id),
            )
            mediaLinkDao.insertLink(
                createMediaLink(dirId, filePath = "/movies/unmatched1.mp4"),
            )
            mediaLinkDao.insertLink(
                createMediaLink(dirId, filePath = "/movies/unmatched2.mp4"),
            )

            mediaLinkDao.countMatchedUnmatchedByDirectoryIds(listOf(dirId)) shouldBe (1 to 2)
        }

        test("countMatchedUnmatchedByDirectoryIds - restricted to given directories only") {
            libraryDao.insertDefaultLibraries()
            val movieLib = libraryDao.all().first { it.mediaKind == MediaKind.MOVIE }
            val dir1 = libraryDao.insertDirectory(null, movieLib.id, "/movies/a").id
            val dir2 = libraryDao.insertDirectory(null, movieLib.id, "/movies/b").id

            mediaLinkDao.insertLink(createMediaLink(dir1, filePath = "/movies/a/x.mp4"))
            mediaLinkDao.insertLink(createMediaLink(dir2, filePath = "/movies/b/y.mp4"))
            mediaLinkDao.insertLink(createMediaLink(dir2, filePath = "/movies/b/z.mp4"))

            mediaLinkDao.countMatchedUnmatchedByDirectoryIds(listOf(dir1)) shouldBe (0 to 1)
            mediaLinkDao.countMatchedUnmatchedByDirectoryIds(listOf(dir2)) shouldBe (0 to 2)
            mediaLinkDao.countMatchedUnmatchedByDirectoryIds(listOf(dir1, dir2)) shouldBe (0 to 3)
        }

        test("base path only matches whole path segments") {
            val dirId = setupLibraryAndDirectory()
            val paths = listOf(
                "/media/Movies/a.mp4",
                "/media/Movies 4K/a.mp4",
                "/media/movies/a.mp4",
                "/media/My_Shows/a.mp4",
                "/media/MyXShows/a.mp4",
                "/media/100%/a.mp4",
                "/media/100 more/a.mp4",
            )
            paths.forEach { mediaLinkDao.insertLink(createMediaLink(dirId, filePath = it)) }

            suspend fun find(basePath: String) = mediaLinkDao.findByBasePath(basePath).map { it.filePath }
            find("/media/Movies") shouldBe listOf("/media/Movies/a.mp4")
            find("/media/Movies/") shouldBe listOf("/media/Movies/a.mp4")
            find("/media/Movies/a.mp4") shouldBe listOf("/media/Movies/a.mp4")
            find("/media/My_Shows") shouldBe listOf("/media/My_Shows/a.mp4")
            find("/media/100%") shouldBe listOf("/media/100%/a.mp4")
            find("/").shouldHaveSize(paths.size)

            mediaLinkDao.deleteByBasePath("/media/Movies").shouldHaveSize(1)
            mediaLinkDao.findAllFilePaths().shouldContainExactlyInAnyOrder(paths - "/media/Movies/a.mp4")
        }

        test("a folder has the media of all episodes in a file") {
            val library = TestLibrary(db)
            val show = library.addShow("show", mapOf(1 to 3, 2 to 1), hasFile = { _, _ -> false })
            val file = library.addFile(listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2"), MetadataId("show-s2e1")), show)
            db.execute("UPDATE media_link SET file_path = '/tv/show/a.mkv' WHERE id = ?", file.value)
            listOf("show", "show-s1", "show-s2", "show-s1e1", "show-s1e2", "show-s1e3").filter {
                mediaLinkDao.hasMedia("/tv/show", MetadataId(it))
            } shouldBe listOf("show", "show-s1", "show-s2", "show-s1e1", "show-s1e2")
            mediaLinkDao.hasMedia("/tv/other", MetadataId("show-s1e2")).shouldBeFalse()
        }
    })
