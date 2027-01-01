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
package anystream.acquisition.importing

import anystream.acquisition.decision.Preference
import anystream.acquisition.decision.PreferenceCondition
import anystream.acquisition.decision.PreferenceEffect
import anystream.acquisition.download.ClientFile
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.db.EpisodePlace
import anystream.db.ImportSourceDao
import anystream.db.QualityProfileDao
import anystream.db.ShowOrder
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createImportSource
import anystream.db.createTestDatabase
import anystream.db.createWantedItem
import anystream.media.file.MovieFileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.FileTransfer
import anystream.models.ImportStep
import anystream.models.LibraryImportRow
import anystream.models.LifecycleState
import anystream.models.MetadataId
import anystream.models.WantedFileState
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.io.path.notExists
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class DownloadImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun create() = ImportFixture(db, fs).prepare()

        /** Like the button of a problem. */
        suspend fun ImportFixture.retry(
            id: AcquisitionId,
            replacesFile: Boolean = false,
        ): ImportProgress {
            states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING).shouldNotBeNull()
            return run(id, replacesFile)
        }

        suspend fun ImportFixture.shouldNeedAttention(
            id: AcquisitionId,
            reason: AcquisitionReason,
        ) = row(id).run { state to this.reason } shouldBe (AcquisitionState.NEEDS_ATTENTION to reason)

        suspend fun ImportFixture.eventKinds(id: AcquisitionId) =
            dao.findEvents(ContentAccess.All, 50, acquisitionId = id).events.map { it.kind }

        test("a movie is linked by the pattern of its library, and seeds on") {
            with(create()) {
                val version = addVersion("movie")
                val id = addMovieDownload { it.copy(versionId = version.id) }
                run(id) shouldBe ImportProgress.FINISHED

                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                isSameFile(fs.getPath(MOVIE_PATH), fs.getPath(downloaded(id).single())) shouldBe true
                val link = links.findByFilePath(MOVIE_PATH).shouldNotBeNull()
                link.metadataId shouldBe MetadataId("movie")
                releases.find(link.id).shouldNotBeNull().run {
                    versionId shouldBe version.id
                    acquisitionId shouldBe id
                    tier shouldBe 0
                }
                row(id).run {
                    state shouldBe AcquisitionState.SEEDING
                    importedAt shouldBe clock.now()
                    clientRemoval.shouldBeNull()
                }
                dao.findItems(id).single().state shouldBe AcquisitionItemState.IMPORTED
                file(id).run { step to transfer } shouldBe (ImportStep.DONE to FileTransfer.LINK)
                eventKinds(id) shouldContainExactly listOf(AcquisitionEventKind.IMPORTED, AcquisitionEventKind.STARTED)
                wanted.findVersion(version.id)?.folder shouldBe "Quiet River (2024)"
                library.held.shouldBeEmpty()
            }
        }

        test("a file that can't be linked is copied") {
            with(create()) {
                operations.canLink = false
                val id = addMovieDownload()
                run(id) shouldBe ImportProgress.FINISHED
                markOf(MOVIE_PATH) shouldBe "new"
                isSameFile(fs.getPath(MOVIE_PATH), fs.getPath(downloaded(id).single())) shouldBe false
                file(id).transfer shouldBe FileTransfer.COPY
            }
        }

        test("a download of a news server is moved, and removed from its client") {
            with(create()) {
                contents.isRemoved = true
                val id = addMovieDownload { it.fromUsenet() }
                run(id) shouldBe ImportProgress.FINISHED
                markOf(MOVIE_PATH) shouldBe "new"
                downloaded(id).shouldBeEmpty()
                row(id).run { state to clientRemoval } shouldBe (AcquisitionState.FINISHED to AcquisitionRemoval.WITH_FILES)
            }
        }

        test("a file of a news server stays when its client keeps its history") {
            with(create()) {
                val id = addMovieDownload { it.fromUsenet() }
                run(id) shouldBe ImportProgress.FINISHED
                downloaded(id) shouldHaveSize 1
                row(id).run { state to clientRemoval } shouldBe (AcquisitionState.FINISHED to null)
            }
        }

        test("a better file takes the path of the old one, which goes to the recycle bin") {
            with(create()) {
                val old = addReplaceable(MOVIE_PATH, ids("movie"))
                val id = addMovieDownload()
                run(id) shouldBe ImportProgress.FINISHED

                filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                markOf(MOVIE_PATH) shouldBe "new"
                links.findByFilePath(MOVIE_PATH)?.id shouldBe old.id
                val recycled = recycledFiles().single()
                markOf(recycled.path) shouldBe "old"
                eventKinds(id) shouldContainExactlyInAnyOrder
                    listOf(AcquisitionEventKind.STARTED, AcquisitionEventKind.IMPORTED, AcquisitionEventKind.REPLACED)
                dao.findEvents(ContentAccess.All, 50, acquisitionId = id).events.mapNotNull { it.recycledId } shouldBe listOf(recycled.id)
                file(id).step shouldBe ImportStep.DONE
            }
        }

        test("a file with another name is only removed when the new one can be played") {
            with(create()) {
                val old = addReplaceable("/movies/River, Quiet/movie.avi", ids("movie"))
                library.analyzedState = LifecycleState.MATCHED
                val id = addMovieDownload()
                downloads.run(id) shouldBe ImportProgress.ANALYZING
                row(id).state shouldBe AcquisitionState.IMPORTING
                val new = "/movies/River, Quiet/Quiet River (2024).mkv"
                filesIn("/movies") shouldContainExactlyInAnyOrder listOf(new, "/movies/River, Quiet/movie.avi")

                links.setLifecycleState(links.findByFilePath(new)!!.id, LifecycleState.READY)
                run(id) shouldBe ImportProgress.FINISHED
                filesIn("/movies") shouldContainExactly listOf(new)
                links.findById(old.id).shouldBeNull()
                recycledFiles().single().originalPath shouldBe "/movies/River, Quiet/movie.avi"
            }
        }

        test("both files stay when the new one can't be analyzed") {
            with(create()) {
                val old = addPresent("/movies/River, Quiet/movie.avi", ids("movie"))
                library.analyzedState = LifecycleState.FAILED
                val id = addMovieDownload()
                run(id) shouldBe ImportProgress.FINISHED
                filesIn("/movies") shouldHaveSize 2
                links.findById(old.id).shouldNotBeNull()
                recycledFiles().shouldBeEmpty()
            }
        }

        test("both files stay when the user wants that") {
            with(create()) {
                addPresent("/movies/River, Quiet/movie.avi", ids("movie"))
                val id = addMovieDownload { it.copy(keepsOthers = true) }
                run(id) shouldBe ImportProgress.FINISHED
                filesIn("/movies") shouldHaveSize 2
            }
        }

        test("the file of another version stays") {
            with(create()) {
                val first = addVersion("movie", 1)
                val second = addVersion("movie", 2)
                addPresent("/movies/4K/movie.mkv", ids("movie"), release = releaseOf(second.id, "Quiet.River.2024.2160p.WEB-DL.x265-GROUP"))
                addPresent("/movies/HD/movie.mkv", ids("movie"), release = releaseOf(first.id, "Quiet.River.2024.720p.WEB-DL.x264-GROUP"))
                val id = addMovieDownload { it.copy(versionId = first.id) }
                run(id) shouldBe ImportProgress.FINISHED
                recycledFiles().map { it.originalPath } shouldContainExactly listOf("/movies/HD/movie.mkv")
                fs.getPath("/movies/4K/movie.mkv").exists() shouldBe true
            }
        }

        context("files that only a person may replace") {
            suspend fun ImportFixture.addWanted(change: (WantedVersionRow) -> WantedVersionRow = { it }): WantedVersionRow =
                addVersion("movie", change = change).also { wantedItems.save(listOf(createWantedItem(it))) }

            suspend fun ImportFixture.shouldKeepFile(
                version: WantedVersionRow,
                chosenBy: ChosenBy,
            ) {
                val id = addMovieDownload {
                    it.copy(startedBy = AcquisitionStart.PLANNED_SEARCH, versionId = version.id, chosenBy = chosenBy)
                }
                run(id) shouldBe ImportProgress.FINISHED
                markOf(MOVIE_PATH) shouldBe "old"
                filesIn("/movies") shouldHaveSize 1
                recycledFiles().shouldBeEmpty()
            }

            for (chosenBy in listOf(ChosenBy.SERVER, ChosenBy.SEARCH_NOW)) {
                test("one that nobody has imported, for $chosenBy") {
                    with(create()) {
                        val version = addWanted()
                        addPresent(MOVIE_PATH, ids("movie"))
                        shouldKeepFile(version, chosenBy)
                    }
                }

                test("a restored one that belongs to no version, for $chosenBy") {
                    with(create()) {
                        val version = addWanted()
                        val release = releaseOf(null, "Quiet.River.2024.720p.WEB-DL.x264-GROUP", tier = 2)
                        addPresent(MOVIE_PATH, ids("movie"), release = release)
                        shouldKeepFile(version, chosenBy)
                    }
                }

                test("one that is better than the measured file, for $chosenBy") {
                    with(create()) {
                        val version = addWanted()
                        val release = releaseOf(version.id, "Quiet.River.2024.1080p.WEB-DL.x264-GROUP", tier = 0)
                        addPresent(MOVIE_PATH, ids("movie"), createVideo(mark = "old"), release)
                        shouldKeepFile(version, chosenBy)
                    }
                }

                test("one that somebody wants to keep since the download has started, for $chosenBy") {
                    with(create()) {
                        val version = addWanted()
                        wantedItems.update(version.id, version.metadataId) { it.copy(keepsFile = true) }
                        val release = releaseOf(version.id, "Quiet.River.2024.720p.WEB-DL.x264-GROUP", tier = 2)
                        addPresent(MOVIE_PATH, ids("movie"), release = release)
                        shouldKeepFile(version, chosenBy)
                    }
                }

                for (height in listOf(null, 2160)) {
                    test("one whose name has no resolution, measured as $height, for $chosenBy") {
                        with(create()) {
                            val version = addWanted()
                            val release = releaseOf(version.id, "Quiet.River.2024.WEB-DL.x264-GROUP")
                            val link = addPresent(MOVIE_PATH, ids("movie"), release = release)
                            if (height != null) links.insertStreamDetails(listOf(createStream(link, height)))
                            shouldKeepFile(version, chosenBy)
                        }
                    }
                }

                test("one of another edition that only the library knows, for $chosenBy") {
                    with(create()) {
                        val version = addWanted()
                        val release = releaseOf(version.id, "Quiet.River.2024.720p.WEB-DL.x264-GROUP", tier = 2)
                        addPresent(MOVIE_PATH, ids("movie"), release = release)
                        db.execute("UPDATE media_link SET edition = 'Extended'")
                        shouldKeepFile(version, chosenBy)
                    }
                }
            }

            for (chosenBy in listOf(ChosenBy.SERVER, ChosenBy.SEARCH_NOW)) {
                test("a movie whose file was deleted during the download only comes back when a person wants that, for $chosenBy") {
                    with(create()) {
                        val version = addWanted()
                        for (state in listOf(WantedFileState.GONE, WantedFileState.BELOW_TARGET, WantedFileState.UNKNOWN_SOURCE)) {
                            wantedItems.save(listOf(createWantedItem(version).copy(fileState = state)))
                            val id = addMovieDownload(id = state.name) {
                                it.copy(startedBy = AcquisitionStart.PLANNED_SEARCH, versionId = version.id, chosenBy = chosenBy)
                            }
                            run(id)
                            shouldNeedAttention(id, AcquisitionReason.FILE_DELETED)
                            filesIn("/movies").shouldBeEmpty()
                            dao.update(id) { it.copy(state = AcquisitionState.CANCELLED) }
                        }
                        wantedItems.save(listOf(createWantedItem(version)))
                        val id = addMovieDownload {
                            it.copy(startedBy = AcquisitionStart.PLANNED_SEARCH, versionId = version.id, chosenBy = chosenBy)
                        }
                        run(id) shouldBe ImportProgress.FINISHED
                        filesIn("/movies") shouldHaveSize 1
                    }
                }
            }

            test("a person gets the release that was chosen, also when the file was deleted") {
                with(create()) {
                    val version = addWanted()
                    wantedItems.save(listOf(createWantedItem(version).copy(fileState = WantedFileState.GONE)))
                    val id = addMovieDownload { it.copy(versionId = version.id, chosenBy = ChosenBy.PERSON) }
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/movies") shouldHaveSize 1
                }
            }

            test("nothing is written once another program takes care of the movie") {
                with(create()) {
                    val source = createImportSource()
                    ImportSourceDao(db).save(source)
                    val version = addWanted { it.copy(managedBy = source.id) }
                    val id = addMovieDownload {
                        it.copy(startedBy = AcquisitionStart.FEED, versionId = version.id, chosenBy = ChosenBy.SERVER)
                    }
                    run(id)
                    shouldNeedAttention(id, AcquisitionReason.MANAGED_ELSEWHERE)
                    filesIn("/movies").shouldBeEmpty()
                }
            }
        }

        context("downloads that the server has chosen") {
            fun automatic(version: WantedVersionId) =
                { row: AcquisitionRow ->
                    row.copy(startedBy = AcquisitionStart.PLANNED_SEARCH, versionId = version)
                }

            test("replace a worse file of the same version") {
                with(create()) {
                    val version = addVersion("movie")
                    val release = releaseOf(version.id, "Quiet.River.2024.720p.WEB-DL.x264-GROUP", tier = 2)
                    addPresent(MOVIE_PATH, ids("movie"), release = release)
                    val id = addMovieDownload(change = automatic(version.id))
                    run(id) shouldBe ImportProgress.FINISHED
                    markOf(MOVIE_PATH) shouldBe "new"
                }
            }

            test("never replace a file that wasn't imported") {
                with(create()) {
                    val version = addVersion("movie")
                    addPresent(MOVIE_PATH, ids("movie"))
                    val id = addMovieDownload(change = automatic(version.id))
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    markOf(MOVIE_PATH) shouldBe "old"
                    recycledFiles().shouldBeEmpty()
                }
            }

            test("don't replace a file only because the points of the profile have changed") {
                with(create()) {
                    val version = addVersion("movie")
                    val profiles = QualityProfileDao(db)
                    val preference = Preference(
                        conditions = listOf(PreferenceCondition.OfGroup("GROUP")),
                        effect = PreferenceEffect.PREFER,
                        points = 100,
                    )
                    val profile = profiles.find(version.qualityProfileId).shouldNotBeNull().toProfile()
                    profiles.save(profile.copy(targetPoints = 500, preferences = listOf(preference)).toRow())
                    val name = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
                    addPresent(MOVIE_PATH, ids("movie"), release = releaseOf(version.id, name, tier = 0).copy(points = 0))
                    val id = addMovieDownload(change = { automatic(version.id)(it).copy(points = 100) })
                    run(id) shouldBe ImportProgress.FINISHED
                    markOf(MOVIE_PATH) shouldBe "old"
                    dao.findItems(id).single().state shouldBe AcquisitionItemState.SKIPPED
                }
            }

            test("aren't imported when the present file is as good") {
                with(create()) {
                    val version = addVersion("movie")
                    val name = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
                    addPresent(MOVIE_PATH, ids("movie"), release = releaseOf(version.id, name, tier = 0))
                    val id = addMovieDownload(change = automatic(version.id))
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    markOf(MOVIE_PATH) shouldBe "old"
                    dao.findItems(id).single().state shouldBe AcquisitionItemState.SKIPPED
                    eventKinds(id) shouldContainExactly listOf(AcquisitionEventKind.STARTED)
                }
            }
        }

        context("files that are in the way") {
            test("nobody loses a file that the library doesn't know") {
                with(create()) {
                    fs.getPath(MOVIE_PATH).createParentDirectories().writeBytes(createVideo(mark = "private"))
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    row(id).reasonDetail shouldBe "Quiet River (2024).mkv"
                    markOf(MOVIE_PATH) shouldBe "private"
                    filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)

                    // Trying again changes nothing, only the choice to replace it does.
                    retry(id)
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    retry(id, replacesFile = true)
                    row(id).state shouldBe AcquisitionState.SEEDING
                    markOf(MOVIE_PATH) shouldBe "new"
                    markOf(recycledFiles().single().path) shouldBe "private"
                }
            }

            test("the other episodes of a file are named before somebody replaces it") {
                with(create()) {
                    addPresent(EPISODE_PATH, ids("e1", "e2"))
                    val id = addEpisodeDownload("S01E01", items = ids("e1"))
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    row(id).reasonDetail shouldBe "Dark Harbor - S01E01 - Title 1.mkv, which also has S1 E2"
                }
            }

            test("the same file at its place is only added") {
                with(create()) {
                    val id = addMovieDownload()
                    fs.getPath(MOVIE_PATH).parent.createDirectories()
                    operations.link(fs.getPath(MOVIE_PATH), fs.getPath(downloaded(id).single()))
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    links.findByFilePath(MOVIE_PATH).shouldNotBeNull()
                }
            }

            test("a file that appears at the last moment stays") {
                with(create()) {
                    operations.canLink = false
                    operations.beforeRename = { target -> target.writeBytes(createVideo(mark = "private")) }
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    markOf(MOVIE_PATH) shouldBe "private"
                    filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                }
            }

            test("two files of a download never get the same path") {
                val settings = { row: LibraryImportRow ->
                    row.copy(filePattern = "{Series Title} - {Air-Date}")
                }
                with(ImportFixture(db, fs).prepare(showSettings = settings)) {
                    val id = addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"))
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    retry(id, replacesFile = true)
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    marksIn("/tv") shouldContainExactly listOf("new S01E01")
                    recycledFiles().shouldBeEmpty()
                }
            }
        }

        context("disks") {
            test("a full disk is waited for") {
                with(create()) {
                    operations.canLink = false
                    operations.freeBytes = 1_000
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.WAITING
                    row(id).waitingReason shouldBe AcquisitionWaitingReason.NOT_ENOUGH_SPACE
                    filesIn("/movies").shouldBeEmpty()

                    operations.freeBytes = 100_000_000_000
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).run { state to waitingReason } shouldBe (AcquisitionState.SEEDING to null)
                }
            }

            test("a disk that gets full in the middle leaves nothing behind") {
                with(create()) {
                    val old = addReplaceable(MOVIE_PATH, ids("movie"))
                    operations.canLink = false
                    operations.isFullWhileCopying = true
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.WAITING
                    row(id).waitingReason shouldBe AcquisitionWaitingReason.NOT_ENOUGH_SPACE
                    filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                    markOf(MOVIE_PATH) shouldBe "old"
                    links.findByFilePath(MOVIE_PATH)?.id shouldBe old.id
                }
            }

            for (isUsed in listOf(false, true)) {
                test("a new folder that isn't needed anymore ${if (isUsed) "stays when it has other files" else "is deleted"}") {
                    val messages = ListAppender<ILoggingEvent>().apply { start() }
                    val logger = LoggerFactory.getLogger(FileImporter::class.java) as Logger
                    logger.addAppender(messages)
                    try {
                        with(create()) {
                            val folder = fs.getPath(MOVIE_PATH).parent
                            val other = folder.resolve("other.txt")
                            operations.canLink = false
                            operations.isFullWhileCopying = true
                            operations.onChange = { if (isUsed && folder.exists() && other.notExists()) other.writeText("other") }
                            run(addMovieDownload()) shouldBe ImportProgress.WAITING
                            folder.exists() shouldBe isUsed
                            other.exists() shouldBe isUsed
                        }
                        messages.list.filter { "empty folder" in it.formattedMessage }.shouldBeEmpty()
                    } finally {
                        logger.detachAppender(messages)
                    }
                }
            }

            test("a disk without room for a folder is waited for") {
                with(create()) {
                    operations.isFull = true
                    operations.freeBytes = 1_000
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.WAITING
                    row(id).waitingReason shouldBe AcquisitionWaitingReason.NOT_ENOUGH_SPACE
                    filesIn("/movies").shouldBeEmpty()
                    operations.isFull = false
                    operations.freeBytes = 100_000_000_000
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                }
            }

            test("a disk without write access needs a person") {
                with(create()) {
                    addReplaceable(MOVIE_PATH, ids("movie"))
                    operations.isReadOnly = true
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.NOT_WRITABLE)
                    markOf(MOVIE_PATH) shouldBe "old"

                    operations.isReadOnly = false
                    retry(id) shouldBe ImportProgress.FINISHED
                    markOf(MOVIE_PATH) shouldBe "new"
                }
            }

            test("a disconnected library is waited for") {
                with(create()) {
                    library.isConnected = false
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.WAITING
                    row(id).waitingReason shouldBe AcquisitionWaitingReason.LIBRARY_DISCONNECTED
                    filesIn("/movies").shouldBeEmpty()
                    library.isConnected = true
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                }
            }

            test("a folder that leads out of the library isn't written to") {
                with(create()) {
                    fs.getPath("/private").createDirectories()
                    fs.getPath("/movies/Quiet River (2024)").createSymbolicLinkPointingTo(fs.getPath("/private"))
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.NOT_WRITABLE)
                    filesIn("/private").shouldBeEmpty()
                }
            }
        }

        context("the client") {
            test("one that doesn't answer is waited for") {
                with(create()) {
                    contents.isUnreachable = true
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.WAITING
                    row(id).waitingReason shouldBe AcquisitionWaitingReason.CLIENT_UNREACHABLE
                    contents.isUnreachable = false
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                }
            }

            test("a download that somebody has removed needs a person") {
                with(create()) {
                    contents.isGone = true
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.REMOVED_IN_CLIENT)
                }
            }

            test("a deleted file changes nothing in the library") {
                with(create()) {
                    addPresent(MOVIE_PATH, ids("movie"))
                    val id = addMovieDownload()
                    fs.getPath(downloaded(id).single()).deleteExisting()
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FOLDER_NOT_FOUND)
                    markOf(MOVIE_PATH) shouldBe "old"
                }
            }

            test("a file that has changed since isn't used") {
                with(create()) {
                    addPresent(MOVIE_PATH, ids("movie"))
                    val id = addMovieDownload()
                    fs.getPath(downloaded(id).single()).writeBytes(createVideo(megabytes = 1.2, mark = "other"))
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.CLIENT_ERROR)
                    markOf(MOVIE_PATH) shouldBe "old"
                }
            }

            test("links in a download aren't followed") {
                with(create()) {
                    val id = addMovieDownload()
                    val file = fs.getPath(downloaded(id).single())
                    val private = fs.getPath("/private/video.mkv").createParentDirectories()
                    file.moveTo(private)
                    file.createSymbolicLinkPointingTo(private)
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FOLDER_NOT_FOUND)
                    filesIn("/movies").shouldBeEmpty()
                }
            }
        }

        test("a file that is being played is replaced later, but not never") {
            with(create()) {
                val old = addReplaceable(MOVIE_PATH, ids("movie"))
                playing += old.id
                val id = addMovieDownload()
                run(id) shouldBe ImportProgress.WAITING
                row(id).waitingReason shouldBe AcquisitionWaitingReason.FILE_IN_USE
                markOf(MOVIE_PATH) shouldBe "old"

                clock.advance(11.hours)
                run(id) shouldBe ImportProgress.WAITING
                clock.advance(2.hours)
                run(id) shouldBe ImportProgress.FINISHED
                markOf(MOVIE_PATH) shouldBe "new"
            }
        }

        context("episodes") {
            test("one episode doesn't replace a file with two") {
                with(create()) {
                    val old = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E01-E02 - Both.mkv"
                    addPresent(old, ids("e1", "e2"))
                    val id = addEpisodeDownload("S01E01", items = ids("e1"))
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/tv") shouldContainExactlyInAnyOrder listOf(old, EPISODE_PATH)
                    recycledFiles().shouldBeEmpty()
                }
            }

            test("a file with two at the path of the new one needs a person") {
                with(create()) {
                    addPresent(EPISODE_PATH, ids("e1", "e2"))
                    val id = addEpisodeDownload("S01E01", items = ids("e1"))
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    markOf(EPISODE_PATH) shouldBe "old"
                }
            }

            test("a file with two episodes replaces both") {
                with(create()) {
                    addReplaceable(EPISODE_PATH, ids("e1"))
                    addReplaceable("/tv/Dark Harbor/Season 01/Dark Harbor - S01E02 - Title 2.mkv", ids("e2"))
                    val id = addEpisodeDownload("S01E01E02", items = ids("e1", "e2"))
                    run(id) shouldBe ImportProgress.FINISHED
                    val path = filesIn("/tv").single()
                    path shouldStartWith "/tv/Dark Harbor/Season 01/Dark Harbor - S01E01-E02 - "
                    links.findAdditionalEpisodeIds(links.findByFilePath(path)!!.id) shouldContainExactly ids("e2")
                    recycledFiles() shouldHaveSize 2
                    TvFileNameParser().parseFileName(fs.getPath(path)).shouldBeInstanceOf<ParsedFileNameResult.Tv.EpisodeFile>().run {
                        Triple(seasonNumber, episodeNumber, lastEpisodeNumber) shouldBe Triple(1, 1, 2)
                    }
                }
            }

            test("two files replace the one that had both episodes") {
                with(create()) {
                    addReplaceable("/tv/Dark Harbor/Season 01/Dark Harbor - S01E01-E02 - Both.mkv", ids("e1", "e2"))
                    val id = addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"))
                    run(id) shouldBe ImportProgress.FINISHED
                    marksIn("/tv/Dark Harbor") shouldContainExactlyInAnyOrder listOf("new S01E01", "new S01E02")
                    recycledFiles() shouldHaveSize 1
                }
            }

            test("a season without all episodes is imported as far as it goes") {
                with(create()) {
                    val id = addEpisodeDownload("S01E01", "S01E03", items = ids("e1", "e2", "e3"))
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    dao.findItems(id).associate { it.metadataId.value to it.state } shouldBe mapOf(
                        "e1" to AcquisitionItemState.IMPORTED,
                        "e2" to AcquisitionItemState.NOT_INCLUDED,
                        "e3" to AcquisitionItemState.IMPORTED,
                    )
                }
            }

            test("a broken episode is left out") {
                with(create()) {
                    val files = mapOf(
                        "Dark.Harbor.S01E01.mkv" to createVideo(mark = "good"),
                        "Dark.Harbor.S01E02.mkv" to ByteArray(1_500_000),
                    )
                    val id = addDownload("Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP", "show", ids("e1", "e2"), files)
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/tv") shouldContainExactly listOf(EPISODE_PATH)
                    file(id, 1).run { step to problem } shouldBe (ImportStep.SKIPPED to AcquisitionReason.BROKEN_FILE)
                }
            }

            test("the names follow the order of the files, not what is shown") {
                with(create()) {
                    val places = listOf(2, 1, 3).mapIndexed { index, number -> EpisodePlace(1, index + 1, "tmdb:tv:7-1-$number") }
                    orders.save(MetadataId("show"), ShowOrder(files = "dvd"), places)
                    val id = addEpisodeDownload("S01E01", items = ids("e2"))
                    run(id) shouldBe ImportProgress.FINISHED
                    val path = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E01 - Title 2.mkv"
                    filesIn("/tv") shouldContainExactly listOf(path)
                    links.findByFilePath(path)?.metadataId shouldBe MetadataId("e2")
                }
            }

            test("present folders keep their names") {
                with(create()) {
                    val folder = "/tv/Harbor, Dark [uncut]/Season 1"
                    addPresent("$folder/episode 2.mkv", ids("e2"))
                    val version = addVersion("show")
                    val id = addEpisodeDownload("S01E01", items = ids("e1")) { it.copy(versionId = version.id) }
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/tv") shouldContainExactlyInAnyOrder
                        listOf("$folder/episode 2.mkv", "$folder/Dark Harbor - S01E01 - Title 1.mkv")
                    wanted.findVersion(version.id)?.folder shouldBe "Harbor, Dark [uncut]"
                }
            }

            test("files that nobody can tell apart are assigned by a person") {
                with(create()) {
                    val files = mapOf("first.mkv" to createVideo(mark = "a"), "second.mkv" to createVideo(mark = "b"))
                    val id = addDownload("Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP", "show", ids("e1", "e2"), files)
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILES_UNCLEAR)
                    filesIn("/tv").shouldBeEmpty()
                }
            }
        }

        test("the scanner reads the same movie and episode from the new names") {
            with(create()) {
                run(addMovieDownload())
                run(addEpisodeDownload("S01E01", items = ids("e1"), id = "episode"))
                MovieFileNameParser().parseFileName(fs.getPath(MOVIE_PATH)) shouldBe ParsedFileNameResult.MovieFile("Quiet River", 2024)
                TvFileNameParser().parseFileName(fs.getPath(EPISODE_PATH)).shouldBeInstanceOf<ParsedFileNameResult.Tv.EpisodeFile>().run {
                    seasonNumber to episodeNumber shouldBe (1 to 1)
                }
                filesIn("/tv") shouldContainExactly listOf(EPISODE_PATH)
            }
        }

        test("a file that somebody saved in the library stays as it is") {
            with(create()) {
                listOf(MOVIE_PATH, "/movies/Quiet River (2024)/Quiet.River.2024.1080p-GROUP.mkv").forEachIndexed { index, path ->
                    val folder = path.substringBeforeLast('/')
                    contents.folders["$index"] = folder
                    val name = path.substringAfterLast('/')
                    val video = mapOf(name to createVideo(mark = "new"))
                    val id = addDownload("Quiet.River.2024", "movie", ids("movie"), video, "$index") { it.copy(isBorrowed = true) }
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    filesIn("/movies") shouldContainExactly listOf(path)
                    links.findByFilePath(path)?.metadataId shouldBe MetadataId("movie")
                    recycledFiles().shouldBeEmpty()
                    fs.getPath(path).deleteExisting()
                    links.all().forEach { links.deleteById(it.id) }
                }
            }
        }

        test("names of the library don't have the tag for the client") {
            with(ImportFixture(db, fs).prepare(movieSettings = { it.copy(filePattern = "{Movie Title} {Original Filename}") })) {
                val id = addDownload(
                    "Quiet.River.2024",
                    "movie",
                    ids("movie"),
                    mapOf("Quiet.River.2024 [anystream-0123456789abcdef01234567].mkv" to createVideo()),
                )
                run(id) shouldBe ImportProgress.FINISHED
                filesIn("/movies").single().substringAfterLast('/') shouldBe "Quiet River Quiet.River.2024.mkv"
            }
        }

        test("subtitles get the name of their video and their language") {
            with(create()) {
                val name = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
                val text = "1\n00:00:01,000 --> 00:00:02,000\nHello\n".encodeToByteArray()
                val files = mapOf(
                    "$name/$name.mkv" to createVideo(),
                    "$name/$name.eng.forced.srt" to text,
                    "$name/Subs/2_German.srt" to text,
                    "$name/Subs/3_German.srt" to text,
                    "$name/info.nfo" to text,
                )
                val id = addDownload(name, "movie", ids("movie"), files)
                run(id) shouldBe ImportProgress.FINISHED
                val stem = MOVIE_PATH.removeSuffix(".mkv")
                filesIn("/movies") shouldContainExactlyInAnyOrder
                    listOf(MOVIE_PATH, "$stem.en.forced.srt", "$stem.de.srt", "$stem.de-2.srt")
                links.findByFilePath("$stem.de.srt")?.metadataId shouldBe MetadataId("movie")
                links.findByFilePath("$stem.de-2.srt")?.metadataId shouldBe MetadataId("movie")
                dao.findFiles(id).single { it.step == ImportStep.SKIPPED }.sourcePath shouldBe "$name/info.nfo"
                // What a user changes in it has to stay out of the torrent.
                file(id, 1).transfer shouldBe FileTransfer.COPY
            }
        }

        context("subtitles that the library has already") {
            val name = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
            val stem = MOVIE_PATH.removeSuffix(".mkv")

            suspend fun ImportFixture.addWithSubtitles(vararg subtitles: Pair<String, String>): AcquisitionId {
                contents.isRemoved = true
                val texts = subtitles.associate { (path, text) -> path to text.encodeToByteArray() }
                return addDownload(name, "movie", ids("movie"), mapOf("$name/$name.mkv" to createVideo()) + texts) { it.fromUsenet() }
            }

            test("others with the same name stay, and the new ones get a number") {
                with(create()) {
                    fs.getPath("$stem.en.srt").createParentDirectories().writeText("mine")
                    val id = addWithSubtitles("$name/$name.en.srt" to "first", "$name/Subs/3_English.srt" to "second")
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/movies").filter { it.endsWith(".srt") }.associateWith { fs.getPath(it).readText() } shouldBe
                        mapOf("$stem.en.srt" to "mine", "$stem.en-2.srt" to "first", "$stem.en-3.srt" to "second")
                    row(id).clientRemoval shouldBe AcquisitionRemoval.WITH_FILES
                }
            }

            test("the same ones aren't added twice") {
                with(create()) {
                    fs.getPath("$stem.en.srt").createParentDirectories().writeText("first")
                    val id = addWithSubtitles("$name/$name.en.srt" to "first")
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/movies") shouldContainExactlyInAnyOrder listOf(MOVIE_PATH, "$stem.en.srt")
                    file(id, 1).run { step to problem } shouldBe (ImportStep.SKIPPED to AcquisitionReason.FILE_EXISTS)
                    removals.isCompletelyImported(id) shouldBe true
                }
            }

            test("others that appear at the last moment stay as well") {
                with(create()) {
                    operations.beforeRename = { target -> if (target.toString() == "$stem.en.srt") target.writeText("mine") }
                    val id = addWithSubtitles("$name/$name.en.srt" to "first")
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/movies") shouldContainExactlyInAnyOrder listOf(MOVIE_PATH, "$stem.en.srt", "$stem.en-2.srt")
                    fs.getPath("$stem.en.srt").readText() shouldBe "mine"
                    fs.getPath("$stem.en-2.srt").readText() shouldBe "first"
                }
            }
        }

        context("what is in the file counts") {
            test("a broken video fails and is blocked") {
                with(create()) {
                    addPresent(MOVIE_PATH, ids("movie"))
                    val id = addMovieDownload(video = ByteArray(1_500_000)) { it.copy(isPrivate = false) }
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).run { Triple(state, reason, clientRemoval) } shouldBe
                        Triple(AcquisitionState.FAILED, AcquisitionReason.BROKEN_FILE, AcquisitionRemoval.WITH_REFUSED_FILES)
                    eventKinds(id) shouldContainExactly listOf(AcquisitionEventKind.FAILED, AcquisitionEventKind.STARTED)
                    history.findBlocked(ContentAccess.All).releases shouldHaveSize 1
                    markOf(MOVIE_PATH) shouldBe "old"
                }
            }

            test("a video that can't be checked isn't a broken one") {
                with(create()) {
                    library.canMeasure = false
                    val id = addMovieDownload { it.copy(isPrivate = false) }
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.NOT_CHECKED)
                    row(id).clientRemoval.shouldBeNull()
                    history.findBlocked(ContentAccess.All).releases.shouldBeEmpty()
                    downloaded(id) shouldHaveSize 1
                    library.canMeasure = true
                    retry(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                }
            }

            test("a torrent of a private tracker isn't removed early") {
                with(create()) {
                    contents.keptReason = AcquisitionKeptReason.PRIVATE_TRACKER
                    val id = addMovieDownload(video = ByteArray(1_500_000)) { it.copy(isPrivate = true) }
                    run(id)
                    row(id).run { state to clientRemoval } shouldBe (AcquisitionState.FAILED to null)
                }
            }

            test("a person can take a video that isn't as good as it says") {
                with(create()) {
                    val version = addVersion("movie")
                    val id = addMovieDownload(createVideo(height = 480)) { it.copy(versionId = version.id) }
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.WRONG_QUALITY)
                    filesIn("/movies").shouldBeEmpty()
                    retry(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                }
            }

            for (start in listOf(AcquisitionStart.PLANNED_SEARCH, AcquisitionStart.SEARCH_RESULT, AcquisitionStart.NEXT_RELEASE)) {
                test("nobody is asked about a $start, as there can be another release") {
                    with(create()) {
                        val version = addVersion("movie")
                        val id = addMovieDownload(createVideo(height = 480)) { it.copy(versionId = version.id, startedBy = start) }
                        run(id) shouldBe ImportProgress.FINISHED
                        row(id).run { state to reason } shouldBe (AcquisitionState.FAILED to AcquisitionReason.WRONG_QUALITY)
                    }
                }
            }
        }

        context("what isn't surely the fault of the release needs a person") {
            val starts = listOf(AcquisitionStart.USER, AcquisitionStart.SEARCH_RESULT, AcquisitionStart.NEXT_RELEASE, AcquisitionStart.FEED)

            /** Nothing is lost, and the release can be downloaded again. */
            suspend fun ImportFixture.shouldAsk(
                id: AcquisitionId,
                reason: AcquisitionReason,
            ) {
                run(id) shouldBe ImportProgress.FINISHED
                shouldNeedAttention(id, reason)
                row(id).clientRemoval.shouldBeNull()
                history.findBlocked(ContentAccess.All).releases.shouldBeEmpty()
            }

            for (start in starts) {
                test("an anime episode without its season, after $start") {
                    with(create()) {
                        val files = mapOf("[Group] Dark Harbor - 01 [1080p].mkv" to createVideo())
                        val id = addDownload("[Group] Dark Harbor S2 - 01 [1080p]", "show", ids("e2"), files) { it.copy(startedBy = start) }
                        shouldAsk(id, AcquisitionReason.FILES_UNCLEAR)
                    }
                }

                test("a movie whose video was left out in the client, after $start") {
                    for (name in listOf("info.nfo", "sample.mkv")) {
                        withClue(name) {
                            val (connection, own) = createTestDatabase()
                            connection.use {
                                ImportFixture(own, fs, "/$name").prepare().run {
                                    val files = mapOf(name to createVideo(megabytes = 0.1))
                                    val release = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
                                    val id = addDownload(release, "movie", ids("movie"), files) { it.copy(startedBy = start) }
                                    contents.unwanted[id.value] = listOf(ClientFile(1, "$release.mkv", 1_500_000))
                                    shouldAsk(id, AcquisitionReason.FILES_UNCLEAR)
                                }
                            }
                        }
                    }
                }

                test("a silent movie, after $start") {
                    with(create()) {
                        val id = addMovieDownload(createVideo(language = SILENT)) { it.copy(startedBy = start) }
                        shouldAsk(id, AcquisitionReason.NO_SOUND)
                        filesIn("/movies").shouldBeEmpty()
                        retry(id) shouldBe ImportProgress.FINISHED
                        row(id).state shouldBe AcquisitionState.SEEDING
                        filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                    }
                }
            }

            test("a short video that a person has chosen, as the known length can be wrong") {
                with(create()) {
                    val id = addMovieDownload(createVideo(minutes = 0))
                    shouldAsk(id, AcquisitionReason.SAMPLE)
                    retry(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                }
            }

            test("every problem of a video is asked about") {
                with(create()) {
                    val version = addVersion("movie")
                    val id = addMovieDownload(createVideo(height = 480, minutes = 0)) { it.copy(versionId = version.id) }
                    shouldAsk(id, AcquisitionReason.SAMPLE)
                    retry(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.WRONG_QUALITY)
                    filesIn("/movies").shouldBeEmpty()
                    retry(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                }
            }

            test("accepting one episode doesn't accept another problem") {
                with(create()) {
                    val files = mapOf(
                        "Dark.Harbor.S01E01.mkv" to createVideo(minutes = 0),
                        "Dark.Harbor.S01E02.mkv" to createVideo(language = SILENT),
                    )
                    val id = addDownload("Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP", "show", ids("e1", "e2"), files)
                    shouldAsk(id, AcquisitionReason.SAMPLE)
                    row(id).reasonDetail shouldBe "Dark.Harbor.S01E01.mkv"
                    file(id, 1).problem.shouldBeNull()
                    retry(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.NO_SOUND)
                    row(id).reasonDetail shouldBe "Dark.Harbor.S01E02.mkv"
                    filesIn("/tv").shouldBeEmpty()
                    retry(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    filesIn("/tv") shouldHaveSize 2
                }
            }

            test("episodes with the same problem are named and accepted together") {
                with(create()) {
                    val files = listOf("Dark.Harbor.S01E01.mkv", "Dark.Harbor.S01E02.mkv").associateWith { createVideo(minutes = 0) }
                    val id = addDownload("Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP", "show", ids("e1", "e2"), files)
                    shouldAsk(id, AcquisitionReason.SAMPLE)
                    row(id).reasonDetail shouldBe "Dark.Harbor.S01E01.mkv, Dark.Harbor.S01E02.mkv"
                    retry(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    filesIn("/tv") shouldHaveSize 2
                }
            }

            test("a silent movie that somebody has accepted doesn't fail for something else") {
                with(create()) {
                    val version = addVersion("movie")
                    val id = addMovieDownload(createVideo(height = 480, language = SILENT)) {
                        it.copy(versionId = version.id, startedBy = AcquisitionStart.NEXT_RELEASE)
                    }
                    shouldAsk(id, AcquisitionReason.NO_SOUND)
                    retry(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.WRONG_QUALITY)
                    retry(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                }
            }

            test("an accepted video isn't asked about again when it replaces a file") {
                with(create()) {
                    addPresent(MOVIE_PATH, ids("movie"))
                    val id = addMovieDownload(createVideo(minutes = 0, mark = "new"))
                    shouldAsk(id, AcquisitionReason.SAMPLE)
                    retry(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    markOf(MOVIE_PATH) shouldBe "old"
                    retry(id, replacesFile = true) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    markOf(MOVIE_PATH) shouldBe "new"
                }
            }

            test("replacing a file doesn't accept an episode that was left out") {
                with(create()) {
                    addPresent(EPISODE_PATH, ids("e1"))
                    val files = mapOf(
                        "Dark.Harbor.S01E01.mkv" to createVideo(mark = "new"),
                        "Dark.Harbor.S01E02.mkv" to createVideo(language = SILENT),
                    )
                    val id = addDownload("Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP", "show", ids("e1", "e2"), files) {
                        it.copy(startedBy = AcquisitionStart.NEXT_RELEASE)
                    }
                    shouldAsk(id, AcquisitionReason.FILE_EXISTS)
                    retry(id, replacesFile = true) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    filesIn("/tv") shouldContainExactly listOf(EPISODE_PATH)
                    markOf(EPISODE_PATH) shouldBe "new"
                    file(id, 1).run { step to problem } shouldBe (ImportStep.SKIPPED to AcquisitionReason.NO_SOUND)
                }
            }

            test("a program is refused, whatever was left out") {
                with(create()) {
                    val files = mapOf("setup.exe" to ByteArray(10))
                    val id = addDownload("Quiet.River.2024.1080p.WEB-DL.x264-GROUP", "movie", ids("movie"), files)
                    contents.unwanted[id.value] = listOf(ClientFile(1, "movie.mkv", 1_500_000))
                    run(id)
                    row(id).run { state to reason } shouldBe (AcquisitionState.FAILED to AcquisitionReason.DANGEROUS_FILE)
                }
            }

            test("a broken episode is refused, although the server left out another episode") {
                with(create()) {
                    val files = mapOf("Dark.Harbor.S01E01.mkv" to ByteArray(1_500_000))
                    val id = addDownload("Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP", "show", ids("e1"), files)
                    contents.unwanted[id.value] = listOf(ClientFile(1, "Dark.Harbor.S01E02.mkv", 1_500_000))
                    run(id)
                    row(id).run { state to reason } shouldBe (AcquisitionState.FAILED to AcquisitionReason.BROKEN_FILE)
                }
            }

            test("an episode without sound doesn't stop the others") {
                with(create()) {
                    val files = mapOf(
                        "Dark.Harbor.S01E01.mkv" to createVideo(mark = "good"),
                        "Dark.Harbor.S01E02.mkv" to createVideo(language = SILENT),
                    )
                    val id = addDownload("Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP", "show", ids("e1", "e2"), files) {
                        it.copy(startedBy = AcquisitionStart.NEXT_RELEASE)
                    }
                    run(id)
                    row(id).state shouldBe AcquisitionState.SEEDING
                    file(id, 1).run { step to problem } shouldBe (ImportStep.SKIPPED to AcquisitionReason.NO_SOUND)
                    // So the download isn't removed.
                    removals.isCompletelyImported(id) shouldBe false
                }
            }
        }

        test("nothing is imported into a library without patterns") {
            with(create()) {
                imports.delete(movies.libraryId)
                val id = addMovieDownload()
                run(id) shouldBe ImportProgress.FINISHED
                shouldNeedAttention(id, AcquisitionReason.IMPORT_NOT_SET_UP)
                filesIn("/movies").shouldBeEmpty()
            }
        }

        test("a stopped import doesn't start another file") {
            with(create()) {
                val id = addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"))
                downloads.run(id) { filesIn("/tv").isNotEmpty() } shouldBe ImportProgress.FINISHED
                row(id).state shouldBe AcquisitionState.IMPORTING
                filesIn("/tv") shouldContainExactly listOf(EPISODE_PATH)
                run(id) shouldBe ImportProgress.FINISHED
                filesIn("/tv") shouldHaveSize 2
            }
        }

        context("files that a client still has") {
            test("those of another download stay next to the new one") {
                with(create()) {
                    val old = "/movies/Quiet River (2024)/Old.Name.mkv"
                    addPresent(old, ids("movie"))
                    contents.shared.add(fs.getPath(old))
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    filesIn("/movies") shouldContainExactlyInAnyOrder listOf(old, MOVIE_PATH)
                    recycledFiles().shouldBeEmpty()
                }
            }

            test("one at the path of the new file is only replaced when a person wants that") {
                with(create()) {
                    addPresent(MOVIE_PATH, ids("movie"))
                    contents.shared.add(fs.getPath(MOVIE_PATH))
                    val id = addMovieDownload()
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    markOf(MOVIE_PATH) shouldBe "old"
                    filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)

                    states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING)
                    run(id, replacesFile = true) shouldBe ImportProgress.FINISHED
                    markOf(MOVIE_PATH) shouldBe "new"
                }
            }

            test("the only file of a download isn't taken for a hard link when the folder has two paths") {
                with(create()) {
                    val id = addMovieDownload()
                    fs.getPath(MOVIE_PATH).createParentDirectories()
                    Files.createLink(fs.getPath(MOVIE_PATH), fs.getPath(downloaded(id).single()))
                    operations.isMountedTwice = true
                    run(id) shouldBe ImportProgress.FINISHED
                    // The client would delete it after seeding.
                    shouldNeedAttention(id, AcquisitionReason.SAVED_IN_LIBRARY)
                    links.findByFilePath(MOVIE_PATH).shouldBeNull()
                }
            }
        }

        context("a disk that is away in the middle") {
            test("a copy waits for it and leaves nothing behind") {
                with(create()) {
                    operations.canLink = false
                    val id = addMovieDownload()
                    operations.afterCopy = {
                        library.isConnected = false
                        throw IOException("Input/output error")
                    }
                    run(id) shouldBe ImportProgress.WAITING
                    row(id).waitingReason shouldBe AcquisitionWaitingReason.LIBRARY_DISCONNECTED
                    file(id).run { step shouldBe ImportStep.TRANSFERRING }

                    operations.afterCopy = {}
                    library.isConnected = true
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                }
            }

            test("the old file is still replaced when it's back") {
                with(create()) {
                    val old = "/movies/Quiet River (2024)/Old.Name.mkv"
                    addReplaceable(old, ids("movie"))
                    library.analyzedState = LifecycleState.MATCHED
                    val id = addMovieDownload()
                    downloads.run(id) shouldBe ImportProgress.ANALYZING
                    val new = checkNotNull(links.findByFilePath(MOVIE_PATH))
                    links.setLifecycleState(new.id, LifecycleState.READY)

                    val away = fs.getPath("/away.mkv")
                    fs.getPath(MOVIE_PATH).moveTo(away)
                    library.isConnected = false
                    run(id) shouldBe ImportProgress.WAITING
                    row(id).waitingReason shouldBe AcquisitionWaitingReason.LIBRARY_DISCONNECTED
                    away.moveTo(fs.getPath(MOVIE_PATH))
                    library.isConnected = true
                    run(id) shouldBe ImportProgress.FINISHED
                    filesIn("/movies") shouldContainExactly listOf(MOVIE_PATH)
                }
            }

            test("a temporary file that can't be deleted isn't forgotten") {
                with(create()) {
                    operations.canLink = false
                    val id = addMovieDownload()
                    operations.afterCopy = {
                        operations.isReadOnly = true
                        throw IOException("Read-only file system")
                    }
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.NOT_WRITABLE)
                    filesIn("/movies") shouldHaveSize 1

                    operations.afterCopy = {}
                    operations.isReadOnly = false
                    states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.CANCELLED)
                    history.cleanUp()
                    filesIn("/movies").shouldBeEmpty()
                    file(id).step shouldBe ImportStep.PLANNED
                }
            }
        }

        test("a file whose name only differs in its case is replaced with its own record") {
            Jimfs
                .newFileSystem(
                    Configuration
                        .osX()
                        .toBuilder()
                        .setWorkingDirectory("/")
                        .build(),
                ).use { disk ->
                    with(ImportFixture(db, disk).prepare()) {
                        val other = MOVIE_PATH.uppercase().replace("/MOVIES/", "/movies/").replace(".MKV", ".mkv")
                        metadata.insertMetadata(createMovie("other", "Other Movie", year = 2020))
                        val old = addPresent(other, ids("other"))
                        val id = addMovieDownload()
                        run(id) shouldBe ImportProgress.FINISHED
                        shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                        states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING)
                        run(id, replacesFile = true) shouldBe ImportProgress.FINISHED
                        row(id).state shouldBe AcquisitionState.SEEDING
                        markOf(MOVIE_PATH) shouldBe "new"
                        recycledFiles().single().run {
                            mediaLinkId shouldBe old.id
                            metadataIds shouldBe ids("other")
                        }
                        links.all() shouldHaveSize 1
                    }
                }
        }

        context("downloads of a person that finish in another order") {
            val chosen = { it: AcquisitionRow -> it.copy(startedBy = AcquisitionStart.SEARCH_RESULT, presentFiles = emptyList()) }

            test("a worse movie that was chosen earlier doesn't replace the better one") {
                with(create()) {
                    val version = addVersion("movie")
                    val first = addMovieDownload(createVideo(mark = "first"), id = "first") { chosen(it).copy(versionId = version.id) }
                    clock.advance(1.minutes)
                    val name = "Quiet.River.2024.2160p.WEB-DL.x265-GROUP"
                    val video = createVideo(height = 2160, mark = "second")
                    val second = addDownload(name, "movie", ids("movie"), mapOf("$name/$name.mkv" to video), "second") {
                        chosen(it).copy(versionId = version.id)
                    }
                    run(second) shouldBe ImportProgress.FINISHED
                    run(first) shouldBe ImportProgress.FINISHED
                    marksIn("/movies") shouldBe listOf("second")
                    recycledFiles().shouldBeEmpty()
                    file(first).run { step to problem } shouldBe (ImportStep.SKIPPED to null)
                }
            }

            test("a season doesn't replace the episode that was chosen after it") {
                with(create()) {
                    val version = addVersion("show")
                    val pack = addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"), id = "pack") {
                        chosen(it).copy(versionId = version.id)
                    }
                    clock.advance(1.minutes)
                    val single = addEpisodeDownload("S01E01", items = ids("e1"), id = "single") { chosen(it).copy(versionId = version.id) }
                    run(single) shouldBe ImportProgress.FINISHED
                    val before = file(single).mediaLinkId
                    run(pack) shouldBe ImportProgress.FINISHED
                    file(pack, 0).step shouldBe ImportStep.SKIPPED
                    file(pack, 1).step shouldBe ImportStep.DONE
                    links.findByMetadataIds(ids("e1"), ContentAccess.All).map { it.id } shouldBe listOf(before)
                    recycledFiles().shouldBeEmpty()
                }
            }

            test("the last choice replaces what an earlier one has imported") {
                with(create()) {
                    val version = addVersion("movie")
                    val first = addMovieDownload(createVideo(mark = "first"), id = "first") { chosen(it).copy(versionId = version.id) }
                    clock.advance(1.minutes)
                    val second = addMovieDownload(createVideo(height = 720, mark = "second"), id = "second") {
                        chosen(it).copy(versionId = version.id, startedBy = AcquisitionStart.USER)
                    }
                    run(first) shouldBe ImportProgress.FINISHED
                    run(second) shouldBe ImportProgress.FINISHED
                    markOf(MOVIE_PATH) shouldBe "second"
                }
            }

            test("only files that were there before are replaced without a question") {
                with(create()) {
                    val old = addPresent(MOVIE_PATH, ids("movie"))
                    val id = addMovieDownload { chosen(it).copy(presentFiles = emptyList()) }
                    run(id) shouldBe ImportProgress.FINISHED
                    shouldNeedAttention(id, AcquisitionReason.FILE_EXISTS)
                    markOf(MOVIE_PATH) shouldBe "old"

                    val known = addMovieDownload(id = "known") { chosen(it).copy(presentFiles = listOf(old.asPresent())) }
                    run(known) shouldBe ImportProgress.FINISHED
                    markOf(MOVIE_PATH) shouldBe "new"
                }
            }
        }
    })
