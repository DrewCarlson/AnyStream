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
package anystream.acquisition.wanted

import anystream.acquisition.TestClock
import anystream.acquisition.automation.AutomationGate
import anystream.acquisition.decision.toText
import anystream.acquisition.importing.encode
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.search.FakeSite
import anystream.acquisition.search.FakeSites
import anystream.db.AcquisitionDao
import anystream.db.ImportSourceDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.StoredReleaseDao
import anystream.db.TestLibrary
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.db.createImportSource
import anystream.db.createReleaseSearch
import anystream.db.createReleaseSearchResult
import anystream.db.createWantedItem
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaLinkReleaseRow
import anystream.models.RefusalReason
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseSearchId
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedSearchResult
import anystream.models.WantedState
import anystream.models.WantedVersionRow
import anystream.models.api.WantedStatus
import anystream.models.api.WantedSuggestion
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class WantedStatusesTest :
    FunSpec({
        val db by bindTestDatabase()

        class Fixture {
            val clock = TestClock()
            val library = TestLibrary(db)
            val wanted = WantedTitleDao(db)
            val items = WantedItemDao(db)
            val stored = StoredReleaseDao(db)
            val acquisitions = AcquisitionDao(db)
            val profiles = QualityProfileDao(db)
            val releases = MediaLinkReleaseDao(db)
            var isOn = false
            val gate = object : AutomationGate {
                override suspend fun findObstacle(
                    version: WantedVersionRow,
                    item: WantedItemRow?,
                ) = StartObstacle.SUGGESTS_ONLY.takeIf { !isOn || item?.suggestsBecause != null }
            }
            val sites = FakeSites().apply { add(FakeSite("site")) }
            val statuses = WantedStatuses(items, acquisitions, stored, ReleaseSearchDao(db), profiles, releases, sites, gate, clock)
            lateinit var version: WantedVersionRow

            suspend fun add(change: (WantedVersionRow) -> WantedVersionRow = { it }): Fixture {
                val movie = library.addMovie("movie", hasFile = false)
                version = change(createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)))
                wanted.add(createWantedTitle(movie), version)
                items.save(listOf(createWantedItem(version)))
                return this
            }

            suspend fun find(): WantedStatus {
                val titles: List<WantedTitle> = wanted.findMovies()
                val status = statuses.find(titles, ContentAccess.All).getValue(version.id)
                statuses.findStates(titles, ContentAccess.All)[version.id] shouldBe status.state
                return status
            }

            suspend fun state(change: (WantedItemRow) -> WantedItemRow): WantedState? {
                items.save(listOf(change(createWantedItem(version))))
                return find().state
            }

            suspend fun store(
                purpose: StoredSearchPurpose,
                count: Int = 1,
            ) {
                val search = createReleaseSearch(ReleaseSearchId("search-$purpose"), version)
                    .copy(purpose = purpose, foundAt = clock.now(), decideAt = clock.now() + 2.hours)
                stored.save(createWantedItem(version), search, List(count) { createReleaseSearchResult(search.id, it) })
            }
        }

        test("each state of a file has its own") {
            Fixture().add().run {
                state { it } shouldBe WantedState.MISSING
                state { it.copy(availableAt = clock.now() + 1.days) } shouldBe WantedState.NOT_RELEASED
                state { it.copy(availableAt = null) } shouldBe WantedState.NO_DATE
                state { it.copy(fileState = WantedFileState.GONE) } shouldBe WantedState.FILE_GONE
                state { it.copy(fileState = WantedFileState.UNCLEAR) } shouldBe WantedState.FILE_UNCLEAR
                state { it.copy(fileState = WantedFileState.COMPLETE) } shouldBe WantedState.COMPLETE
                state { it.copy(fileState = WantedFileState.BELOW_TARGET) } shouldBe WantedState.UPGRADE_POSSIBLE
                state { it.copy(fileState = WantedFileState.BELOW_TARGET, keepsFile = true) } shouldBe WantedState.COMPLETE
                state { it.copy(fileState = WantedFileState.UNKNOWN_SOURCE) } shouldBe WantedState.COMPLETE
                find().isSourceUnknown shouldBe true
            }
        }

        test("a file that can be replaced is described with its quality and the one it could get") {
            Fixture().add().run {
                val file = library.addFile(version.metadataId)
                val name = checkNotNull(ReleaseParser(clock).parse("Movie.2024.720p.WEB-DL.x264-GROUP")).encode()
                releases.save(MediaLinkReleaseRow(file, versionId = version.id, origin = ReleaseOrigin.IMPORTED, release = name))
                state { it.copy(fileState = WantedFileState.BELOW_TARGET) } shouldBe WantedState.UPGRADE_POSSIBLE
                find().presentQuality shouldBe "720p WEB-DL"
                val profile = profiles.find(version.qualityProfileId).shouldNotBeNull().toProfile()
                val target = profile.tiers[checkNotNull(profile.targetTier)].qualities
                target.map { it.toText() } shouldContain find().targetQuality
                state { it.copy(fileState = WantedFileState.COMPLETE) } shouldBe WantedState.COMPLETE
                find().presentQuality.shouldBeNull()
            }
        }

        test("a suggestion is described, and one that waits has its time") {
            Fixture().add().run {
                store(StoredSearchPurpose.SUGGESTED, count = 3)
                find().run {
                    state shouldBe WantedState.SUGGESTED
                    suggestion shouldBe WantedSuggestion(
                        searchId = ReleaseSearchId("search-SUGGESTED"),
                        releaseTitle = "Movie.2024.1080p.WEB-DL.x264-GROUP0",
                        quality = "1080p WEB-DL",
                        providerName = "Site site",
                        foundAt = clock.now(),
                        otherCount = 2,
                    )
                    waitsUntil shouldBe null
                    obstacle shouldBe StartObstacle.SUGGESTS_ONLY
                }
                store(StoredSearchPurpose.WAITING)
                find().run {
                    state shouldBe WantedState.WAITING
                    // It waits for space or another download, and is only tried again then.
                    waitsUntil shouldBe null
                }
                val profile = profiles.find(version.qualityProfileId).shouldNotBeNull()
                profiles.save(profile.copy(waitMinutes = 120, protocolWaitMinutes = 0))
                find().waitsUntil shouldBe clock.now() + 2.hours
                profiles.save(profile.copy(waitMinutes = 300, protocolWaitMinutes = 120))
                find().waitsUntil shouldBe clock.now() + 2.hours
            }
        }

        test("why a movie is only suggested is told while others are downloaded") {
            Fixture().add().run {
                items.save(listOf(createWantedItem(version).copy(suggestsBecause = SuggestReason.EXISTING)))
                store(StoredSearchPurpose.SUGGESTED)
                find().suggestsBecause.shouldBeNull()
                isOn = true
                find().suggestsBecause shouldBe SuggestReason.EXISTING
            }
        }

        test("a download comes first, but only one of this version") {
            Fixture().add().run {
                store(StoredSearchPurpose.SUGGESTED)
                val row = createAcquisition("download", version.metadataId, version.libraryId, AcquisitionState.NEEDS_ATTENTION)
                acquisitions.insert(row.copy(versionId = version.id), listOf(version.metadataId))
                find().run {
                    state shouldBe WantedState.NEEDS_ATTENTION
                    acquisitionId shouldBe AcquisitionId("download")
                }
                val running = createAcquisition("running", version.metadataId, version.libraryId, AcquisitionState.DOWNLOADING)
                val other = createWantedVersion(version.metadataId, version.libraryId, 2)
                wanted.addVersion(createWantedTitle(version.metadataId), other)
                acquisitions.insert(running.copy(versionId = other.id, infoHash = "1".repeat(40)), listOf(version.metadataId))
                find().state shouldBe WantedState.NEEDS_ATTENTION
                acquisitions.insert(
                    running.copy(id = AcquisitionId("own"), versionId = version.id, infoHash = "2".repeat(40)),
                    listOf(version.metadataId),
                )
                find().state shouldBe WantedState.DOWNLOADING
            }
        }

        test("versions that nobody looks for don't show more") {
            Fixture().add { it.copy(isMonitored = false) }.find().state shouldBe WantedState.NOT_MONITORED
        }

        test("another program takes care of a version") {
            val source = createImportSource()
            ImportSourceDao(db).save(source)
            Fixture().add { it.copy(managedBy = source.id) }.find().state shouldBe WantedState.MANAGED_ELSEWHERE
        }

        test("a search that somebody has asked for is running, or no site has answered it") {
            Fixture().add().run {
                find().isSearching shouldBe false
                val item = createWantedItem(version).copy(searchRequestedAt = clock.now())
                items.save(listOf(item))
                find().run { isSearching to isUnanswered } shouldBe (true to false)
                items.save(listOf(item.copy(lastResult = WantedSearchResult(isUnanswered = true))))
                find().run { isSearching to isUnanswered } shouldBe (true to true)
            }
        }

        test("limited users don't learn of other movies with the same name") {
            Fixture().add().run {
                val limited = ContentAccess(libraryIds = setOf(version.libraryId))
                for (reason in listOf(RefusalReason.UNCERTAIN_TITLE, RefusalReason.TOO_LARGE)) {
                    items.save(listOf(createWantedItem(version).copy(lastResult = WantedSearchResult(1, reason))))
                    find().topReason shouldBe reason
                    statuses.find(wanted.findMovies(), limited).getValue(version.id).topReason shouldBe
                        reason.takeIf { it == RefusalReason.TOO_LARGE }
                }
            }
        }
    })
