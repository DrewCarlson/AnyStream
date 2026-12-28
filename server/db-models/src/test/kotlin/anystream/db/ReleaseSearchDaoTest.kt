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

import anystream.db.tables.references.RELEASE_SEARCH
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadProtocol
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours

class ReleaseSearchDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        val now = ACQUISITION_TIME
        val id = ReleaseSearchId("search")

        class Fixture {
            val dao = ReleaseSearchDao(db)
            val acquisitions = AcquisitionDao(db)
            val library = TestLibrary(db)
            val wanted = WantedTitleDao(db)
            val movie = MetadataId("movie")
            var libraryId = LibraryId("")

            suspend fun start(results: Int = 0): Fixture {
                library.addMovie("movie")
                libraryId = library.libraryId(MediaKind.MOVIE)
                val version = createWantedVersion(movie, libraryId)
                wanted.add(createWantedTitle(movie), version)
                dao.save(createReleaseSearch(id, version), (1..results).map { createReleaseSearchResult(id, it) })
                return this
            }

            suspend fun add(
                name: String,
                state: AcquisitionState,
                previous: String? = null,
                isSuperseded: Boolean = false,
            ): Boolean {
                val row = createAcquisition(name, movie, libraryId, state)
                    .copy(searchId = id, previousId = previous?.let(::AcquisitionId), isSuperseded = isSuperseded)
                return acquisitions.insert(row, listOf(movie))
            }

            /** Like a person does it. */
            suspend fun remove(
                name: String,
                state: AcquisitionState,
            ) {
                val to = if (state.isFinal) state else AcquisitionState.CANCELLED
                val transition = AcquisitionTransition(to, now, event = AcquisitionEventKind.REMOVED)
                acquisitions.move(AcquisitionId(name), setOf(state), transition).shouldNotBeNull()
            }

            suspend fun relevant() = acquisitions.findRelevant(ContentAccess.All).map { it.acquisition.id.value }

            suspend fun withoutNext(): List<String> = dao.findWithoutNext().map { it.id.value }
        }

        test("results are kept in their order and each is taken once") {
            Fixture().start(results = 3).run {
                dao.find(id).shouldNotBeNull().itemIds shouldBe listOf(movie)
                dao.findResults(id).map { it.position } shouldBe listOf(1, 2, 3)
                dao.takeResult(id, 1) shouldBe true
                dao.takeResult(id, 1) shouldBe false
                dao.findResults(id).map { it.position } shouldBe listOf(2, 3)

                dao.replaceResults(id, listOf(createReleaseSearchResult(id, 7)), now + 1.hours)
                dao.findResults(id).map { it.position } shouldBe listOf(7)
                dao.find(id)?.searchedAt shouldBe now + 1.hours

                dao.delete(id)
                dao.findResults(id).shouldBeEmpty()
                // It was deleted meanwhile, so nothing new is stored for it.
                dao.replaceResults(id, listOf(createReleaseSearchResult(id, 7)), now)
                dao.findResults(id).shouldBeEmpty()
            }
        }

        test("a failed download needs another one until there is one") {
            Fixture().start().run {
                add("first", AcquisitionState.FAILED)
                withoutNext() shouldBe listOf("first")
                acquisitions.hasNext(AcquisitionId("first")) shouldBe false
                add("second", AcquisitionState.DOWNLOADING, previous = "first") shouldBe true
                acquisitions.hasNext(AcquisitionId("first")) shouldBe true
                // The first one was handled already.
                add("other", AcquisitionState.SENDING, previous = "first") shouldBe false
                acquisitions.findEntry(AcquisitionId("other"), ContentAccess.All).shouldBeNull()
                withoutNext().shouldBeEmpty()
                dao.countDownloads(id) shouldBe 2
            }
        }

        test("a torrent without sources needs one as long as it isn't complete") {
            Fixture().start().run {
                add("loading", AcquisitionState.DOWNLOADING, isSuperseded = true)
                add("complete", AcquisitionState.SEEDING, isSuperseded = true)
                add("cancelled", AcquisitionState.CANCELLED, isSuperseded = true)
                withoutNext() shouldBe listOf("loading")
            }
        }

        test("nothing is tried for downloads of a search that ended") {
            Fixture().start().run {
                add("first", AcquisitionState.FAILED)
                dao.delete(id)
                withoutNext().shouldBeEmpty()
            }
        }

        test("a search ends with its last download") {
            Fixture().start().run {
                // The one before can be removed while the next one is loading.
                add("first", AcquisitionState.DOWNLOADING, isSuperseded = true)
                add("second", AcquisitionState.DOWNLOADING, previous = "first") shouldBe true
                remove("first", AcquisitionState.DOWNLOADING)
                dao.deleteEnded(before = now + 1.hours)
                dao.find(id).shouldNotBeNull()

                acquisitions.move(
                    AcquisitionId("second"),
                    setOf(AcquisitionState.DOWNLOADING),
                    AcquisitionTransition(AcquisitionState.FINISHED, now),
                )
                dao.deleteEnded(before = now - 1.hours)
                dao.find(id).shouldBeNull()
            }
        }

        test("a search without any download is removed later") {
            Fixture().start().run {
                dao.deleteEnded(before = now)
                dao.find(id).shouldNotBeNull()
                dao.deleteEnded(before = now + 1.hours)
                dao.find(id).shouldBeNull()
            }
        }

        test("a search is gone with its version") {
            Fixture().start(results = 1).run {
                wanted.delete(movie)
                dao.find(id).shouldBeNull()
                dao.findResults(id).shouldBeEmpty()
            }
        }

        test("removing a failed download ends the search") {
            Fixture().start().run {
                add("first", AcquisitionState.FAILED)
                remove("first", AcquisitionState.FAILED)
                dao.find(id).shouldBeNull()
                add("second", AcquisitionState.SENDING, previous = "first") shouldBe false
            }
        }

        test("a download that goes on needs no other one") {
            Fixture().start().run {
                add("first", AcquisitionState.DOWNLOADING, isSuperseded = true)
                acquisitions.update(AcquisitionId("first")) { it.copy(isSuperseded = false) }
                add("second", AcquisitionState.SENDING, previous = "first") shouldBe false
            }
        }

        test("a person who chooses something else ends older searches of the same version") {
            Fixture().start().run {
                add("first", AcquisitionState.FAILED)
                val version = createWantedVersion(movie, libraryId)
                val row = createAcquisition("chosen", movie, libraryId).copy(versionId = version.id)
                val automatic = row.copy(id = AcquisitionId("feed"), startedBy = AcquisitionStart.FEED)
                acquisitions.insert(automatic, listOf(movie))
                acquisitions.insert(row.copy(id = AcquisitionId("both"), keepsOthers = true), listOf(movie))
                dao.find(id).shouldNotBeNull()
                // Only a part of it.
                db.update(RELEASE_SEARCH).set(RELEASE_SEARCH.ITEM_IDS, listOf(movie, MetadataId("other"))).execute()
                acquisitions.insert(row, listOf(movie)) shouldBe true
                dao.find(id)?.itemIds shouldBe listOf(MetadataId("other"))
                acquisitions.insert(row.copy(id = AcquisitionId("again")), listOf(MetadataId("other")))
                dao.find(id).shouldBeNull()
            }
        }

        test("only another try of the server keeps older searches") {
            Fixture().start().run {
                add("first", AcquisitionState.FAILED)
                val version = createWantedVersion(movie, libraryId)
                val row = createAcquisition("server", movie, libraryId)
                    .copy(versionId = version.id, startedBy = AcquisitionStart.PLANNED_SEARCH, chosenBy = ChosenBy.SERVER)
                acquisitions.insert(row, listOf(movie))
                val next = row.copy(AcquisitionId("next"), startedBy = AcquisitionStart.NEXT_RELEASE, chosenBy = ChosenBy.SEARCH_NOW)
                acquisitions.insert(next, listOf(movie))
                dao.find(id).shouldNotBeNull()
                acquisitions.insert(row.copy(AcquisitionId("now"), chosenBy = ChosenBy.SEARCH_NOW), listOf(movie))
                dao.find(id).shouldBeNull()
            }
        }

        test("a search that is used takes the place of what was stored") {
            Fixture().start().run {
                val version = createWantedVersion(movie, libraryId)
                val items = WantedItemDao(db)
                items.save(listOf(createWantedItem(version)))
                val stored = createReleaseSearch(ReleaseSearchId("stored"), version).copy(purpose = StoredSearchPurpose.SUGGESTED)
                StoredReleaseDao(db).save(listOf(createWantedItem(version).key), stored, listOf(createReleaseSearchResult(stored.id, 1)))
                // It has no download, and stays anyway.
                dao.deleteEnded(before = now + 1.hours)
                dao.find(stored.id).shouldNotBeNull()
                dao.save(createReleaseSearch(ReleaseSearchId("used"), version), emptyList(), replaced = stored.id)
                dao.find(stored.id).shouldBeNull()
                dao.findResults(stored.id).shouldBeEmpty()
                items.find(version.id, movie)?.storedSearchId.shouldBeNull()
            }
        }

        test("a suggestion stays for the episodes that something else isn't downloaded for") {
            val library = TestLibrary(db)
            val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, _ -> false })
            val episodes = (1..3).map { MetadataId("show-s1e$it") }
            val version = createWantedVersion(show, library.libraryId(MediaKind.TV))
            WantedTitleDao(db).add(createWantedTitle(show), version)
            val rows = episodes.map { createEpisodeItem(version, it) }
            val items = WantedItemDao(db).also { it.save(rows) }
            val stored = createReleaseSearch(ReleaseSearchId("stored"), version)
                .copy(itemIds = episodes, purpose = StoredSearchPurpose.SUGGESTED)
            StoredReleaseDao(db).save(rows.map { it.key }, stored, listOf(createReleaseSearchResult(stored.id, 1)))

            val dao = ReleaseSearchDao(db)
            val used = createReleaseSearch(ReleaseSearchId("used"), version)
            dao.save(used.copy(itemIds = episodes.take(2)), emptyList(), replaced = stored.id)
            episodes.map { items.find(version.id, it)?.storedSearchId } shouldBe listOf(null, null, stored.id)
            dao.find(stored.id)?.itemIds shouldBe episodes.drop(2)
            dao.findResults(stored.id).size shouldBe 1
            // Nothing is left of it with the last one.
            dao.save(used.copy(id = ReleaseSearchId("other"), itemIds = episodes.drop(2)), emptyList(), replaced = stored.id)
            dao.find(stored.id).shouldBeNull()
        }

        test("the same file of a news server is only downloaded once at a time") {
            Fixture().start().run {
                val row = createAcquisition("first", movie, libraryId)
                    .copy(protocol = DownloadProtocol.USENET, providerId = ReleaseProviderId("site"), releaseKey = "42")
                acquisitions.insert(row, listOf(movie)) shouldBe true
                acquisitions.insert(row.copy(id = AcquisitionId("second")), listOf(movie)) shouldBe false
                acquisitions.insert(row.copy(id = AcquisitionId("other"), releaseKey = "43"), listOf(movie)) shouldBe true
                acquisitions.move(row.id, setOf(row.state), AcquisitionTransition(AcquisitionState.FAILED, now))
                acquisitions.insert(row.copy(id = AcquisitionId("second")), listOf(movie)) shouldBe true
            }
        }

        test("people see when nothing else is tried") {
            Fixture().start().run {
                add("first", AcquisitionState.FAILED)
                relevant() shouldBe listOf("first")
                acquisitions.findWithoutNext(listOf(AcquisitionId("first"))) shouldBe setOf(AcquisitionId("first"))
                dao.giveUp(id, AcquisitionId("first"), now)
                dao.find(id).shouldBeNull()
                acquisitions.find(AcquisitionId("first"))?.gaveUpAt shouldBe now
                relevant() shouldBe listOf("first")
                acquisitions.findRelevantByTitles(listOf(movie), ContentAccess.All).size shouldBe 1

                // Something else was chosen for it.
                val version = createWantedVersion(movie, libraryId)
                acquisitions.update(AcquisitionId("first")) { it.copy(versionId = version.id) }
                acquisitions.insert(createAcquisition("chosen", movie, libraryId).copy(versionId = version.id), listOf(movie))
                relevant() shouldBe listOf("chosen")
            }
        }

        test("failed downloads that stay in their client are counted") {
            Fixture().start().run {
                add("first", AcquisitionState.FAILED)
                dao.countKept(id) shouldBe 0
                acquisitions.update(AcquisitionId("first")) { it.copy(keptReason = AcquisitionKeptReason.PRIVATE_TRACKER) }
                dao.countKept(id) shouldBe 1
                dao.delete(id)
                relevant() shouldBe listOf("first")
                acquisitions.update(AcquisitionId("first")) { it.copy(clientRemoval = AcquisitionRemoval.WITH_FILES) }
                dao.countKept(id) shouldBe 0
                relevant().shouldBeEmpty()
            }
        }
    })
