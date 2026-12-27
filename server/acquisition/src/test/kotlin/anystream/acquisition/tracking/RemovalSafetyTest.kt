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
package anystream.acquisition.tracking

import anystream.acquisition.AcquisitionException
import anystream.acquisition.download.FakeTorrent
import anystream.acquisition.download.FakeTorrentFile
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionId
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.CopyStep
import anystream.models.DownloadClientType
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The server only deletes files that nothing needs anymore, for whatever reason it removes a download. */
class RemovalSafetyTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun setUp(): TrackerFixture = TrackerFixture(db).also { it.addClient(DownloadClientType.QBITTORRENT) }

        suspend fun TrackerFixture.info(id: AcquisitionId): AcquisitionInfo = checkNotNull(queue.find(id, everybody.access))

        /** Seeds with a goal that it reaches with a ratio of 1. */
        suspend fun TrackerFixture.completeMovie(): AcquisitionId {
            val id = startMovie()
            torrent().load(1.0)
            torrent().ratio = 0.1
            poll()
            return id
        }

        fun TrackerFixture.addOther(path: String = "$MOVIE/movie.mkv") {
            val own = torrent()
            torrents.torrents += FakeTorrent(OTHER_HASH, category = "mine", savePath = own.savePath, folder = own.folder).apply {
                files = listOf(FakeTorrentFile(path, 2_000 * MB))
                load(1.0)
            }
        }

        fun TrackerFixture.deletions() = changes("delete").map { it["hashes"] to it["deleteFiles"] }

        test("another torrent with the same files keeps them at the seeding goal") {
            setUp().run {
                val id = completeMovie()
                importMovie(id)
                addOther()
                torrent().ratio = 1.0
                repeat(3) { poll() }
                row(id).state shouldBe AcquisitionState.FINISHED
                deletions() shouldContainExactly listOf(HASH to "false")
            }
        }

        test("another torrent with the same files keeps them when a download fails") {
            setUp().run {
                val id = startMovie()
                torrent().load(0.2)
                torrent().state = "stalledDL"
                addOther()
                poll()
                pollFor(1.hours)
                row(id).run { state to reason } shouldBe (AcquisitionState.FAILED to AcquisitionReason.STALLED)
                repeat(3) { poll() }
                deletions() shouldContainExactly listOf(HASH to "false")
            }
        }

        test("other torrents don't keep the files of a failed one") {
            setUp().run {
                val id = startMovie()
                torrent().load(0.2)
                torrent().state = "stalledDL"
                addOther("Other/movie.mkv")
                writeFile("anystream/$MOVIE/movie.mkv")
                writeFile("anystream/Other/movie.mkv")
                poll()
                pollFor(1.hours)
                repeat(3) { poll() }
                row(id).state shouldBe AcquisitionState.FAILED
                deletions() shouldContainExactly listOf(HASH to "true")
            }
        }

        test("a seeded torrent stays when the library doesn't have everything") {
            setUp().run {
                val id = completeMovie()
                finishImport(id)
                torrent().ratio = 5.0
                repeat(3) { poll() }
                row(id).run { state to keptReason } shouldBe (AcquisitionState.SEEDING to AcquisitionKeptReason.PARTLY_IMPORTED)
                info(id).keptReason shouldBe AcquisitionKeptReason.PARTLY_IMPORTED
                changes("delete").shouldBeEmpty()

                addToLibrary(id)
                deleteLibraryFile()
                poll()
                row(id).keptReason shouldBe AcquisitionKeptReason.LIBRARY_FILE_MISSING
                files.isConnected = false
                poll()
                row(id).state shouldBe AcquisitionState.SEEDING
                changes("delete").shouldBeEmpty()

                files.isConnected = true
                writeLibraryFile("all of the movie")
                repeat(3) { poll() }
                deletions() shouldContainExactly listOf(HASH to "true")
            }
        }

        test("a torrent whose files can't be found isn't removed") {
            setUp().run {
                val id = completeMovie()
                importMovie(id)
                // Moved to where the server doesn't see it.
                torrent().savePath = "/elsewhere"
                torrent().folder = "/elsewhere"
                torrent().ratio = 5.0
                repeat(3) { poll() }
                row(id).state shouldBe AcquisitionState.SEEDING
                changes("delete").shouldBeEmpty()
            }
        }

        test("a job of Usenet keeps its files when the ones in the library are gone") {
            TrackerFixture(db).run {
                addClient(DownloadClientType.SABNZBD)
                addMovie()
                val id = add(targetOf("movie"), NZB, MOVIE)
                repeat(2) { poll() }
                val key = checkNotNull(row(id).clientKey)
                val folder = "complete/anystream/$MOVIE [${tagOf(id)}]"
                writeFile("$folder/movie.mkv")
                usenet.finish(key, storage = "/downloads/$folder")
                poll()
                addToLibrary(id)
                deleteLibraryFile()
                states.move(id, AcquisitionState.IMPORTING, AcquisitionState.FINISHED, removal = AcquisitionRemoval.WITH_FILES)
                repeat(3) { poll() }
                hasFile("$folder/movie.mkv") shouldBe true
                row(id).run {
                    clientRemoval.shouldBeNull()
                    keptReason shouldBe AcquisitionKeptReason.LIBRARY_FILE_MISSING
                }
            }
        }

        test("a torrent that a person gave the same tag is never taken for the own one") {
            setUp().run {
                val id = completeMovie()
                importMovie(id)
                val own = torrent()
                val other = FakeTorrent(OTHER_HASH, "uploading", "anystream", tagOf(id), left = 0).apply {
                    files = listOf(FakeTorrentFile("Holiday/holiday.mkv", 2_000 * MB))
                    load(1.0)
                    ratio = 9.0
                }
                torrents.torrents.add(0, other)
                poll()
                row(id).run { state to clientKey } shouldBe (AcquisitionState.SEEDING to HASH)
                own.ratio = 1.0
                repeat(3) { poll() }
                deletions() shouldContainExactly listOf(HASH to "true")
                torrents.torrents shouldContainExactly listOf(other)
            }
        }

        test("a torrent with the tag of one that is gone isn't touched") {
            setUp().run {
                val id = completeMovie()
                importMovie(id)
                torrents.torrents.clear()
                torrents.torrents += FakeTorrent(OTHER_HASH, "uploading", "anystream", tagOf(id), left = 0)
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                repeat(10) { poll(1.minutes) }
                changes("delete").shouldBeEmpty()
            }
        }

        test("a person is told when another torrent needs the files") {
            setUp().run {
                val id = completeMovie()
                addOther()
                shouldThrow<AcquisitionException> { queue.remove(id, withFiles = true, isBlocked = false, everybody) }.problem shouldBe
                    AcquisitionProblem.FILES_SHARED
                row(id).state shouldBe AcquisitionState.IMPORTING
                importer.cancelled.shouldBeEmpty()
                queue.remove(id, withFiles = false, isBlocked = false, everybody)
                repeat(2) { poll() }
                deletions() shouldContainExactly listOf(HASH to "false")
            }
        }

        test("the files also stay when the client couldn't be asked at first") {
            setUp().run {
                val id = completeMovie()
                addOther()
                torrents.isUnreachable = true
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                torrents.isUnreachable = false
                repeat(3) { poll() }
                deletions() shouldContainExactly listOf(HASH to "false")
            }
        }

        test("a person can delete the files of a finished download that the library doesn't have") {
            setUp().run {
                val id = completeMovie()
                finishImport(id)
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                repeat(2) { poll() }
                deletions() shouldContainExactly listOf(HASH to "true")
            }
        }

        test("trying again looks for files that qBittorrent misses") {
            TrackerFixture(db).run {
                addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false) }
                val id = completeMovie()
                torrent().state = "missingFiles"
                states.move(id, AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION, AcquisitionReason.CLIENT_ERROR)
                queue.retry(id, replacesFile = false, everybody)
                changes("recheck").map { it["hashes"] } shouldContainExactly listOf(HASH)
                torrent().state shouldBe "uploading"
                row(id).state shouldBe AcquisitionState.IMPORTING
                importMovie(id)
                poll()
                // It still isn't seeded.
                torrent().state shouldBe "stoppedUP"
            }
        }

        test("changed settings of a client count at once") {
            setUp().run {
                completeMovie()
                torrents.paths.clear()
                tracker.start()
                withTimeout(10.seconds) { while (torrents.paths.none { it == "torrents/info" }) delay(20.milliseconds) }
                delay(500.milliseconds)
                val before = torrents.paths.size
                addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false) }
                clients.forget(
                    clients
                        .findAll()
                        .single()
                        .settings.id,
                )
                withTimeout(3.seconds) { while (torrents.paths.size == before) delay(20.milliseconds) }
                scope.coroutineContext.job.cancelAndJoin()
            }
        }

        test("a new torrent isn't said to be from a private tracker before that is known") {
            TrackerFixture(db).run {
                addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false) }
                addMovie()
                val id = add(targetOf("movie"))
                info(id).keptReason.shouldBeNull()
                poll()
                info(id).keptReason.shouldBeNull()
                torrent().isPrivate = true
                torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                poll()
                info(id).keptReason shouldBe AcquisitionKeptReason.PRIVATE_TRACKER
            }
        }

        test("a copy that runs again doesn't wait anymore") {
            setUp().run {
                val id = completeMovie()
                dao.update(id) { it.copy(waitingReason = AcquisitionWaitingReason.NOT_ENOUGH_SPACE, waitingAt = clock.now()) }
                info(id).waiting shouldBe AcquisitionWaitingReason.NOT_ENOUGH_SPACE
                copies.createMeter(id, totalBytes = 100, doneBytes = 0, fileBytes = 100).start(CopyStep.COPYING)
                info(id).run {
                    waiting.shouldBeNull()
                    waitingAt.shouldBeNull()
                    copyStep shouldBe CopyStep.COPYING
                }
            }
        }
    })
