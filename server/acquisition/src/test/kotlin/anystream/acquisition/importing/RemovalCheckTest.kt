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

import anystream.db.MediaLinkVersion
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createTestDatabase
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.Descriptor
import anystream.models.ImportStep
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.attribute.FileTime
import kotlin.io.path.createLinkPointingTo
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.fileSize
import kotlin.io.path.moveTo
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.minutes

class RemovalCheckTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun setUp(): ImportFixture = ImportFixture(db, fs).prepare()

        suspend fun ImportFixture.check(id: AcquisitionId) = removals.check(row(id))

        suspend fun ImportFixture.shouldKeep(
            id: AcquisitionId,
            reason: AcquisitionKeptReason,
        ) {
            check(id).shouldBeInstanceOf<RemovalCheck.Result.Kept>().reason shouldBe reason
        }

        for (canLink in listOf(true, false)) {
            test("a movie that was ${if (canLink) "linked" else "copied"}") {
                setUp().run {
                    operations.canLink = canLink
                    val id = addMovieDownload()
                    run(id)
                    check(id) shouldBe RemovalCheck.Result.Removable
                }
            }
        }

        test("the file in the library is looked at again") {
            setUp().run {
                val id = addMovieDownload()
                run(id)
                library.isConnected = false
                check(id) shouldBe RemovalCheck.Result.Unknown
                library.isConnected = true
                val file = at(MOVIE_PATH)
                val content = createVideo(mark = "new")

                file.deleteExisting()
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
                file.writeBytes(content.copyOf(content.size - 1))
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
                // Leads into the download.
                file.deleteExisting()
                file.createSymbolicLinkPointingTo(at(downloaded(id).single()))
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
                file.deleteExisting()
                file.createLinkPointingTo(at(downloaded(id).single()))
                check(id) shouldBe RemovalCheck.Result.Removable

                // The server knows where it is now.
                val moved = at("/movies/Quiet River.mkv")
                file.moveTo(moved)
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
                db.execute("UPDATE media_link SET file_path = ?", moved.toString())
                check(id) shouldBe RemovalCheck.Result.Removable
                db.execute("DELETE FROM media_link")
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
            }
        }

        for (isScanned in listOf(true, false)) {
            test("a file of the same size that somebody has put there isn't the new one, scanned: $isScanned") {
                setUp().run {
                    operations.canLink = false
                    val id = addMovieDownload()
                    run(id)
                    val link = links.findByFilePath(at(MOVIE_PATH).toString()).shouldNotBeNull()
                    at(MOVIE_PATH).writeBytes(createVideo(mark = "mine"))
                    at(MOVIE_PATH).fileSize() shouldBe link.sizeBytes
                    at(MOVIE_PATH).setLastModifiedTime(FileTime.fromMillis(1_000))
                    if (isScanned) links.replaceFile(MediaLinkVersion(link.id, at(MOVIE_PATH).fileSize(), 1_000))
                    shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
                }
            }
        }

        test("the file of the download itself isn't one of the library") {
            setUp().run {
                val id = addMovieDownload()
                run(id)
                db.execute("UPDATE media_link SET file_path = ?", downloaded(id).single())
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
            }
        }

        test("every video has to be in the library") {
            setUp().run {
                val id = addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"))
                shouldKeep(id, AcquisitionKeptReason.PARTLY_IMPORTED)
                run(id)
                check(id) shouldBe RemovalCheck.Result.Removable
                val unneeded = listOf(AcquisitionReason.SAMPLE, AcquisitionReason.EXTRA)
                for (reason in AcquisitionReason.entries - unneeded) {
                    dao.changeFile(
                        id,
                        1,
                        file(id, 1).step,
                    ) { it.copy(step = ImportStep.SKIPPED, problem = reason, metadataIds = emptyList()) }
                    shouldKeep(id, AcquisitionKeptReason.PARTLY_IMPORTED)
                }
                for (reason in unneeded) {
                    dao.changeFile(id, 1, ImportStep.SKIPPED) { it.copy(problem = reason) }
                    check(id) shouldBe RemovalCheck.Result.Removable
                }
                for (step in ImportStep.entries - ImportStep.SKIPPED - ImportStep.DONE) {
                    dao.changeFile(id, 1, file(id, 1).step) { it.copy(step = step, problem = null) }
                    shouldKeep(id, AcquisitionKeptReason.PARTLY_IMPORTED)
                }
            }
        }

        test("an episode that the library has as good already") {
            setUp().run {
                val id = addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"))
                run(id)
                val other = checkNotNull(file(id, 1).mediaLinkId)
                dao.changeFile(id, 1, ImportStep.DONE) { it.copy(step = ImportStep.SKIPPED, mediaLinkId = null) }
                check(id) shouldBe RemovalCheck.Result.Removable
                links.deleteById(other)
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
            }
        }

        test("only a video in the library of the download is as good") {
            setUp().run {
                val id = addEpisodeDownload("S01E01", "S01E02", items = ids("e1", "e2"))
                run(id)
                dao.changeFile(id, 1, ImportStep.DONE) { it.copy(step = ImportStep.SKIPPED, mediaLinkId = null) }
                val video = db.fetchValue("SELECT descriptor FROM media_link LIMIT 1")
                val other = "WHERE file_path LIKE '%S01E02%'"
                check(id) shouldBe RemovalCheck.Result.Removable
                db.execute("UPDATE media_link SET extra_type = 'TRAILER' $other")
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
                db.execute("UPDATE media_link SET extra_type = NULL, descriptor = ? $other", Descriptor.SUBTITLE.name)
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
                db.execute("UPDATE media_link SET descriptor = ?, directory_id = ? $other", video, movies.id.value)
                shouldKeep(id, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
                db.execute("UPDATE media_link SET directory_id = ? $other", shows.id.value)
                check(id) shouldBe RemovalCheck.Result.Removable
            }
        }

        test("a torrent whose files aren't found") {
            setUp().run {
                val id = addMovieDownload()
                run(id)
                // The one in the library could be its own.
                contents.folders[id.value] = "/elsewhere"
                check(id) shouldBe RemovalCheck.Result.Unknown
                dao.update(id) { it.fromUsenet() }
                check(id) shouldBe RemovalCheck.Result.Removable
            }
        }

        test("a file that a later download has replaced") {
            setUp().run {
                val first = addMovieDownload(createVideo(height = 720, mark = "first"), id = "first")
                run(first)
                val second = addMovieDownload(createVideo(megabytes = 1.7, mark = "second"), id = "second")
                run(second, replacesFile = true)
                markOf(MOVIE_PATH) shouldBe "second"
                check(first) shouldBe RemovalCheck.Result.Removable
                at(MOVIE_PATH).deleteExisting()
                shouldKeep(first, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
            }
        }

        context("files that aren't imported") {
            val name = "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP"
            val text = "text".encodeToByteArray()

            fun episode(
                number: String,
                megabytes: Double = 3.5,
            ) = "$name/Dark.Harbor.$number.1080p.WEB-DL.x264-GROUP.mkv" to createVideo(megabytes, mark = number)

            suspend fun ImportFixture.import(vararg files: Pair<String, ByteArray>): AcquisitionId {
                val id = addDownload(name, "show", ids("e1", "e2"), files.toMap())
                run(id)
                row(id).state shouldBe AcquisitionState.SEEDING
                return id
            }

            test("pictures, texts, samples and extras aren't needed") {
                setUp().run {
                    val id = import(
                        episode("S01E01"),
                        episode("S01E02"),
                        "$name/info.nfo" to text,
                        "$name/cover.jpg" to text,
                        "$name/files.par2" to text,
                        "$name/Sample/sample.mkv" to createVideo(0.5),
                        "$name/Extras/Interview.mkv" to createVideo(0.5),
                    )
                    check(id) shouldBe RemovalCheck.Result.Removable
                }
            }

            test("everything else is kept") {
                val others = listOf(
                    "Extra.rmvb" to AcquisitionReason.NOT_SUPPORTED,
                    "Extra.3gp" to AcquisitionReason.NOT_SUPPORTED,
                    "music.flac" to AcquisitionReason.NOT_SUPPORTED,
                    "subs.sup" to AcquisitionReason.NOT_SUPPORTED,
                    "subs.smi" to AcquisitionReason.NOT_SUPPORTED,
                    "Dark.Harbor.S01E03.srt" to AcquisitionReason.FILES_UNCLEAR,
                )
                others.forEachIndexed { index, (other, reason) ->
                    withClue(other) {
                        val (connection, own) = createTestDatabase()
                        connection.use {
                            ImportFixture(own, fs, "/$index").prepare().run {
                                val id = import(episode("S01E01"), episode("S01E02"), "$name/$other" to text)
                                file(id, 2).problem shouldBe reason
                                shouldKeep(id, AcquisitionKeptReason.PARTLY_IMPORTED)
                            }
                        }
                    }
                }
            }

            test("subtitles in two files") {
                setUp().run {
                    val id = import(
                        episode("S01E01"),
                        episode("S01E02"),
                        "$name/Dark.Harbor.S01E01.idx" to text,
                        "$name/Dark.Harbor.S01E01.sub" to text,
                    )
                    file(id, 3).problem shouldBe AcquisitionReason.NOT_SUPPORTED
                    shouldKeep(id, AcquisitionKeptReason.PARTLY_IMPORTED)
                }
            }

            test("a smaller copy of an episode, but only when nothing else is in it") {
                setUp().run {
                    val id = import(episode("S01E01"), episode("S01E02"), "$name/Dark.Harbor.S01E01.720p.mkv" to createVideo(3.1))
                    file(id, 2).run { problem to metadataIds } shouldBe (AcquisitionReason.DUPLICATE to ids("e1"))
                    check(id) shouldBe RemovalCheck.Result.Removable
                }
            }

            test("a smaller file with one more episode") {
                setUp().run {
                    val id = import(episode("S01E01", megabytes = 8.0), episode("S01E01E02", megabytes = 7.0))
                    file(id, 1).run { problem to metadataIds } shouldBe (AcquisitionReason.DUPLICATE to ids("e1", "e2"))
                    shouldKeep(id, AcquisitionKeptReason.PARTLY_IMPORTED)
                }
            }
        }

        test("something has to be imported at all") {
            setUp().run {
                val id = addMovieDownload()
                run(id)
                dao.changeFile(id, 0, ImportStep.DONE) { it.copy(kind = AcquisitionFileKind.OTHER, step = ImportStep.SKIPPED) }
                shouldKeep(id, AcquisitionKeptReason.PARTLY_IMPORTED)
            }
        }

        test("a Usenet download stays in its client when a part of it can't be imported") {
            setUp().run {
                contents.isRemoved = true
                val files = mapOf(
                    "Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP.mkv" to createVideo(megabytes = 3.5, mark = "new"),
                    "Dark.Harbor.S01E02.1080p.WEB-DL.x264-GROUP.mkv" to ByteArray(3_500_000),
                )
                val name = "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP"
                val id = addDownload(name, "show", ids("e1", "e2"), files) { it.fromUsenet() }
                run(id)
                file(id, 1).problem shouldBe AcquisitionReason.BROKEN_FILE
                row(id).run {
                    state shouldBe AcquisitionState.FINISHED
                    clientRemoval.shouldBeNull()
                    keptReason shouldBe AcquisitionKeptReason.PARTLY_IMPORTED
                }
                downloaded(id) shouldHaveSize 1
            }
        }

        test("a Usenet download stays when it has a smaller video that could be another movie") {
            setUp().run {
                contents.isRemoved = true
                val name = "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
                val other = "$name/Harbor.Lights.2019.1080p.mkv"
                val files = mapOf("$name/$name.mkv" to createVideo(megabytes = 4.0, mark = "new"), other to createVideo(megabytes = 1.5))
                val id = addDownload(name, "movie", ids("movie"), files) { it.fromUsenet() }
                run(id)
                filesIn("/movies") shouldBe listOf(MOVIE_PATH)
                file(id, 1).problem shouldBe AcquisitionReason.FILES_UNCLEAR
                row(id).run {
                    state shouldBe AcquisitionState.FINISHED
                    clientRemoval.shouldBeNull()
                    keptReason shouldBe AcquisitionKeptReason.PARTLY_IMPORTED
                }
                downloaded(id) shouldBe listOf("/downloads/$id/$other")
            }
        }

        for (reason in listOf(null, AcquisitionKeptReason.PRIVATE_TRACKER)) {
            test("a refused release that ${if (reason == null) "can be removed" else "has to stay"}") {
                setUp().run {
                    contents.keptReason = reason
                    val id = addMovieDownload(ByteArray(1_500_000)) { it.copy(isPrivate = false) }
                    run(id)
                    row(id).run {
                        state shouldBe AcquisitionState.FAILED
                        clientRemoval shouldBe AcquisitionRemoval.WITH_REFUSED_FILES.takeIf { reason == null }
                        // People see that it still takes up space.
                        keptReason shouldBe reason
                    }
                }
            }
        }

        test("a release that is refused after a file of it was imported") {
            setUp().run {
                val name = "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP"
                val files = mapOf(
                    "$name/Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP.mkv" to createVideo(megabytes = 3.5, mark = "new"),
                    "$name/setup.exe" to ByteArray(10),
                )
                for ((index, step) in listOf(ImportStep.DONE, ImportStep.REPLACING, ImportStep.REGISTERED).withIndex()) {
                    val id = addDownload(name, "show", ids("e1", "e2"), files, "download$index") { it.copy(isPrivate = false) }
                    val video = AcquisitionFileRow(
                        acquisitionId = id,
                        fileIndex = 5,
                        kind = AcquisitionFileKind.VIDEO,
                        sourcePath = "$name/other.mkv",
                        sizeBytes = 1,
                        metadataIds = ids("e2"),
                        isAssigned = false,
                        step = step,
                    )
                    dao.saveFiles(id, listOf(video))
                    removals.findReasonToKeep(row(id), emptyList()) shouldBe AcquisitionKeptReason.PARTLY_IMPORTED
                    if (step != ImportStep.DONE) continue
                    dao.saveFiles(id, listOf(video, video.copy(fileIndex = 6, step = ImportStep.PLANNED)))
                    run(id)
                    row(id).run {
                        state shouldBe AcquisitionState.FAILED
                        reason shouldBe AcquisitionReason.DANGEROUS_FILE
                        clientRemoval.shouldBeNull()
                        keptReason shouldBe AcquisitionKeptReason.PARTLY_IMPORTED
                    }
                }
            }
        }

        test("a download that the library had better already") {
            setUp().run {
                val version = addVersion("movie")
                val first = addMovieDownload(id = "first") { it.copy(versionId = version.id, startedBy = AcquisitionStart.SEARCH_RESULT) }
                clock.advance(1.minutes)
                val second = addMovieDownload(id = "second") { it.copy(versionId = version.id, startedBy = AcquisitionStart.SEARCH_RESULT) }
                run(second)
                run(first)
                file(first).step shouldBe ImportStep.SKIPPED
                check(first) shouldBe RemovalCheck.Result.Removable
                db.execute("DELETE FROM media_link")
                shouldKeep(first, AcquisitionKeptReason.LIBRARY_FILE_MISSING)
            }
        }
    })
