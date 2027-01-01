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

import anystream.db.tables.references.METADATA
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.AvailabilityBasis
import anystream.models.BlockedReleaseRow
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadProtocol
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PresentFileVersion
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.AutomationCounts
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class AutomationStateDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        val now = ACQUISITION_TIME

        class Fixture {
            val dao = AutomationStateDao(db)
            val stored = StoredReleaseDao(db)
            val items = WantedItemDao(db)
            val wanted = WantedTitleDao(db)
            val acquisitions = AcquisitionDao(db)
            val library = TestLibrary(db)

            suspend fun add(
                name: String,
                changeVersion: (WantedVersionRow) -> WantedVersionRow = { it },
                change: (WantedItemRow) -> WantedItemRow = { it },
            ): WantedItemRow {
                val movie = library.addMovie(name, hasFile = false)
                val version = changeVersion(createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)))
                wanted.add(createWantedTitle(movie), version)
                db.replaceTitleSearch(TitleSearchInfoRow(movie, datesLoadedAt = now), emptyList())
                return change(createWantedItem(version)).also { items.save(listOf(it)) }
            }

            suspend fun find(item: WantedItemRow) = items.find(item.versionId, item.metadataId).shouldNotBeNull()

            suspend fun store(
                item: WantedItemRow,
                purpose: StoredSearchPurpose,
            ): ReleaseSearchId {
                val id = ReleaseSearchId("search-${item.metadataId}")
                val version = wanted.findVersion(item.versionId).shouldNotBeNull()
                val search = createReleaseSearch(id, version).copy(purpose = purpose, foundAt = now)
                stored.save(listOf(item.key), search, listOf(createReleaseSearchResult(id, 1), createReleaseSearchResult(id, 2)))
                return id
            }

            suspend fun download(
                id: String,
                item: WantedItemRow,
                state: AcquisitionState = AcquisitionState.DOWNLOADING,
                change: (AcquisitionRow) -> AcquisitionRow = { it },
            ) {
                val version = wanted.findVersion(item.versionId).shouldNotBeNull()
                val row = createAcquisition(id, item.metadataId, version.libraryId, state)
                    .copy(versionId = version.id, chosenBy = ChosenBy.SERVER, startedBy = AcquisitionStart.FEED)
                acquisitions.insert(change(row), listOf(item.metadataId)) shouldBe true
            }
        }

        test("only movies that are missing already are left out from now on") {
            Fixture().run {
                val missing = add("missing")
                val others = listOf(
                    add("later") { it.copy(availableAt = now + 1.days) },
                    add("with file") { it.copy(fileState = WantedFileState.BELOW_TARGET) },
                    add("cancelled") { it.copy(suggestsBecause = SuggestReason.CANCELLED) },
                    add("without date") { it.copy(availableAt = null, availabilityBasis = AvailabilityBasis.NO_DATE) },
                    add("not monitored", { it.copy(isMonitored = false) }),
                )
                val old = add("old without date") { it.copy(availableAt = null, availabilityBasis = AvailabilityBasis.NO_DATE) }
                for ((id, age) in listOf(old.metadataId to 400.days, others[3].metadataId to 100.days)) {
                    db
                        .update(METADATA)
                        .set(METADATA.FIRST_AVAILABLE_AT, now - age)
                        .where(METADATA.ID.eq(id))
                        .execute()
                }
                dao.turnOn(includesMissing = false, now)
                dao.find().mode shouldBe AutomationMode.ON
                find(missing).suggestsBecause shouldBe SuggestReason.EXISTING
                find(old).suggestsBecause shouldBe SuggestReason.EXISTING
                others.forEach { find(it) shouldBe it }
            }
        }

        test("a movie whose dates weren't loaded counts as missing, unless it isn't out anywhere") {
            Fixture().run {
                val firstDates = mapOf("months ago" to now - 150.days, "without any" to null, "later" to now + 1.days)
                val items = firstDates.mapValues { (name, firstDate) ->
                    add(name) { it.copy(availableAt = (firstDate ?: now) + 365.days, availabilityBasis = AvailabilityBasis.ESTIMATED) }
                        .also { item ->
                            db.replaceTitleSearch(TitleSearchInfoRow(item.metadataId, originalLanguage = "en"), emptyList())
                            db
                                .update(METADATA)
                                .set(METADATA.FIRST_AVAILABLE_AT, firstDate)
                                .where(METADATA.ID.eq(item.metadataId))
                                .execute()
                        }
                }
                dao.turnOn(includesMissing = false, now)
                find(items.getValue("months ago")).suggestsBecause shouldBe SuggestReason.EXISTING
                find(items.getValue("without any")).suggestsBecause shouldBe SuggestReason.EXISTING
                find(items.getValue("later")).suggestsBecause.shouldBeNull()
            }
        }

        test("the missing ones can be included, except those that a person decided about") {
            Fixture().run {
                val missing = add("missing") { it.copy(suggestsBecause = SuggestReason.EXISTING) }
                val cancelled = add("cancelled") { it.copy(suggestsBecause = SuggestReason.CANCELLED) }
                val missingSearch = store(missing, StoredSearchPurpose.SUGGESTED)
                val cancelledSearch = store(cancelled, StoredSearchPurpose.SUGGESTED)
                dao.turnOn(includesMissing = true, now)
                find(missing).suggestsBecause.shouldBeNull()
                find(cancelled).suggestsBecause shouldBe SuggestReason.CANCELLED
                stored.findDue(now).map { it.id } shouldBe listOf(missingSearch)
                stored.findNextDecision() shouldBe now
                ReleaseSearchDao(db).find(cancelledSearch)?.purpose shouldBe StoredSearchPurpose.SUGGESTED
            }
        }

        test("turning it on again changes nothing") {
            Fixture().run {
                dao.turnOn(includesMissing = false, now)
                val missing = add("missing")
                dao.turnOn(includesMissing = false, now)
                find(missing) shouldBe missing
            }
        }

        test("only downloads on their way that no person has picked take up a place") {
            Fixture().run {
                val items = List(6) { add("movie$it") }
                download("loading", items[0])
                download("importing", items[1], AcquisitionState.IMPORTING)
                download("attention", items[2], AcquisitionState.NEEDS_ATTENTION)
                download("superseded", items[3]) { it.copy(isSuperseded = true) }
                download("seeding", items[4], AcquisitionState.SEEDING)
                download("person", items[5]) { it.copy(chosenBy = ChosenBy.PERSON) }
                dao.countActive() shouldBe 2
                dao.findLoadingItems() shouldBe listOf(0, 1, 2, 5).map { items[it].key }.toSet()
                // A search for many movies is as much work for the disks as anything else that nobody has picked.
                download("asked for", items[3]) { it.copy(chosenBy = ChosenBy.SEARCH_NOW) }
                dao.countActive() shouldBe 3
            }
        }

        test("only starts for old movies and better files are counted") {
            Fixture().run {
                val old = add("old") { it.copy(availableAt = now - 60.days) }
                val new = add("new")
                val better = add("better")
                download("a", old)
                download("b", old, AcquisitionState.FAILED) { it.copy(startedBy = AcquisitionStart.NEXT_RELEASE) }
                download("c", old, AcquisitionState.FAILED) { it.copy(createdAt = now - 2.hours) }
                download("d", old, AcquisitionState.FAILED) { it.copy(createdAt = now + 700.days) }
                download("e", new)
                download("f", better) { it.copy(presentFiles = listOf(PresentFileVersion(MediaLinkId("file")))) }
                dao.countOldStartPoints(since = now - 1.hours, until = now, oldBefore = now - 30.days) shouldBe 8
            }
        }

        test("failures in a row are only those that no release is to blame for") {
            Fixture().run {
                val item = add("movie")

                suspend fun fail(
                    number: Int,
                    reason: AcquisitionReason,
                ) = download("$number", item, AcquisitionState.FAILED) { it.copy(createdAt = now + number.minutes, reason = reason) }

                repeat(4) { fail(it, AcquisitionReason.CLIENT_ERROR) }
                dao.haveAllFailed(5, since = null) shouldBe false
                fail(4, AcquisitionReason.CLIENT_ERROR)
                dao.haveAllFailed(5, since = null) shouldBe true
                dao.haveAllFailed(5, since = now) shouldBe false
                fail(5, AcquisitionReason.STALLED)
                dao.haveAllFailed(5, since = null) shouldBe false
            }
        }

        test("those that need attention count since a person has continued") {
            Fixture().run {
                suspend fun addDownload(
                    name: String,
                    state: AcquisitionState = AcquisitionState.NEEDS_ATTENTION,
                    change: (AcquisitionRow) -> AcquisitionRow = { it },
                ) = download(name, add(name), state, change)

                addDownload("before") { it.copy(createdAt = now - 1.hours) }
                addDownload("at once") { it.copy(createdAt = now) }
                addDownload("after") { it.copy(createdAt = now + 1.hours) }
                addDownload("finished", AcquisitionState.FINISHED) { it.copy(createdAt = now + 1.hours) }
                addDownload("person") { it.copy(createdAt = now + 1.hours, chosenBy = ChosenBy.PERSON) }
                dao.countNeedingAttention(since = null) shouldBe 3
                dao.countNeedingAttention(since = now) shouldBe 1
            }
        }

        test("bad releases and those that weren't better are attempts") {
            Fixture().run {
                val item = add("movie")
                download("bad", item, AcquisitionState.FAILED) { it.copy(reason = AcquisitionReason.STALLED) }
                download("client", item, AcquisitionState.FAILED) { it.copy(reason = AcquisitionReason.CLIENT_ERROR) }
                download("as good", item, AcquisitionState.FINISHED)
                acquisitions.setItemState(
                    createAcquisition("as good").id,
                    listOf(item.metadataId),
                    AcquisitionItemState.SKIPPED,
                )
                download("person", item, AcquisitionState.FAILED) {
                    it.copy(reason = AcquisitionReason.STALLED, chosenBy = ChosenBy.PERSON)
                }
                download("other", add("other"), AcquisitionState.FAILED) { it.copy(reason = AcquisitionReason.STALLED) }
                dao.countBadAttempts(item, since = now - 1.days) shouldBe 2
                dao.countBadAttempts(item, since = now) shouldBe 0
            }
        }

        test("a download that a person removed counts until it's reset") {
            Fixture().run {
                val item = add("movie")
                download("imported", item, AcquisitionState.CANCELLED) { it.copy(finishedAt = now, importedAt = now) }
                dao.hasCancelled(item, since = null) shouldBe false
                download("cancelled", item, AcquisitionState.CANCELLED) { it.copy(finishedAt = now) }
                dao.hasCancelled(item, since = null) shouldBe true
                dao.hasCancelled(item, since = now) shouldBe false
            }
        }

        test("counts don't include what a user can't see") {
            Fixture().run {
                val item = add("movie") { it.copy(lastSearchAt = now) }
                store(item, StoredSearchPurpose.SUGGESTED)
                download("imported", item, AcquisitionState.SEEDING) { it.copy(importedAt = now) }
                download("failed", item, AcquisitionState.FAILED) { it.copy(finishedAt = now) }
                download("person", item) { it.copy(chosenBy = ChosenBy.PERSON) }
                dao.count(ContentAccess.All, since = now - 1.days) shouldBe
                    AutomationCounts(searches = 1, suggestions = 1, downloads = 2, imports = 1, failures = 1)
                dao.count(ContentAccess(libraryIds = emptySet()), since = now - 1.days) shouldBe AutomationCounts()
                dao.count(ContentAccess.All, since = now) shouldBe AutomationCounts()
            }
        }

        test("a rejected release is blocked together with what is stored") {
            Fixture().run {
                val item = add("movie")
                val id = store(item, StoredSearchPurpose.SUGGESTED)
                val blocked = BlockedReleaseRow(
                    metadataId = item.metadataId,
                    protocol = DownloadProtocol.TORRENT,
                    releaseTitle = "Movie",
                    reason = AcquisitionReason.BY_USER,
                    blockedAt = now,
                )
                val search = ReleaseSearchDao(db).find(id).shouldNotBeNull()
                stored.save(listOf(item.key), search, emptyList(), blocked) shouldBe true
                stored.findAll().shouldBeEmpty()
                find(item).storedSearchId.shouldBeNull()
                BlockedReleaseDao(db)
                    .findBlocking(item.metadataId, DownloadProtocol.TORRENT, null, "Movie", now)
                    ?.reason shouldBe AcquisitionReason.BY_USER
            }
        }

        test("a search that a download was started from is never changed or deleted here") {
            Fixture().run {
                val id = store(add("movie"), StoredSearchPurpose.USED)
                stored.setPurpose(id, StoredSearchPurpose.WAITING, now)
                stored.delete(id)
                ReleaseSearchDao(db).find(id)?.purpose shouldBe StoredSearchPurpose.USED
            }
        }

        test("new suggestions are only told for movies of this server") {
            Fixture().run {
                val item = add("movie")
                store(item, StoredSearchPurpose.SUGGESTED)
                store(add("waiting"), StoredSearchPurpose.WAITING)
                val source = createImportSource()
                ImportSourceDao(db).save(source)
                store(add("managed", { it.copy(managedBy = source.id) }), StoredSearchPurpose.SUGGESTED)
                stored.findSuggested(after = now - 1.hours, until = now) shouldBe listOf(item.metadataId)
                stored.findSuggested(after = now, until = now + 1.hours).shouldBeEmpty()
            }
        }

        for (chosenBy in ChosenBy.entries) {
            test("a download by $chosenBy that a person removed counts, but not when another one was still loading") {
                Fixture().run {
                    val item = add("movie")
                    download("other", item, AcquisitionState.FAILED) { it.copy(finishedAt = now + 2.hours) }
                    download("cancelled", item, AcquisitionState.CANCELLED) {
                        it.copy(finishedAt = now + 1.hours, chosenBy = chosenBy)
                    }
                    dao.hasCancelled(item, since = null) shouldBe false
                    acquisitions.update(AcquisitionId("other")) { it.copy(finishedAt = now + 30.minutes) }
                    dao.hasCancelled(item, since = null) shouldBe true
                }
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
            items.save(rows.values)
            return rows
        }

        test("only episodes that have aired are missing, also those without a date before another one") {
            Fixture().run {
                val rows = addShow(mapOf(0 to 2, 1 to 3, 2 to 3), airedAt = null)

                suspend fun air(
                    name: String,
                    at: Instant,
                ) {
                    val item = rows.getValue(name)
                    db.execute("UPDATE metadata SET first_available_at = ? WHERE id = ?", "$at", item.metadataId.value)
                    items.save(listOf(item.copy(availableAt = at)))
                }
                air("s1e2", now - 60.days)
                air("s2e2", now - 1.days)
                air("s2e3", now + 6.days)
                items.save(listOf(rows.getValue("s1e3").copy(isMonitored = false)))
                dao.turnOn(includesMissing = false, now)
                items.findAll().filter { it.suggestsBecause == SuggestReason.EXISTING }.map { it.metadataId.value } shouldBe
                    listOf("show-s1e1", "show-s1e2", "show-s2e1", "show-s2e2")
            }
        }

        test("every episode without a date has aired when the show is over") {
            Fixture().run {
                addShow(mapOf(1 to 2), airedAt = null)
                dao.turnOn(includesMissing = false, now)
                items.findAll().none { it.suggestsBecause != null } shouldBe true
                dao.setMode(AutomationMode.OFF)
                db.execute("UPDATE metadata SET show_status = 'ENDED' WHERE id = 'show'")
                dao.turnOn(includesMissing = false, now)
                items.findAll().all { it.suggestsBecause == SuggestReason.EXISTING } shouldBe true
            }
        }

        suspend fun Fixture.downloadEpisodes(
            id: String,
            episodes: List<WantedItemRow>,
            state: AcquisitionState = AcquisitionState.DOWNLOADING,
            change: (AcquisitionRow) -> AcquisitionRow = { it },
        ) {
            val version = wanted.findVersion(episodes.first().versionId).shouldNotBeNull()
            val row = createAcquisition(id, version.metadataId, version.libraryId, state)
                .copy(versionId = version.id, chosenBy = ChosenBy.SERVER, startedBy = AcquisitionStart.FEED)
            acquisitions.insert(change(row), episodes.map { it.metadataId }) shouldBe true
        }

        test("a movie and a pack count more than an episode") {
            Fixture().run {
                val old = now - 60.days
                val rows = addShow(mapOf(1 to 6), airedAt = old).values.toList()

                suspend fun count() = dao.countOldStartPoints(since = now - 1.hours, until = now, oldBefore = now - 30.days)
                downloadEpisodes("episode", rows.take(1))
                count() shouldBe 1
                downloadEpisodes("double", rows.drop(1).take(2))
                count() shouldBe 3
                downloadEpisodes("pack", rows)
                count() shouldBe 7
                download("movie", add("movie") { it.copy(availableAt = old) })
                count() shouldBe 11
                dao.countOldDownloads(MetadataId("show"), now - 30.days) shouldBe 3
                dao.countOldDownloads(MetadataId("movie"), now - 30.days) shouldBe 1

                // One new episode is enough, unless it replaces a file.
                items.save(listOf(rows[0].copy(availableAt = now)))
                count() shouldBe 6
                downloadEpisodes("better", rows.take(1)) { it.copy(presentFiles = listOf(PresentFileVersion(MediaLinkId("file")))) }
                count() shouldBe 7
            }
        }

        test("episodes are loading as long as their download can still have them") {
            Fixture().run {
                val rows = addShow(mapOf(1 to 4)).values.toList()
                downloadEpisodes("pack", rows.take(3))
                downloadEpisodes("done", rows.takeLast(1), AcquisitionState.SEEDING)
                dao.findLoadingItems() shouldBe rows.take(3).map { it.key }.toSet()
                acquisitions.setItemState(AcquisitionId("pack"), listOf(rows[0].metadataId), AcquisitionItemState.NOT_INCLUDED)
                dao.findLoadingItems() shouldBe rows
                    .take(3)
                    .drop(1)
                    .map { it.key }
                    .toSet()
            }
        }

        test("removing a download doesn't count for episodes that it didn't have") {
            Fixture().run {
                val rows = addShow(mapOf(1 to 3)).values.toList()
                downloadEpisodes("pack", rows, AcquisitionState.CANCELLED) { it.copy(finishedAt = now) }
                acquisitions.setItemState(AcquisitionId("pack"), listOf(rows[2].metadataId), AcquisitionItemState.NOT_INCLUDED)
                rows.map { dao.hasCancelled(it, since = null) } shouldBe listOf(true, true, false)
                downloadEpisodes("episode", rows.takeLast(1), AcquisitionState.CANCELLED) { it.copy(finishedAt = now) }
                dao.hasCancelled(rows[2], since = null) shouldBe true
            }
        }

        test("only bad releases with several episodes are failed packs") {
            Fixture().run {
                val rows = addShow(mapOf(1 to 3)).values.toList()

                suspend fun fail(
                    id: String,
                    episodes: List<WantedItemRow>,
                    change: (AcquisitionRow) -> AcquisitionRow = { it },
                ) = downloadEpisodes(id, episodes, AcquisitionState.FAILED) { change(it.copy(reason = AcquisitionReason.INCOMPLETE)) }
                fail("pack", rows)
                fail("episode", rows.take(1))
                fail("client", rows) { it.copy(reason = AcquisitionReason.CLIENT_ERROR) }
                fail("person", rows) { it.copy(chosenBy = ChosenBy.PERSON) }
                fail("earlier", rows) { it.copy(createdAt = now - 40.days) }
                downloadEpisodes("loading", rows)
                dao.findFailedPacks(since = now - 30.days) shouldBe listOf(rows.map { it.key }.toSet())
            }
        }

        test("only new ones without a file are found that somebody searches") {
            Fixture().run {
                val new = add("new") { it.copy(availableAt = now - 2.days) }
                val newer = add("newer") { it.copy(availableAt = now - 1.days) }
                add("old") { it.copy(availableAt = now - 40.days) }
                add("later") { it.copy(availableAt = now + 1.days) }
                add("with file") { it.copy(availableAt = now - 1.days, fileState = WantedFileState.COMPLETE) }
                add("off", { it.copy(isMonitored = false) }) { it.copy(availableAt = now - 1.days) }
                add("item off") { it.copy(availableAt = now - 1.days, isMonitored = false) }
                dao.findNewMissing(now - 30.days, now).map { it.metadataId } shouldBe listOf(new.metadataId, newer.metadataId)
            }
        }

        test("a search for several episodes counts once, and only chosen specials are found") {
            Fixture().run {
                val show = library.addShow("show", mapOf(0 to 2, 1 to 3), hasFile = { _, _ -> false })
                val version = createWantedVersion(show, library.libraryId(MediaKind.TV))
                wanted.add(createWantedTitle(show), version)
                val ids = listOf("show-s0e1", "show-s0e2", "show-s1e1", "show-s1e2", "show-s1e3")
                items.save(
                    ids.map { id ->
                        createEpisodeItem(version, MetadataId(id)).copy(
                            isMonitored = id != "show-s0e2",
                            lastSearchAt = if (id == "show-s1e3") now - 1.hours else now - 2.hours,
                        )
                    },
                )
                dao.count(ContentAccess.All, now - 1.days).searches shouldBe 2
                dao.findSpecials() shouldBe setOf(MetadataId("show-s0e1"))
            }
        }
    })
