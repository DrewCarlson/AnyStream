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

import anystream.models.AcquisitionId
import anystream.models.AvailabilityBasis
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedSearchResult
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.WantedKey
import io.kotest.assertions.throwables.shouldThrow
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
                    isMonitored = true,
                    suggestsBecause = SuggestReason.CANCELLED,
                    nextSearchAt = now + 1.days,
                    lastSearchAt = now,
                    searchRequestedAt = now,
                    searchRequestedBy = UserId("user"),
                    lastResult = WantedSearchResult(14, RefusalReason.TOO_SMALL, isSeason = true),
                    earlyReleaseAt = now,
                    attemptsResetAt = now,
                    releasesResetAt = now,
                    storedSearchId = search.id,
                )
                dao.save(listOf(changed))
                dao.findAll(listOf(item.metadataId)) shouldBe listOf(changed)
                dao.findAllByStoredSearch(search.id) shouldBe listOf(changed)

                ReleaseSearchDao(db).delete(search.id)
                dao.find(versionId, item.metadataId) shouldBe changed.copy(storedSearchId = null)
                dao.save(listOf(item))
                dao.find(versionId, item.metadataId) shouldBe item
            }
        }

        test("results of searches from before there were seasons are still read") {
            Fixture().run {
                val item = add("movie")
                db.execute("UPDATE wanted_item SET last_result = ?", """{"seenCount":3,"topReason":"TOO_SMALL"}""")
                dao.find(item.versionId, item.metadataId)?.lastResult shouldBe WantedSearchResult(3, RefusalReason.TOO_SMALL)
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
                    listOf(item.key),
                    waiting,
                    listOf(createReleaseSearchResult(waiting.id, 1), createReleaseSearchResult(waiting.id, 2)),
                ) shouldBe
                    true
                dao.findAllByStoredSearch(waiting.id) shouldBe listOf(item.copy(storedSearchId = waiting.id))
                stored.findAll() shouldBe listOf(waiting)
                stored.findDue(now - 1.hours).shouldBeEmpty()
                stored.findDue(now) shouldBe listOf(waiting)

                val changed = waiting.copy(purpose = StoredSearchPurpose.SUGGESTED, decideAt = null)
                stored.save(listOf(item.key), changed, listOf(createReleaseSearchResult(waiting.id, 3))) shouldBe true
                stored.findDue(now + 1.days).shouldBeEmpty()
                searches.findResults(waiting.id).map { it.position } shouldBe listOf(3)

                val new = changed.copy(id = ReleaseSearchId("new"))
                stored.save(listOf(item.key), new, emptyList()) shouldBe true
                stored.findAll() shouldBe listOf(new)
                dao.find(item.versionId, item.metadataId)?.storedSearchId shouldBe new.id

                stored.save(listOf(item.copy(versionId = WantedVersionId("other")).key), waiting, emptyList()) shouldBe false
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

        /** A wanted show without files. */
        suspend fun Fixture.addShow(
            episodes: Map<Int, Int>,
            airedAt: Instant? = now,
            change: (WantedItemRow) -> WantedItemRow = { it },
        ): Map<String, WantedItemRow> {
            val show = library.addShow("show", episodes, hasFile = { _, _ -> false }, airedAt = airedAt)
            val version = createWantedVersion(show, library.libraryId(MediaKind.TV))
            wanted.add(createWantedTitle(show), version)
            val rows = episodes.flatMap { (season, count) -> (1..count).map { "s${season}e$it" } }.associateWith { name ->
                change(createEpisodeItem(version, MetadataId("show-$name")).copy(availableAt = airedAt))
            }
            dao.save(rows.values)
            return rows
        }

        test("an episode is only due when it's monitored as well as its version") {
            Fixture().run {
                addShow(mapOf(1 to 3)) { item ->
                    item.copy(nextSearchAt = now, isMonitored = item.metadataId.value != "show-s1e2")
                }
                findDue() shouldBe listOf("show-s1e1", "show-s1e3")
                wanted.setMonitored(listOf(WantedVersionId("show-version1")), false, now)
                findDue().shouldBeEmpty()
                dao.findNextSearchTime().shouldBeNull()
            }
        }

        test("a row isn't monitored unless something says so") {
            Fixture().run {
                val item = addShow(mapOf(1 to 1)).values.single()
                db.execute("DELETE FROM wanted_item")
                dao.save(listOf(item.copy(isMonitored = null)))
                dao.findAll().single().isMonitored shouldBe false
            }
        }

        test("all items of a version are changed at once, and only what is different") {
            Fixture().run {
                val rows = addShow(mapOf(1 to 3))
                val movie = add("movie")
                val versionId = rows.values.first().versionId
                dao.updateAll(versionId) { if (it.metadataId.value == "show-s1e2") it.copy(isMonitored = false) else it }
                dao.findByVersions(listOf(versionId)).filter { it.isMonitored == true }.map { it.metadataId.value } shouldBe
                    listOf("show-s1e1", "show-s1e3")
                shouldThrow<IllegalStateException> {
                    dao.updateAll(versionId) { if (it.metadataId.value == "show-s1e3") error("Stop") else it.copy(keepsFile = true) }
                }
                dao.findByVersions(listOf(versionId, movie.versionId)).none { it.keepsFile } shouldBe true
            }
        }

        /** Four episodes, the first three have the suggestion `pack` together. */
        class GroupFixture(
            val fixture: Fixture,
            val rows: List<WantedItemRow>,
            val version: WantedVersionRow,
        ) {
            val stored = StoredReleaseDao(db)
            val ids = rows.take(3).map { it.metadataId }

            fun search(
                id: String,
                items: List<WantedItemRow>,
            ) = createReleaseSearch(ReleaseSearchId(id), version)
                .copy(purpose = StoredSearchPurpose.SUGGESTED, foundAt = now, itemIds = items.map { it.metadataId })

            suspend fun save(
                items: List<WantedItemRow>,
                id: String = "pack",
                position: Int = 1,
            ) = stored.save(
                items.map { it.key },
                search(id, items),
                listOf(createReleaseSearchResult(ReleaseSearchId(id), position)),
            )

            suspend fun itemsOf(id: String) = fixture.dao.findAllByStoredSearch(ReleaseSearchId(id)).map { it.metadataId }

            suspend fun storedItemsOf(id: String) = ReleaseSearchDao(db).find(ReleaseSearchId(id))?.itemIds
        }

        suspend fun createGroup(): GroupFixture {
            val fixture = Fixture()
            val rows = fixture.addShow(mapOf(1 to 4)).values.toList()
            val version = fixture.wanted.findVersion(rows.first().versionId).shouldNotBeNull()
            return GroupFixture(fixture, rows, version).also { it.save(rows.take(3)) }
        }

        test("three episodes have a stored search together, and each of them can leave it") {
            createGroup().run {
                itemsOf("pack") shouldBe ids
                storedItemsOf("pack") shouldBe ids

                // The others keep their suggestion.
                val own = listOf(rows[0], rows[3])
                stored.save(own.map { it.key }, search("own", own), emptyList()) shouldBe true
                itemsOf("pack") shouldBe ids.drop(1)
                storedItemsOf("pack") shouldBe ids.drop(1)
                itemsOf("own") shouldBe own.map { it.metadataId }
                ReleaseSearchDao(db).findResults(ReleaseSearchId("pack")).size shouldBe 1

                stored.leave(listOf(rows[1].key))
                storedItemsOf("pack") shouldBe ids.drop(2)
                stored.leave(listOf(rows[2].key))
                stored.findAll().map { it.id.value } shouldBe listOf("own")
            }
        }

        test("a search with the id of one that others still have doesn't take it from them") {
            createGroup().run {
                save(rows.take(2), position = 2) shouldBe true
                itemsOf("pack") shouldBe ids.drop(2)
                storedItemsOf("pack") shouldBe ids.drop(2)
                ReleaseSearchDao(db).findResults(ReleaseSearchId("pack")).map { it.position } shouldBe listOf(1)
                val new = stored.findAll().single { it.id.value != "pack" }
                new.itemIds shouldBe ids.take(2)
                itemsOf(new.id.value) shouldBe ids.take(2)
                ReleaseSearchDao(db).findResults(new.id).map { it.position } shouldBe listOf(2)
            }
        }

        test("an item that has left a search meanwhile can still get releases with its id") {
            createGroup().run {
                stored.leave(listOf(rows[0].key))
                save(rows.take(1), position = 2) shouldBe true
                storedItemsOf("pack") shouldBe ids.drop(1)
                stored.findAll().size shouldBe 2
                // With all that have it, it's replaced, also when one of them has left it.
                val last = rows.drop(1).take(2)
                save(last, position = 3) shouldBe true
                stored.leave(listOf(rows[1].key))
                save(last, position = 4) shouldBe true
                storedItemsOf("pack") shouldBe ids.drop(1)
                ReleaseSearchDao(db).findResults(ReleaseSearchId("pack")).map { it.position } shouldBe listOf(4)
            }
        }

        test("a person who downloads one episode takes it out of the suggestion of several") {
            createGroup().run {
                val row = createAcquisition("chosen", version.metadataId, version.libraryId).copy(versionId = version.id)
                val acquisitions = AcquisitionDao(db)
                acquisitions.insert(row.copy(id = AcquisitionId("both"), keepsOthers = true), ids.take(1)) shouldBe true
                itemsOf("pack") shouldBe ids
                acquisitions.insert(row, ids.take(1)) shouldBe true
                itemsOf("pack") shouldBe ids.drop(1)
                storedItemsOf("pack") shouldBe ids.drop(1)
                stored.leave(listOf(rows[1].key))
                storedItemsOf("pack") shouldBe ids.drop(2)
                acquisitions.insert(row.copy(id = AcquisitionId("last")), ids.drop(2)) shouldBe true
                stored.findAll().shouldBeEmpty()
            }
        }

        test("episodes that are deleted leave their stored searches") {
            createGroup().run {
                val metadata = MetadataDao(db)
                val fromFiles = "UPDATE metadata SET provider_id = 'file' WHERE id = ?"
                db.execute(fromFiles, ids[0].value)
                metadata.deleteUnusedEpisodesOfFiles(version.metadataId)
                metadata.find(ids[0]).shouldBeNull()
                storedItemsOf("pack") shouldBe ids.drop(1)
                itemsOf("pack") shouldBe ids.drop(1)
                // One with a file stays.
                fixture.library.addFile(ids[1], version.metadataId)
                ids.drop(1).forEach { db.execute(fromFiles, it.value) }
                metadata.deleteUnusedEpisodesOfFiles(version.metadataId)
                storedItemsOf("pack") shouldBe listOf(ids[1])
                db.execute("DELETE FROM media_link")
                metadata.deleteUnusedEpisodesOfFiles(version.metadataId)
                stored.findAll().shouldBeEmpty()
            }
        }

        test("items that are gone don't stop a stored search for the others") {
            Fixture().run {
                val item = addShow(mapOf(1 to 1)).values.single()
                val version = wanted.findVersion(item.versionId).shouldNotBeNull()
                val search = createReleaseSearch(ReleaseSearchId("search"), version).copy(purpose = StoredSearchPurpose.WAITING)
                StoredReleaseDao(db).save(listOf(item.key, WantedKey(version.id, MetadataId("gone"))), search, emptyList()) shouldBe true
                StoredReleaseDao(db).findAll().single().itemIds shouldBe listOf(item.metadataId)
            }
        }

        test("choosing the file of an episode leaves the files of other episodes alone") {
            Fixture().run {
                val version = wanted.findVersion(addShow(mapOf(1 to 4)).values.first().versionId).shouldNotBeNull()
                val releases = MediaLinkReleaseDao(db)
                val episodes = (1..4).map { MetadataId("show-s1e$it") }

                suspend fun addFile(vararg numbers: Int): MediaLinkId =
                    library.addFile(numbers.map { episodes[it - 1] }, version.metadataId).also { id ->
                        releases.save(MediaLinkReleaseRow(id, versionId = version.id, origin = ReleaseOrigin.IMPORTED))
                    }

                suspend fun versionOf(id: MediaLinkId) = releases.find(id)?.versionId

                suspend fun choose(
                    number: Int,
                    id: MediaLinkId,
                ) = dao.chooseFile(episodes[number - 1], MediaLinkReleaseRow(id, versionId = version.id, origin = ReleaseOrigin.FILE_NAME))

                suspend fun kept() = dao.findAll(episodes).filter { it.keepsFile }.map { it.metadataId }
                val first = addFile(1)
                val better = addFile(1)
                val others = addFile(2, 3)
                val second = addFile(2)
                val last = addFile(4)
                choose(1, better).shouldBeEmpty()
                versionOf(first).shouldBeNull()
                listOf(better, others, second, last).forEach { versionOf(it) shouldBe version.id }
                releases.find(better)?.origin shouldBe ReleaseOrigin.IMPORTED
                kept() shouldBe episodes.take(1)

                // The third one would be without a file.
                choose(2, second) shouldBe listOf(episodes[2])
                listOf(others, second).forEach { versionOf(it) shouldBe version.id }
                kept() shouldBe episodes.take(1)

                choose(2, others).shouldBeEmpty()
                versionOf(second).shouldBeNull()
                versionOf(last) shouldBe version.id
                kept() shouldBe episodes.take(3)

                // One that isn't there anymore doesn't count.
                db.execute("UPDATE media_link SET missing_since = ? WHERE id = ?", "$now", others.value)
                choose(2, second).shouldBeEmpty()
                versionOf(second) shouldBe version.id
            }
        }

        test("keeping a file never turns an episode on") {
            Fixture().run {
                val item = addShow(mapOf(1 to 1)).values.single()
                db.execute("DELETE FROM wanted_item")
                dao.keepFiles(listOf(item.versionId), item.metadataId)
                dao.find(item.versionId, item.metadataId)?.isMonitored shouldBe false
                val movie = add("movie")
                db.execute("DELETE FROM wanted_item")
                dao.keepFiles(listOf(movie.versionId), movie.metadataId)
                dao.find(movie.versionId, movie.metadataId)?.isMonitored shouldBe true
            }
        }
    })
