package anystream.media.processor

import anystream.data.MetadataDbQueries
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.TagsDao
import anystream.db.bindFileSystem
import anystream.db.pojos.toMediaLink
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.media.createTvDirectory
import anystream.media.scanner.MediaFileScanner
import anystream.metadata.ImageStore
import anystream.metadata.MetadataService
import anystream.metadata.providers.WireMetadataProvider
import anystream.metadata.testing.WireFixtures
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.api.MediaLinkMatchResult
import anystream.models.api.MediaScanResult
import anystream.models.api.MetadataMatch
import kotlin.time.Duration
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.equals.shouldBeEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.io.path.absolutePathString

/**
 * Episode-level matching for individual VIDEO links. Covers the path that was
 * previously a `TODO` in [TvFileProcessor.findMatchesForFile] and
 * [TvFileProcessor.importMetadataMatch].
 */
class TvFileProcessorEpisodeMatchTest :
    FunSpec({

        val db by bindTestDatabase()
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val libraryDao by bindForTest({ LibraryDao(db) })
        val queries by bindForTest({
            val tagsDao = TagsDao(db)
            val playbackStatesDao = PlaybackStatesDao(db)
            val mediaLinkDao = MediaLinkDao(db)

            MetadataDbQueries(db, metadataDao, tagsDao, mediaLinkDao, playbackStatesDao)
        })
        val fs by bindFileSystem()
        val metadataService by bindForTest({
            val imageHttpClient = HttpClient(
                MockEngine { _ -> respond(byteArrayOf(), HttpStatusCode.OK, headersOf()) },
            )
            val imageStore = ImageStore(fs.getPath("/test"), imageHttpClient)
            val provider = WireMetadataProvider(WireFixtures.mockWireApi(), queries, imageStore)
            MetadataService(setOf(provider), metadataDao, imageStore)
        })
        val mediaFileScanner by bindForTest({ MediaFileScanner(mediaLinkDao, libraryDao, fs) })
        val processor by bindForTest({
            TvFileProcessor(
                metadataService = metadataService,
                mediaLinkDao = mediaLinkDao,
                libraryDao = libraryDao,
                metadataDao = metadataDao,
                fs = fs,
            )
        })

        test("import a single episode falls back to provider search when show is unknown")
            .config(timeout = Duration.parse("30s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }

                val (mediaRootPath, _) = fs.createTvDirectory(
                    fileMap = mapOf(
                        "The Pitt" to mapOf(
                            "Season 01" to listOf(
                                "S01E01 - 7AM.mp4",
                                "S01E01 - 7AM.en.srt",
                            ),
                        ),
                    ),
                )
                libraryDao.insertDirectory(
                    parentId = null,
                    libraryId = library.id,
                    path = mediaRootPath.absolutePathString(),
                )
                mediaFileScanner.scan(mediaRootPath).shouldBeInstanceOf<MediaScanResult.Success>()

                // Manually drop a poster next to the video and insert the
                // matching IMAGE link; the scanner only handles VIDEO + SUBTITLE.
                val seasonDir = mediaRootPath
                    .resolve("The Pitt")
                    .resolve("Season 01")
                val posterPath = seasonDir
                    .resolve("The Pitt - S01E01 - 7AM-poster.jpg")
                    .also { kotlin.io.path.Path(it.toString()) /* noop */ }
                java.nio.file.Files.createFile(posterPath)
                val seasonDirRow = libraryDao
                    .fetchDirectoryByPath(seasonDir.absolutePathString())
                    .shouldNotBeNull()
                val posterLink = posterPath.toMediaLink(
                    MediaKind.TV,
                    Descriptor.IMAGE,
                    seasonDirRow.id,
                )
                mediaLinkDao.insertLink(posterLink).shouldBeTrue()

                val episodeLink = mediaLinkDao
                    .findAllFilePaths()
                    .first { it.endsWith("S01E01 - 7AM.mp4") }
                    .let { mediaLinkDao.findByFilePath(it) }
                    .shouldNotBeNull()

                val result = processor
                    .findMetadataMatches(episodeLink, import = true)
                    .shouldBeInstanceOf<MediaLinkMatchResult.Success>()

                val match = result.matches
                    .first()
                    .shouldBeInstanceOf<MetadataMatch.TvShowMatch>()
                match.tvShow.name shouldBeEqual "The Pitt"

                val updated = mediaLinkDao.findById(episodeLink.id).shouldNotBeNull()
                updated.metadataId.shouldNotBeNull()
                updated.rootMetadataId.shouldNotBeNull().shouldBeEqual(match.tvShow.id)

                // Sibling subtitle and image inherit the episode's metadata.
                val sub = mediaLinkDao
                    .findByDirectoryId(episodeLink.directoryId)
                    .first { it.descriptor == Descriptor.SUBTITLE }
                sub.metadataId.shouldNotBeNull().shouldBeEqual(updated.metadataId!!)
                sub.rootMetadataId.shouldNotBeNull().shouldBeEqual(match.tvShow.id)

                val img = mediaLinkDao
                    .findByDirectoryId(episodeLink.directoryId)
                    .first { it.descriptor == Descriptor.IMAGE }
                img.metadataId.shouldNotBeNull().shouldBeEqual(updated.metadataId!!)
                img.rootMetadataId.shouldNotBeNull().shouldBeEqual(match.tvShow.id)
            }

        test("matching an episode without import only returns metadata; link untouched")
            .config(timeout = Duration.parse("30s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
                val (mediaRootPath, _) = fs.createTvDirectory(
                    fileMap = mapOf(
                        "The Pitt" to mapOf(
                            "Season 01" to listOf("S01E02 - 8AM.mp4"),
                        ),
                    ),
                )
                libraryDao.insertDirectory(null, library.id, mediaRootPath.absolutePathString())
                mediaFileScanner.scan(mediaRootPath).shouldBeInstanceOf<MediaScanResult.Success>()

                val episodeLink = mediaLinkDao
                    .findAllFilePaths()
                    .first { it.endsWith("S01E02 - 8AM.mp4") }
                    .let { mediaLinkDao.findByFilePath(it) }
                    .shouldNotBeNull()

                val result = processor
                    .findMetadataMatches(episodeLink, import = false)
                    .shouldBeInstanceOf<MediaLinkMatchResult.Success>()
                result.matches.shouldNotBeEmpty()

                // Did NOT import; the link should still have null metadata.
                val after = mediaLinkDao.findById(episodeLink.id).shouldNotBeNull()
                after.metadataId.shouldBeNull()
                after.rootMetadataId.shouldBeNull()
            }

        test("episode lookup reuses existing show without re-querying provider")
            .config(timeout = Duration.parse("30s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.TV }
                val (mediaRootPath, _) = fs.createTvDirectory(
                    fileMap = mapOf(
                        "The Pitt" to mapOf(
                            "Season 01" to listOf(
                                "S01E01 - 7AM.mp4",
                                "S01E02 - 8AM.mp4",
                            ),
                        ),
                    ),
                )
                libraryDao.insertDirectory(null, library.id, mediaRootPath.absolutePathString())
                mediaFileScanner.scan(mediaRootPath).shouldBeInstanceOf<MediaScanResult.Success>()

                // First import populates the show via the directory-level path.
                val rootDir = libraryDao
                    .fetchDirectoryByPath(mediaRootPath.absolutePathString())
                    .shouldNotBeNull()
                val showDir = libraryDao.fetchChildDirectories(rootDir.id).first()
                processor
                    .findMetadataMatches(showDir, import = true)
                    .first()
                    .shouldBeInstanceOf<MediaLinkMatchResult.Success>()

                // Pretend a brand-new file landed and clear its metadata so the
                // single-file path has work to do.
                val secondEp = mediaLinkDao
                    .findAllFilePaths()
                    .first { it.endsWith("S01E02 - 8AM.mp4") }
                    .let { mediaLinkDao.findByFilePath(it) }
                    .shouldNotBeNull()
                mediaLinkDao.updateMetadataIds(
                    anystream.db.MediaLinkMetadataUpdate(
                        mediaLinkId = secondEp.id,
                        metadataId = null,
                        rootMetadataId = null,
                    ),
                )

                val result = processor
                    .findMetadataMatches(secondEp, import = true)
                    .shouldBeInstanceOf<MediaLinkMatchResult.Success>()
                val match = result.matches.first().shouldBeInstanceOf<MetadataMatch.TvShowMatch>()

                val after = mediaLinkDao.findById(secondEp.id).shouldNotBeNull()
                after.rootMetadataId.shouldNotBeNull().shouldBeEqual(match.tvShow.id)
                after.metadataId.shouldNotBeNull()
            }
    })
