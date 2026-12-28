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

import anystream.models.AvailabilityBasis
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedSearchResult
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class WantedItemDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        val now = ACQUISITION_TIME

        class Fixture {
            val dao = WantedItemDao(db)
            val wanted = WantedTitleDao(db)
            val library = TestLibrary(db)

            suspend fun add(
                name: String,
                changeVersion: (WantedVersionRow) -> WantedVersionRow = { it },
                change: (WantedItemRow) -> WantedItemRow = { it },
            ): WantedItemRow {
                val movie = library.addMovie(name, hasFile = false)
                val version = changeVersion(createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)))
                wanted.add(createWantedTitle(movie), version)
                return change(createWantedItem(version)).also { dao.save(listOf(it)) }
            }

            suspend fun findDue() = dao.findDue(now).map { it.metadataId.value }
        }

        test("all values are stored and replaced") {
            Fixture().run {
                val item = add("movie")
                val versionId = item.versionId
                dao.find(versionId, item.metadataId) shouldBe item
                val search = createReleaseSearch(ReleaseSearchId("search"), wanted.findVersion(versionId).shouldNotBeNull())
                ReleaseSearchDao(db).save(search, emptyList())
                val changed = WantedItemRow(
                    versionId = versionId,
                    metadataId = item.metadataId,
                    availableAt = null,
                    availabilityBasis = AvailabilityBasis.NO_DATE,
                    fileState = WantedFileState.GONE,
                    keepsFile = true,
                    suggestsBecause = SuggestReason.CANCELLED,
                    nextSearchAt = now + 1.days,
                    lastSearchAt = now,
                    searchRequestedAt = now,
                    searchRequestedBy = UserId("user"),
                    lastResult = WantedSearchResult(14, RefusalReason.TOO_SMALL),
                    earlyReleaseAt = now,
                    attemptsResetAt = now,
                    releasesResetAt = now,
                    storedSearchId = search.id,
                )
                dao.save(listOf(changed))
                dao.findAll(listOf(item.metadataId)) shouldBe listOf(changed)
                dao.findByStoredSearch(search.id) shouldBe changed

                ReleaseSearchDao(db).delete(search.id)
                dao.find(versionId, item.metadataId) shouldBe changed.copy(storedSearchId = null)
                dao.save(listOf(item))
                dao.find(versionId, item.metadataId) shouldBe item
            }
        }

        test("a change starts from the present values") {
            Fixture().run {
                val item = add("movie")
                val expected = item.copy(lastSearchAt = now)
                dao.update(item.versionId, item.metadataId) { it.copy(lastSearchAt = now, metadataId = MetadataId("other")) } shouldBe
                    expected
                dao.find(item.versionId, item.metadataId) shouldBe expected
                dao.update(WantedVersionId("other"), item.metadataId) { error("There is none") }.shouldBeNull()
            }
        }

        test("only monitored titles that nothing else takes care of are due, and what a person asked for") {
            Fixture().run {
                val source = createImportSource()
                ImportSourceDao(db).save(source)
                add("searched") { it.copy(nextSearchAt = now, lastSearchAt = now - 1.days) }
                add("new") { it.copy(nextSearchAt = now - 1.hours) }
                add("later") { it.copy(nextSearchAt = now + 1.hours) }
                add("never")
                add("off", { it.copy(isMonitored = false) }) { it.copy(nextSearchAt = now - 2.days) }
                add("managed", { it.copy(managedBy = source.id) }) { it.copy(nextSearchAt = now - 2.days) }
                add("asked", { it.copy(isMonitored = false) }) { it.copy(searchRequestedAt = now, lastSearchAt = now - 2.days) }
                findDue() shouldBe listOf("new", "asked", "searched")
                dao.findNextSearchTime() shouldBe now - 1.hours
            }
        }

        test("an item that is due and that a person asked for is there once") {
            Fixture().run {
                val item = add("movie") { it.copy(nextSearchAt = now, searchRequestedAt = now) }
                dao.findDue(now) shouldBe listOf(item)
                dao.findAll() shouldBe listOf(item)
            }
        }

        test("releases are stored for an item in place of older ones") {
            Fixture().run {
                val stored = StoredReleaseDao(db)
                val searches = ReleaseSearchDao(db)
                val item = add("movie")
                val version = wanted.findVersion(item.versionId).shouldNotBeNull()

                fun search(
                    id: String,
                    purpose: StoredSearchPurpose,
                    decideAt: Instant? = null,
                ) = createReleaseSearch(ReleaseSearchId(id), version).copy(purpose = purpose, foundAt = now, decideAt = decideAt)
                val used = search("used", StoredSearchPurpose.USED)
                searches.save(used, emptyList())

                val waiting = search("stored", StoredSearchPurpose.WAITING, decideAt = now)
                stored.save(
                    item,
                    waiting,
                    listOf(createReleaseSearchResult(waiting.id, 1), createReleaseSearchResult(waiting.id, 2)),
                ) shouldBe
                    true
                dao.findByStoredSearch(waiting.id) shouldBe item.copy(storedSearchId = waiting.id)
                stored.findAll() shouldBe listOf(waiting)
                stored.findDue(now - 1.hours).shouldBeEmpty()
                stored.findDue(now) shouldBe listOf(waiting)

                val changed = waiting.copy(purpose = StoredSearchPurpose.SUGGESTED, decideAt = null)
                stored.save(item, changed, listOf(createReleaseSearchResult(waiting.id, 3))) shouldBe true
                stored.findDue(now + 1.days).shouldBeEmpty()
                searches.findResults(waiting.id).map { it.position } shouldBe listOf(3)

                val new = changed.copy(id = ReleaseSearchId("new"))
                stored.save(item, new, emptyList()) shouldBe true
                stored.findAll() shouldBe listOf(new)
                dao.find(item.versionId, item.metadataId)?.storedSearchId shouldBe new.id

                stored.save(item.copy(versionId = WantedVersionId("other")), waiting, emptyList()) shouldBe false
                stored.findAll() shouldBe listOf(new)
                searches.find(used.id) shouldBe used
            }
        }

        test("an item goes with its version") {
            Fixture().run {
                val item = add("movie")
                wanted.delete(item.metadataId)
                dao.findAll(listOf(item.metadataId)).shouldBeEmpty()
                dao.findNextSearchTime().shouldBeNull()
            }
        }
    })
