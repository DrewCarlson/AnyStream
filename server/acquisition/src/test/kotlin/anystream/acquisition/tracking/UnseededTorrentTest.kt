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

import anystream.acquisition.download.FakeTorrent
import anystream.acquisition.download.FakeTorrentFile
import anystream.acquisition.importing.CrashPoints
import anystream.acquisition.importing.stoppedBy
import anystream.db.bindTestDatabase
import anystream.db.createTestDatabase
import anystream.models.AcquisitionId
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.DownloadClientRow
import anystream.models.DownloadClientType
import anystream.models.api.AcquisitionInfo
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.IOException
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Torrents that are stopped after the download, and removed once the library has everything. */
class UnseededTorrentTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun setUp(change: (DownloadClientRow) -> DownloadClientRow = { it }): TrackerFixture =
            TrackerFixture(db).also { fixture ->
                fixture.addClient(DownloadClientType.QBITTORRENT) { change(it.copy(seeds = false)) }
            }

        suspend fun TrackerFixture.completeMovie(): AcquisitionId {
            val id = startMovie()
            torrent().load(1.0)
            poll()
            row(id).state shouldBe AcquisitionState.IMPORTING
            return id
        }

        suspend fun TrackerFixture.info(id: AcquisitionId): AcquisitionInfo = checkNotNull(queue.find(id, everybody.access))

        fun TrackerFixture.shouldBeKept() {
            changes("delete").shouldBeEmpty()
            torrents.torrents shouldHaveSize 1
        }

        test("is stopped when it's complete, and removed after the import") {
            setUp().run {
                val id = completeMovie()
                torrent().state shouldBe "stoppedUP"
                changes("stop") shouldHaveSize 1
                row(id).isStopped shouldBe true
                importer.requests shouldHaveSize 1
                // The import takes a while.
                repeat(3) { poll() }
                shouldBeKept()

                importMovie(id)
                poll()
                row(id).state shouldBe AcquisitionState.FINISHED
                poll()
                torrents.torrents.shouldBeEmpty()
                changes("delete").single()["deleteFiles"] shouldBe "true"
                changes("stop") shouldHaveSize 1
                changes("start") shouldHaveSize 1
                row(id).clientRemoval.shouldBeNull()
                hasLibraryFile() shouldBe true
            }
        }

        test("nothing is removed as long as the import waits, fails or needs a person") {
            for (state in listOf(AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.FAILED)) {
                withClue(state) {
                    val (connection, own) = createTestDatabase()
                    connection.use {
                        TrackerFixture(own).run {
                            addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false) }
                            val id = completeMovie()
                            if (state != AcquisitionState.IMPORTING) {
                                states.move(id, AcquisitionState.IMPORTING, state, AcquisitionReason.NOT_WRITABLE)
                            }
                            pollFor(48.hours)
                            row(id).state shouldBe state
                            shouldBeKept()
                            torrent().state shouldBe "stoppedUP"
                        }
                    }
                }
            }
        }

        test("stays when the library doesn't have everything, and goes once it does") {
            setUp().run {
                val id = completeMovie()
                finishImport(id)
                repeat(3) { poll() }
                row(id).keptReason shouldBe AcquisitionKeptReason.PARTLY_IMPORTED
                info(id).run {
                    seeds shouldBe false
                    keptReason shouldBe AcquisitionKeptReason.PARTLY_IMPORTED
                    canPause shouldBe false
                }
                shouldBeKept()
                addToLibrary(id)
                repeat(2) { poll() }
                torrents.torrents.shouldBeEmpty()
            }
        }

        test("stays when the file in the library is gone, too small or on a disk that is away") {
            setUp().run {
                val id = completeMovie()
                importMovie(id)
                files.isConnected = false
                poll()
                row(id).state shouldBe AcquisitionState.SEEDING
                row(id).keptReason.shouldBeNull()
                files.isConnected = true
                writeLibraryFile("half")
                poll()
                row(id).keptReason shouldBe AcquisitionKeptReason.LIBRARY_FILE_MISSING
                shouldBeKept()
            }
        }

        test("the last look is right before the removal") {
            setUp().run {
                val id = completeMovie()
                importMovie(id)
                poll()
                row(id).state shouldBe AcquisitionState.FINISHED
                torrents.isUnreachable = true
                poll()
                files.isConnected = false
                torrents.isUnreachable = false
                repeat(3) { poll() }
                shouldBeKept()
                files.isConnected = true
                writeLibraryFile("half")
                poll(1.hours)
                row(id).run {
                    clientRemoval.shouldBeNull()
                    keptReason shouldBe AcquisitionKeptReason.LIBRARY_FILE_MISSING
                }
                poll(1.hours)
                shouldBeKept()
            }
        }

        test("private trackers need their own switch") {
            // An unknown one counts as private.
            for (isPrivate in listOf(true, null)) {
                for (seedsPrivate in listOf(true, false)) {
                    withClue("isPrivate $isPrivate, seedsPrivate $seedsPrivate") {
                        val (connection, own) = createTestDatabase()
                        connection.use {
                            TrackerFixture(own).run {
                                addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false, seedsPrivate = seedsPrivate) }
                                val id = startMovie(isPrivate = true)
                                if (isPrivate == null) {
                                    own.execute("UPDATE acquisition SET is_private = NULL")
                                    torrent().isPrivate = null
                                }
                                torrent().load(1.0)
                                poll()
                                importMovie(id)
                                torrent().ratio = 50.0
                                repeat(3) { poll() }
                                if (seedsPrivate) {
                                    changes("stop").shouldBeEmpty()
                                    torrent().state shouldBe "uploading"
                                    info(id).run {
                                        seeds shouldBe true
                                        keptReason shouldBe AcquisitionKeptReason.PRIVATE_TRACKER
                                    }
                                    shouldBeKept()
                                } else {
                                    torrents.torrents.shouldBeEmpty()
                                }
                            }
                        }
                    }
                }
            }
        }

        test("a site that wants a minimum counts like a private tracker") {
            setUp().run {
                val id = startMovie()
                dao.update(id) { it.copy(minimumSeedMinutes = 60) }
                torrent().load(1.0)
                poll()
                importMovie(id)
                torrent().seedingSeconds = 10
                repeat(3) { poll() }
                changes("stop").shouldBeEmpty()
                shouldBeKept()
            }
        }

        test("a choice for one download counts before the setting") {
            setUp().run {
                addMovie()
                val id = queue.add(magnet(), null, targetOf("movie"), everybody, seeds = true).id
                poll()
                torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                poll()
                torrent().load(1.0)
                torrent().ratio = 0.1
                poll()
                importMovie(id)
                repeat(3) { poll() }
                changes("stop").shouldBeEmpty()
                shouldBeKept()
            }
        }

        test("a single download that isn't seeded, but not from a private tracker") {
            for (isPrivate in listOf(false, true)) {
                withClue("isPrivate $isPrivate") {
                    val (connection, own) = createTestDatabase()
                    connection.use {
                        TrackerFixture(own).run {
                            addClient(DownloadClientType.QBITTORRENT)
                            val id = startMovie(isPrivate)
                            dao.update(id) { it.copy(seeds = false) }
                            torrent().load(1.0)
                            torrent().ratio = 0.1
                            poll()
                            importMovie(id)
                            repeat(3) { poll() }
                            torrents.torrents shouldHaveSize if (isPrivate) 1 else 0
                        }
                    }
                }
            }
        }

        test("the setting counts for torrents that run already, in both directions") {
            setUp { it.copy(seeds = true) }.run {
                val id = completeMovie()
                finishImport(id)
                torrent().ratio = 0.1
                poll()
                torrent().state shouldBe "uploading"

                addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false) }
                poll()
                torrent().state shouldBe "stoppedUP"
                row(id).keptReason shouldBe AcquisitionKeptReason.PARTLY_IMPORTED

                addClient(DownloadClientType.QBITTORRENT)
                poll()
                torrent().state shouldBe "uploading"
                row(id).run {
                    isStopped shouldBe false
                    keptReason.shouldBeNull()
                }
                shouldBeKept()
                torrent().ratio = 2.0
                repeat(2) { poll() }
                shouldBeKept()
                addToLibrary(id)
                repeat(2) { poll() }
                torrents.torrents.shouldBeEmpty()
            }
        }

        test("a person can start it again in the client") {
            setUp().run {
                val id = completeMovie()
                torrent().state = "uploading"
                repeat(3) { poll() }
                changes("stop") shouldHaveSize 1
                torrent().state shouldBe "uploading"
                row(id).isStopped shouldBe true
            }
        }

        test("stays when finished downloads aren't removed") {
            setUp { it.copy(removesFinished = false) }.run {
                val id = completeMovie()
                importMovie(id)
                repeat(3) { poll() }
                torrent().state shouldBe "stoppedUP"
                row(id).state shouldBe AcquisitionState.SEEDING
                info(id).keptReason shouldBe AcquisitionKeptReason.REMOVAL_TURNED_OFF
                shouldBeKept()
            }
        }

        test("a torrent of a person isn't touched") {
            setUp().run {
                addMovie()
                torrents.torrents += FakeTorrent(HASH, category = "mine").apply {
                    isPrivate = false
                    savePath = "/downloads/anystream"
                    folder = savePath
                    files = listOf(FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                    load(1.0)
                }
                val id = add(targetOf("movie"))
                repeat(3) { poll() }
                importMovie(id)
                repeat(3) { poll() }
                torrents.torrents shouldHaveSize 1
                torrents.changes.shouldBeEmpty()
            }
        }

        test("a torrent that a person has added again isn't touched") {
            setUp().run {
                val id = startMovie()
                torrent().tags = ""
                torrent().load(1.0)
                poll()
                importMovie(id)
                repeat(3) { poll() }
                changes("stop").shouldBeEmpty()
                shouldBeKept()
            }
        }

        test("a download without a title is neither stopped nor removed") {
            setUp().run {
                add(target = null)
                poll()
                torrent().findMetadata(MOVIE, FakeTorrentFile("movie.mkv", 2_000 * MB))
                torrent().load(1.0)
                torrent().ratio = 50.0
                repeat(4) { poll() }
                changes("stop").shouldBeEmpty()
                shouldBeKept()
            }
        }

        test("the import doesn't need the client to stop it") {
            setUp().run {
                torrents.refused += "torrents/stop"
                val id = completeMovie()
                importer.requests shouldHaveSize 1
                row(id).isStopped shouldBe false
                importMovie(id)
                poll()
                shouldBeKept()
                torrents.refused.clear()
                repeat(3) { poll(1.hours) }
                torrents.torrents.shouldBeEmpty()
            }
        }

        /** What the importer does with a release that isn't what it says. */
        suspend fun TrackerFixture.refuseImport(id: AcquisitionId) {
            val kept = contents.findReasonToKeep(row(id), AcquisitionReason.WRONG_QUALITY)
            states
                .move(
                    id = id,
                    from = AcquisitionState.IMPORTING,
                    to = AcquisitionState.FAILED,
                    reason = AcquisitionReason.WRONG_QUALITY,
                    removal = AcquisitionRemoval.WITH_REFUSED_FILES.takeIf { kept == null },
                ) { it.copy(keptReason = kept) }
                .shouldNotBeNull()
        }

        suspend fun TrackerFixture.shouldStay(
            id: AcquisitionId,
            reason: AcquisitionKeptReason,
        ) {
            repeat(3) { poll(1.hours) }
            shouldBeKept()
            row(id).run {
                state shouldBe AcquisitionState.FAILED
                clientRemoval.shouldBeNull()
                keptReason shouldBe reason
            }
        }

        /** With a program in it, before anything is loaded. */
        suspend fun TrackerFixture.refuseFiles(isPrivate: Boolean?): AcquisitionId {
            addMovie()
            val id = add(targetOf("movie"))
            poll()
            torrent().isPrivate = isPrivate
            torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv.exe", 2_000 * MB))
            poll()
            row(id).run { state to reason } shouldBe (AcquisitionState.FAILED to AcquisitionReason.DANGEROUS_FILE)
            return id
        }

        test("a refused public torrent is removed with its files") {
            setUp().run {
                val id = completeMovie()
                writeFile("anystream/$MOVIE/movie.mkv")
                refuseImport(id)
                repeat(2) { poll() }
                torrents.torrents.shouldBeEmpty()
                changes("delete").single()["deleteFiles"] shouldBe "true"
                row(id).run {
                    clientRemoval.shouldBeNull()
                    keptReason.shouldBeNull()
                }
            }
        }

        test("a public torrent with a program is removed before it's loaded") {
            setUp().run {
                refuseFiles(isPrivate = false)
                repeat(2) { poll() }
                torrents.torrents.shouldBeEmpty()
                changes("start").shouldBeEmpty()
            }
        }

        test("a refused torrent that is private or could be stays") {
            for (isPrivate in listOf(true, null)) {
                for (seedsPrivate in listOf(true, false)) {
                    for (isComplete in listOf(true, false)) {
                        withClue("isPrivate $isPrivate, seedsPrivate $seedsPrivate, isComplete $isComplete") {
                            val (connection, own) = createTestDatabase()
                            connection.use {
                                TrackerFixture(own).run {
                                    addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false, seedsPrivate = seedsPrivate) }
                                    val id = if (isComplete) {
                                        startMovie(isPrivate = true).also {
                                            own.execute("UPDATE acquisition SET is_private = NULL")
                                            torrent().isPrivate = isPrivate
                                            torrent().load(1.0)
                                            poll()
                                            refuseImport(it)
                                        }
                                    } else {
                                        refuseFiles(isPrivate)
                                    }
                                    shouldStay(id, AcquisitionKeptReason.PRIVATE_TRACKER)
                                }
                            }
                        }
                    }
                }
            }
        }

        /** Like a client that goes on loading once it knows the files. */
        suspend fun TrackerFixture.loadProgram(isPrivate: Boolean?): AcquisitionId {
            addMovie()
            val id = add(targetOf("movie"))
            poll()
            torrent().isPrivate = isPrivate
            torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv.exe", 2_000 * MB))
            torrent().load(0.25)
            return id
        }

        for (isPrivate in listOf(true, null)) {
            test("a refused torrent that stays is stopped once, isPrivate $isPrivate") {
                setUp().run {
                    val id = loadProgram(isPrivate)
                    poll()
                    row(id).reason shouldBe AcquisitionReason.DANGEROUS_FILE
                    torrent().state shouldBe "stoppedDL"
                    changes("stop") shouldHaveSize 1
                    info(id).run {
                        sizeBytes shouldBe 2_000 * MB
                        leftBytes shouldBe 1_500 * MB
                    }
                    shouldStay(id, AcquisitionKeptReason.PRIVATE_TRACKER)

                    // A person starts it again.
                    torrent().state = "downloading"
                    shouldStay(id, AcquisitionKeptReason.PRIVATE_TRACKER)
                    changes("stop") shouldHaveSize 1
                    torrent().state shouldBe "downloading"
                }
            }
        }

        test("a refused torrent only fails once it's stopped") {
            setUp().run {
                val id = loadProgram(isPrivate = true)
                torrents.beforeAnswer = { if (it == "torrents/stop") throw IOException("Connection refused") }
                poll()
                row(id).state.isFinal shouldBe false
                torrents.beforeAnswer = {}
                pollFor(10.minutes)
                torrent().state shouldBe "stoppedDL"
                shouldStay(id, AcquisitionKeptReason.PRIVATE_TRACKER)
            }
        }

        test("a refused private torrent that is complete goes on seeding") {
            setUp().run {
                val id = loadProgram(isPrivate = true)
                torrent().load(1.0)
                poll()
                shouldStay(id, AcquisitionKeptReason.PRIVATE_TRACKER)
                changes("stop").shouldBeEmpty()
                torrent().state shouldBe "uploading"
                info(id).leftBytes shouldBe 0
            }
        }

        test("a refused torrent that has to stay after all is stopped too") {
            setUp().run {
                val id = startMovie(isPrivate = false)
                torrent().load(0.25)
                torrent().state = "stalledDL"
                torrents.refused += "torrents/delete"
                poll()
                pollFor(1.hours)
                row(id).clientRemoval shouldBe AcquisitionRemoval.WITH_REFUSED_FILES
                changes("stop").shouldBeEmpty()
                torrent().isPrivate = true
                torrents.refused.clear()
                shouldStay(id, AcquisitionKeptReason.PRIVATE_TRACKER)
                changes("stop") shouldHaveSize 1
                info(id).leftBytes shouldBe 1_500 * MB
            }
        }

        test("a refused torrent that a person downloaded without a title goes on") {
            setUp().run {
                val id = loadProgram(isPrivate = true)
                dao.update(id) { it.copy(startedBy = AcquisitionStart.ASSIGNED) }
                poll()
                row(id).state shouldBe AcquisitionState.FAILED
                changes("stop").shouldBeEmpty()
                info(id).leftBytes.shouldBeNull()
            }
        }

        test("a refused torrent stays when its site wants a minimum") {
            setUp().run {
                val id = completeMovie()
                dao.update(id) { it.copy(minimumRatio = 1.0) }
                refuseImport(id)
                shouldStay(id, AcquisitionKeptReason.PRIVATE_TRACKER)
            }
        }

        test("a refused torrent turns out to be private right before the removal") {
            setUp().run {
                val id = completeMovie()
                refuseImport(id)
                row(id).clientRemoval shouldBe AcquisitionRemoval.WITH_REFUSED_FILES
                torrent().isPrivate = true
                shouldStay(id, AcquisitionKeptReason.PRIVATE_TRACKER)
            }
        }

        test("a refused torrent stays when finished downloads aren't removed") {
            setUp { it.copy(removesFinished = false) }.run {
                val id = completeMovie()
                refuseImport(id)
                shouldStay(id, AcquisitionKeptReason.REMOVAL_TURNED_OFF)
            }
        }

        for (seeds in listOf(true, false)) {
            val client = "a client that ${if (seeds) "seeds" else "doesn't seed"}"

            test("a refused torrent of which something was imported stays in $client") {
                setUp { it.copy(seeds = seeds) }.run {
                    val id = completeMovie()
                    addToLibrary(id)
                    refuseImport(id)
                    shouldStay(id, AcquisitionKeptReason.PARTLY_IMPORTED)
                }
            }

            test("a refused torrent whose file is the one in the library stays in $client") {
                val path = "anystream/$MOVIE/movie.mkv"
                val cases = mapOf<String, suspend TrackerFixture.() -> Unit>(
                    "in the download folder" to {
                        writeFile(path)
                        registerDownloaded(path)
                    },
                    "in the download folder, but gone now" to { registerDownloaded(path) },
                    "hard link with another name" to {
                        writeLibraryFile("content")
                        writeLink(path)
                        registerFile("/movie/Quiet River.mkv")
                    },
                    "saved in the folder of the library" to { moveTo("/movie") },
                    "moved to where the server doesn't see it" to {
                        writeLibraryFile("content")
                        registerFile("/movie/Quiet River.mkv")
                        torrent().files = listOf(FakeTorrentFile("$MOVIE/movie.mkv", "content".length.toLong()))
                        torrent().load(1.0)
                        moveTo("/elsewhere")
                    },
                )
                for ((name, prepare) in cases) {
                    withClue(name) {
                        val (connection, own) = createTestDatabase()
                        connection.use {
                            TrackerFixture(own).run {
                                addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = seeds) }
                                val id = completeMovie()
                                prepare()
                                refuseImport(id)
                                shouldStay(id, AcquisitionKeptReason.USED_BY_LIBRARY)
                            }
                        }
                    }
                }
            }

            test("a refused torrent that was downloaded without a title at first stays in $client") {
                setUp { it.copy(seeds = seeds) }.run {
                    addMovie()
                    val id = add(target = null)
                    poll()
                    torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.rar", 2_000 * MB))
                    torrent().load(1.0)
                    poll()
                    val clientId = checkNotNull(row(id).clientId)
                    queue.assign(clientId, HASH, targetOf("movie"), everybody).id shouldBe id
                    poll()
                    row(id).reason shouldBe AcquisitionReason.ARCHIVE
                    shouldStay(id, AcquisitionKeptReason.ADDED_BY_PERSON)
                }
            }
        }

        for (seeds in listOf(true, false)) {
            val client = "a client that ${if (seeds) "seeds" else "doesn't seed"}"
            val program = "anystream/$MOVIE/movie.mkv.exe"
            val video = "anystream/$MOVIE/movie.mkv"

            test("files that aren't from a torrent stay when it's refused before its start in $client") {
                setUp { it.copy(seeds = seeds) }.run {
                    writeFile(program)
                    refuseFiles(isPrivate = false)
                    repeat(2) { poll() }
                    torrents.torrents.shouldBeEmpty()
                    changes("delete").single()["deleteFiles"] shouldBe "false"
                }
            }

            test("a torrent that is refused before its start stays when $client finds its files") {
                setUp { it.copy(seeds = seeds) }.run {
                    addMovie()
                    val id = add(targetOf("movie"))
                    poll()
                    torrent().isPrivate = false
                    torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv.exe", 2_000 * MB))
                    torrent().load(1.0)
                    torrent().state = "stoppedUP"
                    poll()
                    row(id).reason shouldBe AcquisitionReason.DANGEROUS_FILE
                    shouldStay(id, AcquisitionKeptReason.FILES_WERE_THERE)
                }
            }

            test("a refused import stays when its files were there before the start in $client") {
                val cases = mapOf<String, TrackerFixture.() -> Unit>(
                    "seen by the server" to { writeFile(video) },
                    "only partly loaded" to { writeFile("$video.!qB") },
                    "not visible to the server" to {
                        torrent().downloadPath = "/elsewhere"
                        torrent().folder = "/elsewhere"
                    },
                    "in the final folder" to {
                        writeFile(video)
                        torrent().downloadPath = "/downloads/incomplete"
                        torrent().folder = "/downloads/incomplete"
                    },
                    "found by the client" to {
                        torrent().load(1.0)
                        torrent().state = "stoppedUP"
                    },
                )
                for ((name, prepare) in cases) {
                    withClue(name) {
                        val (connection, own) = createTestDatabase()
                        connection.use {
                            TrackerFixture(own).run {
                                addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = seeds) }
                                addMovie()
                                val id = add(targetOf("movie"))
                                poll()
                                torrent().isPrivate = false
                                torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                                prepare()
                                poll()
                                row(id).state shouldBe AcquisitionState.DOWNLOADING
                                torrent().load(1.0)
                                torrent().folder = torrent().savePath
                                restart()
                                poll()
                                refuseImport(id)
                                shouldStay(id, AcquisitionKeptReason.FILES_WERE_THERE)
                            }
                        }
                    }
                }
            }

            test("a refused torrent stays when a disk of the library is away in $client") {
                setUp { it.copy(seeds = seeds) }.run {
                    val id = completeMovie()
                    writeFile(video)
                    refuseImport(id)
                    files.isConnected = false
                    shouldStay(id, AcquisitionKeptReason.USED_BY_LIBRARY)
                }
            }

            test("a refused torrent stays when a link in the library leads nowhere in $client") {
                setUp { it.copy(seeds = seeds) }.run {
                    val id = completeMovie()
                    writeFile(video)
                    writeLibraryFile("small")
                    registerFile("/movie/Quiet River.mkv")
                    replaceLibraryFileWithLink("/away/movie.mkv")
                    refuseImport(id)
                    shouldStay(id, AcquisitionKeptReason.USED_BY_LIBRARY)
                }
            }

            test("a refused torrent stays when the library has a file of its name that the server can't compare in $client") {
                setUp { it.copy(seeds = seeds) }.run {
                    val id = completeMovie()
                    writeLibraryFile("edited since")
                    renameLibraryFile("movie.mkv")
                    registerFile("/movie/movie.mkv")
                    moveTo("/elsewhere")
                    refuseImport(id)
                    shouldStay(id, AcquisitionKeptReason.USED_BY_LIBRARY)
                }
            }

            test("a person keeps the files while the server is about to delete them in $client") {
                setUp { it.copy(seeds = seeds) }.run {
                    val id = completeMovie()
                    refuseImport(id)
                    var isDecided = false
                    torrents.beforeAnswer = { path ->
                        if (path == "torrents/files" && !isDecided) {
                            isDecided = true
                            queue.remove(id, withFiles = false, isBlocked = false, everybody)
                        }
                    }
                    repeat(3) { poll(1.hours) }
                    isDecided shouldBe true
                    torrents.torrents.shouldBeEmpty()
                    changes("delete").single()["deleteFiles"] shouldBe "false"
                }
            }

            test("a torrent that was never sent doesn't stay in $client") {
                setUp { it.copy(seeds = seeds) }.run {
                    addMovie()
                    val id = add(targetOf("movie"))
                    forgetSource(id)
                    poll()
                    row(id).run {
                        reason shouldBe AcquisitionReason.CLIENT_ERROR
                        state shouldBe AcquisitionState.FAILED
                        keptReason.shouldBeNull()
                    }
                }
            }
        }

        test("an old copy in the library doesn't keep a refused torrent") {
            setUp().run {
                val id = completeMovie()
                writeFile("anystream/$MOVIE/movie.mkv")
                writeLibraryFile("small")
                registerFile("/movie/Quiet River.mkv")
                refuseImport(id)
                repeat(2) { poll() }
                torrents.torrents.shouldBeEmpty()
                hasLibraryFile() shouldBe true
            }
        }

        test("a refused torrent that a person added isn't touched") {
            setUp().run {
                addMovie()
                torrents.torrents += FakeTorrent(HASH, category = "mine").apply {
                    isPrivate = false
                    savePath = "/downloads/anystream"
                    folder = savePath
                    files = listOf(FakeTorrentFile("$MOVIE/movie.rar", 2_000 * MB))
                    load(1.0)
                }
                val id = add(targetOf("movie"))
                repeat(5) { poll() }
                row(id).run {
                    state shouldBe AcquisitionState.FAILED
                    reason shouldBe AcquisitionReason.ARCHIVE
                    isBorrowed shouldBe true
                }
                torrents.torrents shouldHaveSize 1
                torrents.changes.shouldBeEmpty()
            }
        }

        test("a person can remove a refused torrent that was kept") {
            setUp().run {
                val id = completeMovie()
                addToLibrary(id)
                refuseImport(id)
                shouldStay(id, AcquisitionKeptReason.PARTLY_IMPORTED)
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                repeat(2) { poll() }
                torrents.torrents.shouldBeEmpty()
            }
        }

        test("a choice of not seeding for one download also counts when it's refused") {
            setUp { it.copy(seeds = true, removesFinished = false) }.run {
                val id = completeMovie()
                dao.update(id) { it.copy(seeds = false) }
                refuseImport(id)
                shouldStay(id, AcquisitionKeptReason.REMOVAL_TURNED_OFF)
            }
        }

        test("another torrent with the same files keeps them") {
            setUp().run {
                val id = completeMovie()
                val own = torrent()
                torrents.torrents += FakeTorrent(OTHER_HASH, category = "mine", savePath = own.savePath, folder = own.folder).apply {
                    files = listOf(FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                    load(1.0)
                }
                importMovie(id)
                repeat(2) { poll() }
                torrents.torrents.single().hash shouldBe OTHER_HASH
                changes("delete").single()["deleteFiles"] shouldBe "false"
            }
        }

        test("stopped at every point") {
            var point = 0
            var isStopped = true
            while (isStopped) {
                val (connection, own) = createTestDatabase()
                connection.use {
                    withClue("Stopped at point $point") {
                        val crashes = CrashPoints()
                        TrackerFixture(own.stoppedBy(crashes)).run {
                            addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false) }
                            val id = startMovie()
                            torrent().load(1.0)
                            torrents.beforeChange = { crashes.pass() }
                            torrents.afterChange = { crashes.pass() }
                            crashes.crashAt(point)
                            runCatching { poll() }
                            if (!crashes.isStopped) {
                                crashes.isPaused = true
                                importMovie(id)
                                crashes.isPaused = false
                                runCatching { repeat(2) { poll() } }
                            }
                            isStopped = crashes.isStopped
                            crashes.reset()
                            hasLibraryFile() shouldBe (row(id).importedAt != null)
                            if (isStopped) {
                                // Nothing is lost at any time.
                                if (torrents.torrents.isEmpty()) hasLibraryFile() shouldBe true
                                restart()
                                poll(1.hours)
                                if (row(id).importedAt == null) {
                                    row(id).state shouldBe AcquisitionState.IMPORTING
                                    torrent().state shouldBe "stoppedUP"
                                    importMovie(id)
                                }
                                repeat(4) { poll(1.hours) }
                            }
                            torrents.torrents.shouldBeEmpty()
                            row(id).run {
                                state shouldBe AcquisitionState.FINISHED
                                clientRemoval.shouldBeNull()
                            }
                            hasLibraryFile() shouldBe true
                        }
                    }
                }
                point++
            }
            point shouldBeGreaterThan 6
        }
    })
