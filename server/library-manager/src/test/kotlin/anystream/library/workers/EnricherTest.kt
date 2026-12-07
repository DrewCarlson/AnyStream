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

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.NotificationBus
import anystream.library.observability.testMediaChangeNotifier
import anystream.models.Descriptor
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.Stage
import anystream.models.api.Notification
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.time.Clock
import kotlin.time.Duration

class EnricherTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaChangeNotifier by bindForTest({ testMediaChangeNotifier() })
        val fs by bindFileSystem()

        test("video link's matched metadataId fans out to sibling subtitle and image; READY transition")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val moviesRoot = fs.getPath("/movies").createDirectory()
                val movieDir = moviesRoot.resolve("Test").createDirectory()
                libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
                val parent = libraryDao.fetchDirectoryByPath(moviesRoot.absolutePathString())!!
                val dir = libraryDao.insertDirectory(parent.id, library.id, movieDir.absolutePathString())

                val videoPath = movieDir.resolve("movie.mkv").createFile()
                val subtitlePath = movieDir.resolve("movie.eng.srt").createFile()
                val imagePath = movieDir.resolve("movie-poster.jpg").createFile()

                val videoLink = videoPath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, dir.id)
                val subLink = subtitlePath.toMediaLink(MediaKind.MOVIE, Descriptor.SUBTITLE, dir.id)
                val imgLink = imagePath.toMediaLink(MediaKind.MOVIE, Descriptor.IMAGE, dir.id)

                mediaLinkDao.insertLink(videoLink).shouldBeTrue()
                mediaLinkDao.insertLink(subLink).shouldBeTrue()
                mediaLinkDao.insertLink(imgLink).shouldBeTrue()

                // The video has been matched + analyzed by upstream stages.
                // Insert a real metadata row so the FK on media_link.metadata_id
                // doesn't trip when the worker calls updateMetadataIds.
                val metadataDao = MetadataDao(db)
                val metadataId = MetadataId(ObjectId.next())
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = metadataId,
                        title = "Test",
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                mediaLinkDao.updateMetadataIds(
                    MediaLinkMetadataUpdate(
                        mediaLinkId = videoLink.id,
                        metadataId = metadataId,
                        rootMetadataId = metadataId,
                    ),
                )
                mediaLinkDao.setLifecycleState(videoLink.id, LifecycleState.ANALYZED)

                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val publisher = LifecyclePublisher()
                val enricher = Enricher(
                    mediaLinkDao,
                    libraryDao,
                    queue,
                    publisher,
                    mediaChangeNotifier,
                    testLocalArtwork(db, fs),
                    testNfoFiles(db, fs),
                )

                queue.submit(
                    testNewJobRow(
                        stage = Stage.ENRICH,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = videoLink.id.value,
                        targetPath = "/x/${videoLink.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.ENRICH, "test")!!
                val outcome = enricher.run(claimed)
                outcome.shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()

                mediaLinkDao.getLifecycleState(videoLink.id) shouldBe LifecycleState.READY

                val sibAfter = mediaLinkDao.findById(subLink.id)!!
                sibAfter.metadataId shouldBe metadataId
                sibAfter.rootMetadataId shouldBe metadataId
                mediaLinkDao.getLifecycleState(subLink.id) shouldBe LifecycleState.READY

                val imgAfter = mediaLinkDao.findById(imgLink.id)!!
                imgAfter.metadataId shouldBe metadataId
                mediaLinkDao.getLifecycleState(imgLink.id) shouldBe LifecycleState.READY
            }

        test("video without metadata still transitions to READY without touching siblings")
            .config(timeout = Duration.parse("10s")) {
                libraryDao.insertDefaultLibraries().shouldBeTrue()
                val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
                val moviesRoot = fs.getPath("/movies").createDirectory()
                libraryDao.insertDirectory(null, library.id, moviesRoot.absolutePathString())
                val dir = libraryDao.fetchDirectoryByPath(moviesRoot.absolutePathString())!!
                val videoPath = moviesRoot.resolve("v.mkv").createFile()
                val videoLink = videoPath.toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, dir.id)
                mediaLinkDao.insertLink(videoLink).shouldBeTrue()
                mediaLinkDao.setLifecycleState(videoLink.id, LifecycleState.ANALYZED)

                val jobDao = SqliteJobDao(db)
                val queue = SqliteJobQueue(jobDao)
                val publisher = LifecyclePublisher()
                val enricher = Enricher(
                    mediaLinkDao,
                    libraryDao,
                    queue,
                    publisher,
                    mediaChangeNotifier,
                    testLocalArtwork(db, fs),
                    testNfoFiles(db, fs),
                )

                queue.submit(
                    testNewJobRow(
                        stage = Stage.ENRICH,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = videoLink.id.value,
                        targetPath = "/x/${videoLink.id.value}",
                        nextAttemptAt = 0,
                    ),
                )
                val claimed = queue.claimNext(Stage.ENRICH, "test")!!
                enricher.run(claimed).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                mediaLinkDao.getLifecycleState(videoLink.id) shouldBe LifecycleState.READY
            }

        test("each subtitle follows its own video and does not hide the added item") {
            libraryDao.insertDefaultLibraries().shouldBeTrue()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val root = fs.getPath("/movies").createDirectory()
            val dir = libraryDao.insertDirectory(null, library.id, root.absolutePathString())

            suspend fun insert(
                name: String,
                descriptor: Descriptor,
            ) = root
                .resolve(name)
                .createFile()
                .toMediaLink(MediaKind.MOVIE, descriptor, dir.id)
                .also { mediaLinkDao.insertLink(it).shouldBeTrue() }

            val movies = listOf("Movie", "Movie 2").map { title ->
                val metadataId = MetadataId(ObjectId.next())
                val now = Clock.System.now()
                metadataDao.insertMetadata(
                    Metadata(
                        id = metadataId,
                        title = title,
                        mediaKind = MediaKind.MOVIE,
                        mediaType = MediaType.MOVIE,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                val video = insert("$title.mkv", Descriptor.VIDEO)
                mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(video.id, metadataId, metadataId))
                Triple(metadataId, video, insert("$title.en.srt", Descriptor.SUBTITLE))
            }

            val queue = SqliteJobQueue(SqliteJobDao(db))
            val bus = NotificationBus()
            val enricher = Enricher(
                mediaLinkDao,
                libraryDao,
                queue,
                LifecyclePublisher(),
                testMediaChangeNotifier(bus),
                testLocalArtwork(db, fs),
                testNfoFiles(db, fs),
            )
            coroutineScope {
                val changed = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(5_000) { bus.events.first() } }
                movies.forEach { (_, video, _) ->
                    queue.submit(
                        testNewJobRow(
                            stage = Stage.ENRICH,
                            targetKind = TargetKind.MEDIA_LINK,
                            targetId = video.id.value,
                            targetPath = "/x/${video.id.value}",
                            nextAttemptAt = 0,
                        ),
                    )
                    enricher.run(queue.claimNext(Stage.ENRICH, "test")!!).shouldBeInstanceOf<WorkerOutcome.Success<Unit>>()
                }
                changed.await() shouldBe Notification.MediaChanged(library.id, 2, 0)
            }

            movies.forEach { (metadataId, _, subtitle) ->
                val linked = mediaLinkDao.findById(subtitle.id)!!
                linked.metadataId shouldBe metadataId
                linked.rootMetadataId shouldBe metadataId
                linked.lifecycleState shouldBe LifecycleState.READY.name
            }
        }
    })
