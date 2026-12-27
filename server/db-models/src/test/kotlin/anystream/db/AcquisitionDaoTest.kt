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

import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionReplacedFileRow
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ContentAccess
import anystream.models.DownloadProtocol
import anystream.models.ImportStep
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.RecycledFileId
import anystream.models.api.ClientDownloadState
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class AcquisitionDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        val now = ACQUISITION_TIME + 1.hours
        val movie = MetadataId("movie")

        test("an unfinished torrent isn't added twice") {
            val dao = AcquisitionDao(db)
            dao.insert(createAcquisition("a", movie, infoHash = "hash"), listOf(movie)).shouldBeTrue()
            dao.insert(createAcquisition("b", movie, infoHash = "hash"), listOf(movie)).shouldBeFalse()
            dao.find(AcquisitionId("b")).shouldBeNull()

            dao.move(AcquisitionId("a"), setOf(AcquisitionState.SENDING), AcquisitionTransition(AcquisitionState.CANCELLED, now))
            dao.insert(createAcquisition("b", movie, infoHash = "hash"), listOf(movie)).shouldBeTrue()
            // Usenet has no hash.
            dao.insert(createAcquisition("c"), emptyList()).shouldBeTrue()
            dao.insert(createAcquisition("d"), emptyList()).shouldBeTrue()
        }

        test("the state only changes from the expected one, together with everything that follows from it") {
            val dao = AcquisitionDao(db)
            val id = AcquisitionId("a")
            dao.insert(createAcquisition("a", movie, infoHash = "hash"), listOf(movie))
            dao.setWaiting(id, AcquisitionWaitingReason.CLIENT_UNREACHABLE, now)
            dao.setWaiting(id, AcquisitionWaitingReason.CLIENT_UNREACHABLE, now + 5.minutes)
            dao.find(id)?.waitingAt shouldBe now

            val failure = AcquisitionTransition(
                to = AcquisitionState.FAILED,
                at = now,
                reason = AcquisitionReason.DANGEROUS_FILE,
                reasonDetail = "movie.mkv.exe",
                removal = AcquisitionRemoval.WITH_FILES,
                event = AcquisitionEventKind.FAILED,
                blocking = ReleaseBlocking(expiresAt = null, isForAllTitles = true),
            )
            dao.move(id, setOf(AcquisitionState.DOWNLOADING), failure).shouldBeNull()
            dao.find(id)?.state shouldBe AcquisitionState.SENDING
            BlockedReleaseDao(db).find(ContentAccess.All, 10, now).releases.shouldBeEmpty()

            val failed = dao.move(id, setOf(AcquisitionState.SENDING, AcquisitionState.CHECKING), failure).shouldNotBeNull()
            dao.find(id) shouldBe failed
            failed.state shouldBe AcquisitionState.FAILED
            failed.finishedAt shouldBe now
            failed.clientRemoval shouldBe AcquisitionRemoval.WITH_FILES
            failed.waitingReason.shouldBeNull()
            val event = dao.findEvents(ContentAccess.All, 10).events.first()
            event.kind shouldBe AcquisitionEventKind.FAILED
            event.reason shouldBe AcquisitionReason.DANGEROUS_FILE
            event.metadataId shouldBe movie
            val blocked = BlockedReleaseDao(db).findFor(null, DownloadProtocol.TORRENT, now).single()
            blocked.infoHash shouldBe "hash"
            blocked.metadataId.shouldBeNull()

            dao.findTracked().map { it.id } shouldContainExactly listOf(id)
            dao.update(id) { it.copy(clientRemoval = null) }
            dao.findTracked().shouldBeEmpty()
        }

        test("borrowed downloads are never removed from the client") {
            val dao = AcquisitionDao(db)
            dao.insert(createAcquisition("a", movie).copy(isBorrowed = true), listOf(movie))
            val transition = AcquisitionTransition(AcquisitionState.CANCELLED, now, removal = AcquisitionRemoval.WITH_FILES)
            dao.move(AcquisitionId("a"), setOf(AcquisitionState.SENDING), transition)?.clientRemoval.shouldBeNull()
        }

        test("a failed change leaves everything as it was") {
            val dao = AcquisitionDao(db)
            val id = AcquisitionId("a")
            dao.insert(createAcquisition("a"), emptyList())
            shouldThrowAny {
                dao.move(id, setOf(AcquisitionState.SENDING), AcquisitionTransition(AcquisitionState.CHECKING, now) { error("Failed") })
            }
            dao.find(id)?.state shouldBe AcquisitionState.SENDING
        }

        test("other fields change without the state") {
            val dao = AcquisitionDao(db)
            val id = AcquisitionId("a")
            dao.insert(createAcquisition("a"), emptyList())
            dao.update(id) { it.copy(clientKey = "key", state = AcquisitionState.FINISHED) }?.state shouldBe AcquisitionState.SENDING
            dao.update(id, setOf(AcquisitionState.SEEDING)) { it.copy(clientKey = "other") }.shouldBeNull()
            dao.find(id)?.clientKey shouldBe "key"

            dao.saveProgress(listOf(AcquisitionProgress(id, ClientDownloadState.STALLED, 100, 40, now, 30)))
            dao.find(id)?.run { listOf(clientState, sizeBytes, leftBytes, progressAt, idleSeconds) } shouldBe
                listOf(ClientDownloadState.STALLED, 100L, 40L, now, 30L)
        }

        test("the plan of files can change until their import starts") {
            val dao = AcquisitionDao(db)
            val id = AcquisitionId("a")
            val episodes = listOf(MetadataId("e1"), MetadataId("e2"))
            dao.insert(createAcquisition("a", MetadataId("show")), episodes)
            dao.saveFiles(
                id,
                listOf(
                    createAcquisitionFile(id, 0, episodes.take(1), targetPath = "/tv/1.mkv"),
                    createAcquisitionFile(id, 1, step = ImportStep.SKIPPED),
                ),
            )
            dao.findFileByTarget("/tv/1.mkv").shouldBeNull()
            dao.changeFile(id, 0, ImportStep.PLACED) { it.copy(step = ImportStep.DONE) }.shouldBeNull()
            dao.changeFile(id, 0, ImportStep.PLANNED) { it.copy(step = ImportStep.TRANSFERRING) }.shouldNotBeNull()
            dao.findFileByTarget("/tv/1.mkv")?.metadataIds shouldBe episodes.take(1)

            val files = dao.saveFiles(
                id,
                listOf(createAcquisitionFile(id, 0), createAcquisitionFile(id, 1, episodes.drop(1)).copy(isAssigned = true)),
            )
            files.map { it.step } shouldContainExactly listOf(ImportStep.TRANSFERRING, ImportStep.PLANNED)
            files.map { it.metadataIds } shouldContainExactly episodes.map(::listOf)
        }

        test("a file that is replaced is only added once") {
            val dao = AcquisitionDao(db)
            val id = AcquisitionId("a")
            dao.insert(createAcquisition("a"), emptyList())
            val file = AcquisitionReplacedFileRow(id, MediaLinkId("old"), fileIndex = 0, isDone = false)
            dao.addReplaced(listOf(file))
            dao.finishReplaced(id, file.mediaLinkId, RecycledFileId("bin"))
            dao.addReplaced(listOf(file))
            dao.findReplaced(id) shouldBe listOf(file.copy(recycledId = RecycledFileId("bin"), isDone = true))
        }

        test("limited users only get what belongs to a title in their libraries") {
            val dao = AcquisitionDao(db)
            val library = TestLibrary(db)
            val child = library.addMovie("child", minAge = 6)
            val adult = library.addMovie("adult", minAge = 18)
            val movies = library.libraryId(MediaKind.MOVIE)
            val shows = library.addShow("show", mapOf(1 to 1)).let { library.libraryId(MediaKind.TV) }
            dao.insert(createAcquisition("child", child, movies), listOf(child))
            dao.insert(createAcquisition("adult", adult, movies), listOf(adult))
            dao.insert(createAcquisition("unlinked"), emptyList())

            suspend fun find(access: ContentAccess) = dao.findEntries(access).map { it.acquisition.id.value }
            find(ContentAccess.All) shouldContainExactlyInAnyOrder listOf("child", "adult", "unlinked")
            find(ContentAccess(setOf(movies))) shouldContainExactlyInAnyOrder listOf("child", "adult")
            find(ContentAccess(setOf(shows))).shouldBeEmpty()
            find(ContentAccess(maxAge = 12)) shouldContainExactly listOf("child")

            dao.findEntry(AcquisitionId("adult"), ContentAccess(maxAge = 12)).shouldBeNull()
            dao.findEvents(ContentAccess(setOf(movies), maxAge = 12), 10).events.map { it.rootMetadataId } shouldBe listOf(child)
            dao.findOpenByTitles(listOf(adult), ContentAccess(maxAge = 12)).shouldBeEmpty()
            dao
                .findOpenByTitles(listOf(adult))
                .single()
                .items
                .single()
                .state shouldBe AcquisitionItemState.WANTED
        }

        test("the history of a season has its episodes and packs, in pages") {
            val dao = AcquisitionDao(db)
            val library = TestLibrary(db)
            val show = library.addShow("show", mapOf(1 to 3, 2 to 1))
            val season = (1..3).map { MetadataId("show-s1e$it") }
            dao.insert(createAcquisition("pack", show), season)
            dao.insert(createAcquisition("other", show), listOf(MetadataId("show-s2e1")))
            dao.insert(createAcquisition("episode", show), season.take(1))

            suspend fun find(
                id: String,
                limit: Int = 10,
                before: Int? = null,
            ) = dao.findEvents(ContentAccess.All, limit, MetadataId(id), before = before)
            find("show-s1").events.map { it.acquisitionId?.value } shouldContainExactly listOf("episode", "pack")
            find("show-s1e2").events.map { it.acquisitionId?.value } shouldContainExactly listOf("pack")

            dao
                .findEvents(ContentAccess.All, 10, acquisitionId = AcquisitionId("other"))
                .events
                .single()
                .metadataId
                ?.value shouldBe
                "show-s2e1"

            val first = find("show", limit = 2)
            first.events.map { it.acquisitionId?.value } shouldContainExactly listOf("episode", "other")
            val second = find("show", limit = 2, before = first.nextCursor.shouldNotBeNull())
            second.events.map { it.acquisitionId?.value } shouldContainExactly listOf("pack")
            second.nextCursor.shouldBeNull()
        }

        test("blocked releases end by themselves and only apply to their title") {
            val dao = AcquisitionDao(db)
            val blocked = BlockedReleaseDao(db)
            dao.insert(createAcquisition("a", movie, infoHash = "hash"), listOf(movie))
            val transition = AcquisitionTransition(
                AcquisitionState.FAILED,
                now,
                AcquisitionReason.STALLED,
                blocking = ReleaseBlocking(now + 30.days),
            )
            dao.move(AcquisitionId("a"), setOf(AcquisitionState.SENDING), transition)
            // The same release fails once more.
            val again = createAcquisition("b", movie, infoHash = "hash").copy(releaseTitle = createAcquisition("a").releaseTitle)
            dao.insert(again, listOf(movie))
            dao.move(again.id, setOf(AcquisitionState.SENDING), transition)
            blocked.find(ContentAccess.All, 10, now).releases shouldHaveSize 1
            val title = createAcquisition("a").releaseTitle

            suspend fun isBlocked(
                metadataId: MetadataId?,
                hash: String?,
                after: Int = 1,
            ) = blocked.findBlocking(metadataId, DownloadProtocol.TORRENT, hash, title, now + after.days) != null
            isBlocked(movie, "HASH").shouldBeTrue()
            isBlocked(movie, "other").shouldBeFalse()
            isBlocked(movie, null).shouldBeTrue()
            isBlocked(MetadataId("other"), "hash").shouldBeFalse()
            isBlocked(null, "hash").shouldBeFalse()
            isBlocked(movie, "hash", after = 31).shouldBeFalse()

            blocked.deleteExpired(now + 31.days)
            blocked.find(ContentAccess.All, 10, now).releases.shouldBeEmpty()
        }
    })
