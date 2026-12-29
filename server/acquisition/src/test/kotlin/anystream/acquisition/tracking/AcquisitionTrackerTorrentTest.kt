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
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.db.createAcquisitionFile
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.AcquisitionAction
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AcquisitionTrackerTorrentTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun setUp(): TrackerFixture = TrackerFixture(db).also { it.addClient(DownloadClientType.QBITTORRENT) }

        test("a movie is sent, checked, loaded, given to the import, seeded and removed") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                row(id).state shouldBe AcquisitionState.SENDING
                torrents.torrents.shouldBeEmpty()

                poll()
                row(id).run {
                    state shouldBe AcquisitionState.CHECKING
                    clientKey shouldBe HASH
                    dao.findSource(id).shouldBeNull()
                }
                // Nothing is known about its files yet.
                poll()
                row(id).state shouldBe AcquisitionState.CHECKING
                changes("start").shouldBeEmpty()

                torrent().findMetadata(MOVIE, FakeTorrentFile("movie.mkv", 2_000 * MB), FakeTorrentFile("movie.srt", 1_000))
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                changes("start") shouldHaveSize 1
                changes("filePrio").shouldBeEmpty()

                torrent().load(0.5)
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.DOWNLOADING
                    leftBytes shouldBe 1_000 * MB + 500
                    progressAt shouldBe clock.now()
                }
                importer.requests.shouldBeEmpty()

                torrent().load(1.0)
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.IMPORTING
                    completedAt shouldBe clock.now()
                    folder shouldBe "/downloads/anystream"
                }
                importer.requests shouldContainExactly listOf(id to false)

                importMovie(id)
                torrent().ratio = 0.9
                poll()
                row(id).state shouldBe AcquisitionState.SEEDING
                torrent().ratio = 1.0
                poll()
                row(id).state shouldBe AcquisitionState.FINISHED
                torrents.torrents shouldHaveSize 1
                poll()
                torrents.torrents.shouldBeEmpty()
                changes("delete").single()["deleteFiles"] shouldBe "true"
                row(id).clientRemoval.shouldBeNull()
                changes("add") shouldHaveSize 1
            }
        }

        test("a program is refused before the data is loaded") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                poll()
                torrent().findMetadata(MOVIE, FakeTorrentFile("a/movie.mkv", 2_000 * MB), FakeTorrentFile("a/movie.mkv.exe", 5 * MB))
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.FAILED
                    reason shouldBe AcquisitionReason.DANGEROUS_FILE
                    reasonDetail shouldBe "movie.mkv.exe"
                }
                poll()
                torrents.torrents.shouldBeEmpty()
                changes("start").shouldBeEmpty()
                // For good, and for every title.
                findBlocked(id, "other").shouldNotBeNull().expiresAt.shouldBeNull()
            }
        }

        test("an archive is refused before the data is loaded") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                poll()
                torrent().findMetadata(MOVIE, FakeTorrentFile("movie.rar", 2_000 * MB))
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.FAILED
                    reason shouldBe AcquisitionReason.ARCHIVE
                }
                changes("start").shouldBeEmpty()
                findBlocked(id, "movie").shouldNotBeNull()
                findBlocked(id, "other").shouldBeNull()
            }
        }

        test("episodes that nobody wants aren't loaded") {
            setUp().run {
                addShow()
                val id = add(targetOf("show", "show-s1e1", "show-s1e3"), magnet(name = "Show.S01.1080p.WEB-DL.x264-GROUP"))
                poll()
                val files = (1..3).map { FakeTorrentFile("Show.S01E0$it.1080p.mkv", 500 * MB) }
                torrent().findMetadata("Show.S01", *files.toTypedArray())
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                files.map { it.isWanted } shouldContainExactly listOf(true, false, true)
                torrent().load(1.0)
                poll()
                row(id).state shouldBe AcquisitionState.IMPORTING
            }
        }

        test("nothing can be imported once the client is deleted") {
            setUp().run {
                val id = startMovie()
                deleteClient(DownloadClientId("torrents"))
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.NEEDS_ATTENTION
                    reason shouldBe AcquisitionReason.CLIENT_DELETED
                }
                findBlocked(id, "movie").shouldBeNull()
                queue.find(id, ContentAccess.All)?.action shouldBe AcquisitionAction.REMOVE
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                poll()
                row(id).clientRemoval.shouldBeNull()
            }
        }

        test("episodes that the download doesn't have aren't said to be downloading") {
            setUp().run {
                addShow()
                val id = add(targetOf("show"), magnet(name = "Show.S01.1080p.WEB-DL.x264-GROUP"))
                poll()
                torrent().findMetadata("Show.S01", *(1..2).map { FakeTorrentFile("Show.S01E0$it.1080p.mkv", 500 * MB) }.toTypedArray())
                poll()
                queue
                    .find(id, ContentAccess.All)
                    .shouldNotBeNull()
                    .episodes
                    .associate { it.number to it.state } shouldBe mapOf(
                    1 to AcquisitionItemState.WANTED,
                    2 to AcquisitionItemState.WANTED,
                    3 to AcquisitionItemState.NOT_INCLUDED,
                )
            }
        }

        test("a person who chose the title is asked when the files look like something else") {
            setUp().run {
                addShow()
                val id = add(targetOf("show-s1e1"), magnet(name = "Show.S01E01.1080p.WEB-DL.x264-GROUP"))
                poll()
                torrent().findMetadata("Show", FakeTorrentFile("Show.S01E02.1080p.mkv", 500 * MB))
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.NEEDS_ATTENTION
                    reason shouldBe AcquisitionReason.WRONG_CONTENT
                }
                findBlocked(id, "show").shouldBeNull()
            }
        }

        test("another episode than the wanted one is refused") {
            setUp().run {
                addShow()
                val id = add(targetOf("show-s1e1"), magnet(name = "Show.S01E01.1080p.WEB-DL.x264-GROUP"))
                dao.update(id) { it.copy(startedBy = AcquisitionStart.PLANNED_SEARCH) }
                poll()
                torrent().findMetadata("Show", FakeTorrentFile("Show.S01E02.1080p.mkv", 500 * MB))
                poll()
                row(id).reason shouldBe AcquisitionReason.WRONG_CONTENT
                changes("start").shouldBeEmpty()
            }
        }

        test("files that a person has assigned aren't refused for their names") {
            setUp().run {
                addShow()
                val id = add(targetOf("show-s1e1"), magnet(name = "Show.S01E01.1080p.WEB-DL.x264-GROUP"))
                poll()
                val episode = listOf(MetadataId("show-s1e1"))
                dao.saveFiles(id, listOf(createAcquisitionFile(id, 0, episode).copy(isAssigned = true)))
                val file = FakeTorrentFile("Show.S01E02.1080p.mkv", 500 * MB)
                torrent().findMetadata("Show", file)
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                file.isWanted shouldBe true
            }
        }

        test("nothing happens while the client can't be reached, and the time doesn't count") {
            setUp().run {
                val id = startMovie()
                torrent().state = "stalledDL"
                poll()
                torrents.isUnreachable = true
                pollFor(3.hours)
                row(id).run {
                    state shouldBe AcquisitionState.DOWNLOADING
                    waitingReason shouldBe AcquisitionWaitingReason.CLIENT_UNREACHABLE
                }
                torrents.isUnreachable = false
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.DOWNLOADING
                    waitingReason.shouldBeNull()
                }
                // Neither does the time that the server was turned off.
                restart()
                poll(5.days)
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
            }
        }

        test("a new download waits for the client") {
            setUp().run {
                addMovie()
                torrents.isUnreachable = true
                val id = add(targetOf("movie"))
                pollFor(1.hours)
                row(id).run {
                    state shouldBe AcquisitionState.SENDING
                    waitingReason shouldBe AcquisitionWaitingReason.CLIENT_UNREACHABLE
                }
                torrents.isUnreachable = false
                poll()
                row(id).state shouldBe AcquisitionState.CHECKING
            }
        }

        test("a refused login isn't the fault of a download") {
            setUp().run {
                val id = startMovie()
                torrents.password = "other"
                torrents.endSession()
                pollFor(1.hours)
                row(id).run {
                    state shouldBe AcquisitionState.DOWNLOADING
                    waitingReason shouldBe AcquisitionWaitingReason.CLIENT_UNREACHABLE
                }
            }
        }

        test("removed by hand before it was complete") {
            setUp().run {
                val id = startMovie()
                torrents.torrents.clear()
                // A client that was just started may not have loaded its list yet.
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                poll(1.minutes)
                row(id).run {
                    state shouldBe AcquisitionState.NEEDS_ATTENTION
                    reason shouldBe AcquisitionReason.REMOVED_IN_CLIENT
                }
                findBlocked(id, "movie").shouldBeNull()
            }
        }

        test("removed by hand after it was complete") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                poll()
                torrents.torrents.clear()
                pollFor(10.minutes)
                // Only the import can tell whether the files are still there.
                row(id).state shouldBe AcquisitionState.IMPORTING
                finishImport(id)
                poll()
                poll(1.minutes)
                row(id).run {
                    state shouldBe AcquisitionState.FINISHED
                    clientRemoval.shouldBeNull()
                }
            }
        }

        test("a client that restarts doesn't lose anything") {
            setUp().run {
                val id = startMovie()
                val torrent = torrent()
                torrents.torrents.clear()
                torrents.endSession()
                poll(10.minutes)
                torrents.torrents += torrent
                poll(10.minutes)
                torrents.torrents.clear()
                poll(10.minutes)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
            }
        }

        test("the hash and the category can change") {
            setUp().run {
                val id = startMovie()
                torrent().run {
                    hash = OTHER_HASH
                    infohashV2 = OTHER_HASH + "0".repeat(24)
                    category = "movies"
                    load(0.5)
                }
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.DOWNLOADING
                    clientKey shouldBe OTHER_HASH
                }
                torrent(OTHER_HASH).load(1.0)
                poll()
                row(id).state shouldBe AcquisitionState.IMPORTING
            }
        }

        test("goes on after a restart in every state") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                restart()
                poll()
                row(id).state shouldBe AcquisitionState.CHECKING
                restart()
                torrent().findMetadata(MOVIE, FakeTorrentFile("movie.mkv", 2_000 * MB))
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                restart()
                torrent().load(1.0)
                poll()
                row(id).state shouldBe AcquisitionState.IMPORTING
                restart()
                poll()
                importMovie(id)
                restart()
                poll()
                row(id).state shouldBe AcquisitionState.FINISHED
                restart()
                poll()
                torrents.torrents.shouldBeEmpty()
                changes("add") shouldHaveSize 1
                importer.requests shouldHaveSize 1
            }
        }

        test("a download that arrived before a crash isn't sent again") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                dao.update(id) { it.copy(sendCount = 1) }
                torrents.torrents += FakeTorrent(HASH, "metaDL", "anystream", tagOf(id))
                restart()
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.CHECKING
                    isBorrowed shouldBe false
                }
                changes("add").shouldBeEmpty()
            }
        }

        test("a torrent of somebody else is imported, but never changed") {
            setUp().run {
                addMovie()
                val other = FakeTorrent(HASH, "downloading", category = "mine").apply {
                    files = listOf(FakeTorrentFile("movie.mkv", 2_000 * MB))
                    load(0.2)
                }
                torrents.torrents += other
                val id = add(targetOf("movie"))
                repeat(3) { poll() }
                row(id).run {
                    state shouldBe AcquisitionState.DOWNLOADING
                    isBorrowed shouldBe true
                }
                // Nobody of us decides how long it may take.
                other.state = "stalledDL"
                pollFor(1.hours)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                other.load(1.0)
                poll()
                row(id).state shouldBe AcquisitionState.IMPORTING
                finishImport(id)
                other.ratio = 10.0
                repeat(3) { poll() }
                row(id).state shouldBe AcquisitionState.FINISHED
                torrents.torrents shouldContainExactly listOf(other)
                torrents.changes.shouldBeEmpty()
            }
        }

        test("a torrent of somebody else that is complete already") {
            setUp().run {
                addMovie()
                torrents.torrents += FakeTorrent(HASH, category = "mine").apply {
                    files = listOf(FakeTorrentFile("movie.mkv", 2_000 * MB))
                    load(1.0)
                }
                val id = add(targetOf("movie"))
                repeat(3) { poll() }
                row(id).state shouldBe AcquisitionState.IMPORTING
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                poll()
                row(id).state shouldBe AcquisitionState.CANCELLED
                torrents.torrents shouldHaveSize 1
                torrents.changes.shouldBeEmpty()
            }
        }

        test("a public torrent without sources fails after a while") {
            setUp().run {
                val id = startMovie()
                torrent().load(0.5)
                torrent().state = "stalledDL"
                poll()
                pollFor(10.minutes)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                pollFor(10.minutes)
                row(id).run {
                    state shouldBe AcquisitionState.FAILED
                    reason shouldBe AcquisitionReason.STALLED
                }
                poll()
                torrents.torrents.shouldBeEmpty()
                // It can have sources again some day.
                findBlocked(id, "movie").shouldNotBeNull().expiresAt.shouldNotBeNull()
            }
        }

        test("a torrent that never starts fails, but not while it's paused") {
            setUp().run {
                val id = startMovie()
                torrent().state = "stoppedDL"
                pollFor(1.hours)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                torrent().state = "stalledDL"
                pollFor(15.minutes)
                row(id).reason shouldBe AcquisitionReason.STALLED
            }
        }

        test("a private torrent is kept once it has loaded something") {
            setUp().run {
                val id = startMovie(isPrivate = true)
                torrent().load(0.5)
                poll()
                torrent().state = "stalledDL"
                pollFor(1.hours)
                row(id).run {
                    state shouldBe AcquisitionState.DOWNLOADING
                    isSuperseded shouldBe true
                }
                torrent().load(0.6)
                poll()
                row(id).isSuperseded shouldBe false
                changes("delete").shouldBeEmpty()
            }
        }

        test("a private torrent that goes on after another release took its place") {
            setUp().run {
                val id = startMovie(isPrivate = true)
                torrent().load(0.5)
                poll()
                torrent().state = "stalledDL"
                pollFor(1.hours)
                addSearch(id)
                val next = createAcquisition("next", MetadataId("movie"), state = AcquisitionState.FINISHED).copy(previousId = id)
                states.add(next, listOf(MetadataId("movie"))) shouldBe true
                row(id).startedBy shouldBe AcquisitionStart.USER

                torrent().load(1.0)
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.IMPORTING
                    // The import compares it with the file that is there by now, whoever chose it.
                    startedBy shouldBe AcquisitionStart.NEXT_RELEASE
                }
                changes("delete").shouldBeEmpty()
            }
        }

        test("a magnet link without anybody who knows its files") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                poll()
                pollFor(15.minutes)
                row(id).run {
                    state shouldBe AcquisitionState.FAILED
                    reason shouldBe AcquisitionReason.NO_METADATA
                }
            }
        }

        test("limits of seconds are looked at often enough, but only what was seen counts") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.QBITTORRENT) {
                it.copy(metadataLimitMinutes = 0.5, startLimitMinutes = 0.5, stalledLimitMinutes = 0.5)
            }
            fixture.run {
                val id = startMovie()
                torrent().load(0.5)
                torrent().state = "stalledDL"
                poll()
                repeat(4) { poll() }
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                // The computer was asleep, and its torrents need a moment to go on.
                poll(8.hours)
                repeat(5) { poll() }
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                torrent().load(0.6)
                poll()
                torrent().state = "stalledDL"
                repeat(5) { poll() }
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.FAILED
                    reason shouldBe AcquisitionReason.STALLED
                }
            }
        }

        test("an outage of the network isn't the fault of the torrents") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.QBITTORRENT) { it.copy(startLimitMinutes = 0.5, stalledLimitMinutes = 0.5) }
            fixture.run {
                val ids = mutableListOf(startMovie())
                addMovie("other")
                ids += add(targetOf("other"), magnet(OTHER_HASH))
                poll()
                torrent(OTHER_HASH).findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                poll()

                suspend fun states() = ids.map { row(it).state }
                val torrents = listOf(torrent(), torrent(OTHER_HASH))
                torrents.forEach { it.load(0.5) }
                poll()
                torrents.forEach { it.state = "stalledDL" }
                repeat(60) { poll() }
                states() shouldBe listOf(AcquisitionState.DOWNLOADING, AcquisitionState.DOWNLOADING)

                // The others show that the network is back, so this one has lost its sources.
                torrents[1].load(0.6)
                repeat(2) { poll() }
                states() shouldBe listOf(AcquisitionState.DOWNLOADING, AcquisitionState.DOWNLOADING)
                repeat(12) { round ->
                    torrents[1].load(0.61 + round / 100.0)
                    poll()
                }
                states() shouldBe listOf(AcquisitionState.FAILED, AcquisitionState.DOWNLOADING)
            }
        }

        test("slow torrents that load something now and then don't keep one without sources") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.QBITTORRENT) { it.copy(startLimitMinutes = 60.0, stalledLimitMinutes = 60.0) }
            fixture.run {
                val dead = startMovie()
                val slow = listOf(OTHER_HASH, "c".repeat(40)).mapIndexed { index, hash ->
                    addMovie("other$index")
                    add(targetOf("other$index"), magnet(hash)).also {
                        poll()
                        torrent(hash).findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                        poll()
                    } to torrent(hash)
                }
                torrent().load(0.1)
                slow.forEach { (_, torrent) -> torrent.load(0.1) }
                poll()
                torrent().state = "stalledDL"
                slow.forEach { (_, torrent) -> torrent.state = "stalledDL" }
                repeat(150) { round ->
                    if (round % 8 == 0) slow.forEach { (_, torrent) -> torrent.load(0.11 + round / 1000.0) }
                    poll(30.seconds)
                }
                row(dead).state shouldBe AcquisitionState.FAILED
                slow.map { (id) -> row(id).state }.toSet() shouldBe setOf(AcquisitionState.DOWNLOADING)
            }
        }

        test("torrents that stay without sources for days fail in the end") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.QBITTORRENT) { it.copy(stalledLimitMinutes = 0.5) }
            fixture.run {
                val first = startMovie()
                addMovie("other")
                val second = add(targetOf("other"), magnet(OTHER_HASH))
                poll()
                torrent(OTHER_HASH).findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                poll()
                listOf(torrent(), torrent(OTHER_HASH)).forEach { it.load(0.5) }
                poll()
                listOf(torrent(), torrent(OTHER_HASH)).forEach { it.state = "stalledDL" }
                poll()
                clock.advance(1.days)
                repeat(10) { poll() }
                listOf(first, second).map { row(it).state } shouldBe listOf(AcquisitionState.FAILED, AcquisitionState.FAILED)
            }
        }

        test("a private torrent stays replaced, however short the limit is") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.QBITTORRENT) { it.copy(stalledLimitMinutes = 0.5) }
            fixture.run {
                val id = startMovie(isPrivate = true)
                torrent().load(0.5)
                poll()
                torrent().state = "stalledDL"
                repeat(7) { poll() }
                row(id).isSuperseded shouldBe true
                // Nothing else is active, so the client is asked less often.
                repeat(3) {
                    poll(1.minutes)
                    row(id).isSuperseded shouldBe true
                }
            }
        }

        test("a magnet link has its time once it's its turn, and qBittorrent the time to stop it") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.QBITTORRENT) { it.copy(metadataLimitMinutes = 0.5) }
            fixture.run {
                addMovie()
                val id = add(targetOf("movie"))
                poll()
                torrent().state = "queuedDL"
                pollFor(1.hours)
                row(id).state shouldBe AcquisitionState.CHECKING
                torrent().state = "metaDL"
                repeat(5) { poll() }
                torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                torrent().state = "downloading"
                repeat(8) { poll() }
                // It would stop after the start as well.
                changes("start").shouldBeEmpty()
                row(id).state shouldBe AcquisitionState.CHECKING
                torrent().state = "stoppedDL"
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
            }
        }

        test("a removal is repeated until the torrent is gone") {
            setUp().run {
                val id = startMovie()
                torrents.ignoredDeletes = 2
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                poll()
                changes("delete") shouldHaveSize 1
                row(id).clientRemoval shouldBe AcquisitionRemoval.WITH_FILES
                // Not again at once.
                poll()
                changes("delete") shouldHaveSize 1
                poll(1.minutes)
                changes("delete") shouldHaveSize 2
                torrents.isUnreachable = true
                poll(5.minutes)
                row(id).clientRemoval shouldBe AcquisitionRemoval.WITH_FILES
                torrents.isUnreachable = false
                restart()
                poll()
                torrents.torrents.shouldBeEmpty()
                row(id).run {
                    state shouldBe AcquisitionState.CANCELLED
                    clientRemoval.shouldBeNull()
                }
            }
        }

        test("a torrent that a person has added again isn't removed") {
            setUp().run {
                val id = startMovie()
                torrent().tags = ""
                torrent().category = "mine"
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                poll()
                torrents.torrents shouldHaveSize 1
                row(id).clientRemoval.shouldBeNull()
            }
        }

        test("a download without a title is only followed") {
            setUp().run {
                val id = add(target = null)
                poll()
                changes("add").single()["stopCondition"] shouldBe "None"
                torrent().findMetadata("Anything", FakeTorrentFile("setup.exe", 5 * MB))
                torrent().load(0.5)
                poll()
                poll()
                torrent().state = "stalledDL"
                pollFor(1.hours)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                torrent().load(1.0)
                torrent().ratio = 10.0
                repeat(3) { poll(1.days) }
                row(id).state shouldBe AcquisitionState.SEEDING
                importer.requests.shouldBeEmpty()
                torrents.changes.map { it.first }.toSet() shouldBe setOf("torrents/createCategory", "torrents/add")

                torrents.torrents.clear()
                poll()
                poll(1.minutes)
                row(id).state shouldBe AcquisitionState.FINISHED
            }
        }

        test("the name of a magnet link without one is found later") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"), magnet(name = null))
                row(id).releaseTitle shouldBe UNNAMED_RELEASE
                poll()
                torrent().findMetadata(MOVIE, FakeTorrentFile("movie.mkv", 2_000 * MB))
                poll()
                row(id).releaseTitle shouldBe MOVIE
                queue
                    .find(id, everybody.access)
                    .shouldNotBeNull()
                    .quality
                    .shouldNotBeNull()
            }
        }

        test("two downloads for the same episode") {
            setUp().run {
                addShow()
                val name = "Show.S01E01.1080p.WEB-DL.x264-GROUP"
                val ids = listOf(HASH, OTHER_HASH).map { hash -> add(targetOf("show-s1e1"), magnet(hash, name)) }
                poll()
                torrents.torrents.forEach { it.findMetadata(name, FakeTorrentFile("$name.mkv", 500 * MB)) }
                poll()
                torrent(OTHER_HASH).load(1.0)
                poll()
                ids.map { row(it).state } shouldContainExactly listOf(AcquisitionState.DOWNLOADING, AcquisitionState.IMPORTING)
                // The one that is further.
                queue.findForTitles(listOf(MetadataId("show-s1e1")), everybody.access, canManage = true).values.single().run {
                    state shouldBe AcquisitionState.IMPORTING
                    acquisitionId shouldBe ids.last()
                }
                torrent().load(1.0)
                poll()
                importer.requests.map { it.first } shouldContainExactly ids.reversed()
            }
        }

        test("waits for enough space") {
            setUp().run {
                torrents.freeBytes = 2_500 * MB
                val id = startMovie()
                row(id).run {
                    state shouldBe AcquisitionState.CHECKING
                    waitingReason shouldBe AcquisitionWaitingReason.NOT_ENOUGH_SPACE
                }
                changes("start").shouldBeEmpty()
                torrents.freeBytes = 3_500 * MB
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.DOWNLOADING
                    waitingReason.shouldBeNull()
                }
            }
        }

        context("space for a download that nobody has asked for") {
            suspend fun TrackerFixture.startAutomatic(): AcquisitionId {
                addWantedMovie()
                val id = add(targetOf("movie"))
                dao.update(id) { it.copy(chosenBy = ChosenBy.SERVER) }
                poll()
                torrent().findMetadata(MOVIE, FakeTorrentFile("$MOVIE/movie.mkv", 2_000 * MB))
                return id
            }

            test("the library needs it too, next to what is kept free") {
                setUp().run {
                    val id = startAutomatic()
                    libraryDisk.freeBytes = 21_000 * MB
                    poll()
                    row(id).waitingReason shouldBe AcquisitionWaitingReason.NOT_ENOUGH_SPACE
                    changes("start").shouldBeEmpty()
                    libraryDisk.freeBytes = 23_000 * MB
                    poll()
                    row(id).state shouldBe AcquisitionState.DOWNLOADING
                }
            }

            test("a library that isn't connected is waited for") {
                setUp().run {
                    val id = startAutomatic()
                    files.isConnected = false
                    poll()
                    row(id).waitingReason shouldBe AcquisitionWaitingReason.LIBRARY_DISCONNECTED
                    changes("start").shouldBeEmpty()
                    files.isConnected = true
                    poll()
                    row(id).state shouldBe AcquisitionState.DOWNLOADING
                }
            }

            test("a person doesn't wait for the library") {
                setUp().run {
                    val id = startAutomatic()
                    dao.update(id) { it.copy(chosenBy = ChosenBy.PERSON) }
                    libraryDisk.freeBytes = 0
                    poll()
                    row(id).state shouldBe AcquisitionState.DOWNLOADING
                }
            }
        }

        test("only some are downloaded at the same time") {
            setUp().run {
                addMovie()
                val movies = library.libraryId(MediaKind.MOVIE)
                repeat(20) { index ->
                    val row = createAcquisition("other$index", MetadataId("other"), movies, AcquisitionState.CHECKING)
                    dao.insert(row.copy(clientId = DownloadClientId("torrents"), clientKey = "$index".padStart(40, '0')), emptyList())
                }
                val id = add(targetOf("movie"))
                val withoutTitle = add(target = null, source = magnet(OTHER_HASH))
                poll()
                row(id).waitingReason shouldBe AcquisitionWaitingReason.TOO_MANY_DOWNLOADS
                row(withoutTitle).clientKey shouldBe OTHER_HASH
                // The others are gone from the client.
                poll(1.minutes)
                poll()
                row(id).state shouldBe AcquisitionState.CHECKING
            }
        }

        test("a torrent that the client refuses") {
            setUp().run {
                addMovie()
                val create = torrents.createTorrent
                torrents.createTorrent = { null }
                val id = add(targetOf("movie"))
                poll()
                poll()
                // The next attempt waits.
                changes("add") shouldHaveSize 1
                poll(1.minutes)
                poll(2.minutes)
                row(id).run {
                    state shouldBe AcquisitionState.NEEDS_ATTENTION
                    reason shouldBe AcquisitionReason.CLIENT_REFUSED
                }
                changes("add") shouldHaveSize 3
                torrents.createTorrent = create
                queue.retry(id, replacesFile = false, everybody)
                poll()
                row(id).state shouldBe AcquisitionState.CHECKING
            }
        }

        test("goes on when a problem was solved in the client") {
            setUp().run {
                val id = startMovie()
                torrent().load(0.5)
                torrent().run {
                    state = "error"
                    torrents.warnings += """File error alert. Torrent: "$name". File: "$folder/$name". Reason: "No space left on device""""
                }
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.NEEDS_ATTENTION
                    reason shouldBe AcquisitionReason.CLIENT_DISK_FULL
                }
                torrent().state = "downloading"
                poll()
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
            }
        }

        test("every combination of seeding goals") {
            class Case(
                val name: String,
                val isRemoved: Boolean,
                val ratio: Double,
                val seeded: Int,
                val isPrivate: Boolean = false,
                val ratioGoal: Double? = null,
                val minutesGoal: Int? = null,
                val needsBoth: Boolean = false,
                val minimumRatio: Double? = null,
                val minimumMinutes: Int? = null,
                val isImported: Boolean = true,
            )
            val cases = listOf(
                Case("public, usual ratio", true, ratio = 1.0, seeded = 0),
                Case("public, usual time", true, ratio = 0.1, seeded = 7 * 24 * 60),
                Case("public, neither", false, ratio = 0.9, seeded = 6 * 24 * 60),
                Case("private without a known goal", false, ratio = 9.0, seeded = 90 * 24 * 60, isPrivate = true),
                Case("private, minimum time", true, ratio = 0.0, seeded = 120, isPrivate = true, minimumMinutes = 120),
                Case("private, minimum time missed", false, 9.0, seeded = 119, isPrivate = true, minimumMinutes = 120, minimumRatio = 1.0),
                Case("private, minimum ratio", true, ratio = 1.0, seeded = 0, isPrivate = true, minimumRatio = 1.0),
                Case("own ratio", true, ratio = 2.0, seeded = 0, isPrivate = true, ratioGoal = 2.0),
                Case("own ratio instead of the usual one", false, ratio = 1.5, seeded = 0, ratioGoal = 2.0),
                Case("own time", true, ratio = 0.0, seeded = 60, ratioGoal = 2.0, minutesGoal = 60),
                Case("both needed, one reached", false, ratio = 2.0, seeded = 59, ratioGoal = 2.0, minutesGoal = 60, needsBoth = true),
                Case("both needed and reached", true, ratio = 2.0, seeded = 60, ratioGoal = 2.0, minutesGoal = 60, needsBoth = true),
                Case("own ratio, minimum missed", false, ratio = 2.0, seeded = 60, ratioGoal = 2.0, minimumMinutes = 120),
                Case("not imported yet", false, ratio = 9.0, seeded = 0, isImported = false),
            )
            setUp().run {
                addMovie()
                cases.forEachIndexed { index, case ->
                    val hash = "$index".padStart(40, '0')
                    val row = createAcquisition("case$index", MetadataId("movie"), state = AcquisitionState.SEEDING, infoHash = hash).copy(
                        clientId = DownloadClientId("torrents"),
                        clientKey = hash,
                        importedAt = clock.now().takeIf { case.isImported },
                        ratioGoal = case.ratioGoal,
                        seedMinutesGoal = case.minutesGoal,
                        needsBothGoals = case.needsBoth,
                        minimumRatio = case.minimumRatio,
                        minimumSeedMinutes = case.minimumMinutes,
                    )
                    dao.insert(row, emptyList())
                    if (case.isImported) addToLibrary(row.id)
                    torrents.torrents += FakeTorrent(hash, "stalledUP", "anystream", tagOf(row.id), left = 0).apply {
                        savePath = "/downloads/anystream"
                        folder = savePath
                        isPrivate = case.isPrivate
                        ratio = case.ratio
                        seedingSeconds = case.seeded * 60L
                    }
                }
                poll()
                val removed = cases
                    .filterIndexed { index, _ -> row(AcquisitionId("case$index")).state == AcquisitionState.FINISHED }
                    .map { it.name }
                removed shouldContainExactly cases.filter { it.isRemoved }.map { it.name }
            }
        }

        test("nothing is removed when that's turned off") {
            TrackerFixture(db).run {
                addClient(DownloadClientType.QBITTORRENT) { it.copy(removesFinished = false) }
                val id = startMovie()
                torrent().load(1.0)
                torrent().ratio = 9.0
                poll()
                finishImport(id)
                repeat(3) { poll(30.seconds) }
                row(id).state shouldBe AcquisitionState.SEEDING
                torrents.torrents shouldHaveSize 1
            }
        }

        test("a client that refuses the start isn't asked all the time, and needs a person in the end") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                poll()
                torrent().findMetadata(MOVIE, FakeTorrentFile("movie.mkv", 2_000 * MB))
                torrents.refused += "torrents/start"
                repeat(20) { poll() }
                torrents.paths.count { it == "torrents/start" } shouldBe 2
                row(id).state shouldBe AcquisitionState.CHECKING
                pollFor(1.hours)
                row(id).run { state to reason } shouldBe (AcquisitionState.NEEDS_ATTENTION to AcquisitionReason.CLIENT_ERROR)
            }
        }

        test("nothing is written for a torrent that only seeds") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                repeat(2) { poll() }
                finishImport(id)
                torrent().ratio = 0.9
                poll()
                db.execute("CREATE TRIGGER writes BEFORE UPDATE ON acquisition BEGIN SELECT RAISE(ABORT, 'Nothing has changed'); END")
                poll()
                db.execute("DROP TRIGGER writes")
                row(id).state shouldBe AcquisitionState.SEEDING
            }
        }

        test("an import that nobody works on is noticed") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                repeat(2) { poll() }
                importer.resumed shouldContain id
            }
        }

        test("downloads are still followed after any kind of error") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                repeat(2) { poll() }
                importer.resumed.clear()
                importer.onResume = { throw StackOverflowError() }
                try {
                    tracker.start()
                    eventually(10.seconds) {
                        tracker.wake()
                        importer.resumed.count { it == id } shouldBeGreaterThan 1
                    }
                } finally {
                    scope.coroutineContext.job.cancelAndJoin()
                }
            }
        }
    })
