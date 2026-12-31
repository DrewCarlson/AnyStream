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

import anystream.models.ChosenBy
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.ReleaseFeedRow
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.ReleaseProviderStatusRow
import anystream.models.ReleaseSearchId
import anystream.models.RequestPurpose
import anystream.models.SearchCategory
import anystream.models.StoredSearchPurpose
import anystream.models.WantedVersionId
import anystream.models.api.WantedKey
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours

class ReleaseProviderDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        val now = ACQUISITION_TIME
        val id = ReleaseProviderId("site")

        test("settings are added and replaced") {
            val dao = ReleaseProviderDao(db)
            val provider = ReleaseProviderRow(
                id = id,
                isEnabled = true,
                address = "https://site.test",
                secret = "encrypted",
                credentialsOrigin = "https://site.test:443",
                priority = 10,
                minimumSeeders = 3,
                ratioGoal = 1.5,
                seedMinutesGoal = 60,
                needsBothGoals = true,
                packNeedsBothGoals = false,
                multiLanguages = """["deu"]""",
                searchLimit = 100,
                allowsThanks = false,
            )
            dao.save(provider)
            dao.find(id) shouldBe provider
            val changed = provider.copy(isEnabled = false, address = null, secret = null, ratioGoal = null, searchLimit = null)
            dao.save(changed)
            dao.findAll() shouldBe listOf(changed)
            dao.find(ReleaseProviderId("other")).shouldBeNull()
        }

        test("the status is replaced and removed") {
            val dao = ReleaseProviderDao(db)
            val status = ReleaseProviderStatusRow(
                providerId = id,
                problem = ProviderProblem.LIMIT_REACHED,
                failedAt = now,
                failingAt = now - 1.hours,
                failureLevel = 2,
                retryAt = now + 1.hours,
            )
            dao.saveStatus(status)
            dao.findStatus(id) shouldBe status
            val working = status.copy(problem = null, failingAt = null, retryAt = null, succeededAt = now, failureLevel = 1)
            dao.saveStatus(working)
            dao.findStatuses() shouldBe listOf(working)
            dao.deleteStatus(id)
            dao.findStatus(id).shouldBeNull()
        }

        test("requests are counted for their time and kind") {
            val dao = ReleaseProviderDao(db)
            dao.addRequest(id, isDownload = false, now - 24.hours)
            dao.addRequest(id, isDownload = false, now - 2.hours)
            dao.addRequest(id, isDownload = true, now)
            dao.addRequest(ReleaseProviderId("other"), isDownload = false, now)
            dao.countRequests(id, isDownload = false, since = now - 24.hours) shouldBe 1
            dao.countRequests(id, isDownload = false, since = now - 25.hours) shouldBe 2
            dao.countRequests(id, isDownload = true, since = now - 24.hours) shouldBe 1
            dao.findRequestTime(id, isDownload = false, since = now - 25.hours, position = 1) shouldBe now - 2.hours
            dao.findRequestTime(id, isDownload = false, since = now - 25.hours, position = 2) shouldBe now - 24.hours
            dao.findRequestTime(id, isDownload = false, since = now - 24.hours, position = 2).shouldBeNull()
            dao.addRequest(id, isDownload = false, now - 1.hours, RequestPurpose.FEED)
            val day = now - 24.hours
            dao.findRequestTime(id, isDownload = false, since = day, position = 1, setOf(RequestPurpose.FEED)) shouldBe now - 1.hours
            dao.findRequestTime(id, isDownload = false, since = day, position = 1, setOf(RequestPurpose.PLANNED)).shouldBeNull()
            dao.findRequestTime(id, isDownload = false, since = day, position = 2) shouldBe now - 2.hours
            dao.deleteRequests(before = now - 24.hours)
            dao.countRequests(id, isDownload = false, since = now - 25.hours) shouldBe 2
        }

        test("releases with thanks are remembered for their site until they are old") {
            val dao = ReleaseProviderDao(db)
            val other = ReleaseProviderId("other")
            dao.addThanks(id, "1", now - 2.hours)
            dao.addThanks(id, "2", now - 2.hours)
            dao.addThanks(id, "2", now)
            dao.hasThanked(id, "1") shouldBe true
            dao.hasThanked(id, "3") shouldBe false
            dao.hasThanked(other, "1") shouldBe false
            dao.deleteThanks(before = now - 1.hours)
            dao.hasThanked(id, "1") shouldBe false
            dao.hasThanked(id, "2") shouldBe true
        }

        test("removing an account removes all that was found with it, and titles without another release are searched again") {
            val dao = ReleaseProviderDao(db)
            val other = ReleaseProviderId("other")
            val account = ReleaseProviderRow(
                id = id,
                isEnabled = true,
                priority = 10,
                minimumSeeders = 1,
                needsBothGoals = false,
                packNeedsBothGoals = false,
                multiLanguages = "[]",
                routeId = "site",
            )
            for (row in listOf(account, account.copy(id = other))) {
                dao.save(row)
                dao.saveStatus(ReleaseProviderStatusRow(providerId = row.id, failureLevel = 0))
                dao.addRequest(row.id, isDownload = false, now)
                dao.addThanks(row.id, "1", now)
                ReleaseFeedDao(db).save(ReleaseFeedRow(row.id, SearchCategory.MOVIES, listOf("1"), now))
            }

            val library = TestLibrary(db)
            val items = WantedItemDao(db)
            val searches = ReleaseSearchDao(db)

            suspend fun store(
                name: String,
                chosenBy: ChosenBy,
                sites: List<ReleaseProviderId>,
            ): WantedKey {
                library.addMovie(name)
                val movie = MetadataId(name)
                val version = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)).copy(id = WantedVersionId("$name-version"))
                WantedTitleDao(db).add(createWantedTitle(movie), version)
                val item = createWantedItem(version)
                items.save(listOf(item))
                val search = createReleaseSearch(ReleaseSearchId(name), version)
                    .copy(purpose = StoredSearchPurpose.SUGGESTED, chosenBy = chosenBy, foundAt = now - 1.hours)
                val results = sites.mapIndexed { index, site -> createReleaseSearchResult(search.id, index + 1).copy(providerId = site) }
                StoredReleaseDao(db).save(listOf(item.key), search, results)
                return item.key
            }
            val planned = store("planned", ChosenBy.SERVER, listOf(id))
            val asked = store("asked", ChosenBy.SEARCH_NOW, listOf(id))
            val both = store("both", ChosenBy.SERVER, listOf(id, other))
            store("unchanged", ChosenBy.SERVER, listOf(other))

            val present = dao.find(id).shouldNotBeNull()
            dao.update(present.copy(priority = 3)) shouldBe true
            dao.delete(id, now).map { it.value }.toSet() shouldBe setOf("planned", "asked", "both")

            // Whoever has changed it meanwhile doesn't bring it back.
            dao.update(present) shouldBe false
            dao.findAll().map { it.id } shouldBe listOf(other)
            dao.findStatuses().map { it.providerId } shouldBe listOf(other)
            dao.countRequests(id, isDownload = false, since = now - 1.hours) shouldBe 0
            dao.countRequests(other, isDownload = false, since = now - 1.hours) shouldBe 1
            dao.hasThanked(id, "1") shouldBe false
            dao.hasThanked(other, "1") shouldBe true
            ReleaseFeedDao(db).findAll().map { it.providerId } shouldBe listOf(other)
            searches.find(ReleaseSearchId("planned")).shouldBeNull()
            items.find(planned.versionId, planned.metadataId).shouldNotBeNull().run {
                storedSearchId.shouldBeNull()
                nextSearchAt shouldBe now
            }
            // What somebody has asked for is still asked for.
            items.find(asked.versionId, asked.metadataId)?.searchRequestedAt shouldBe now - 1.hours
            items.find(both.versionId, both.metadataId)?.storedSearchId shouldBe ReleaseSearchId("both")
            searches.findResults(ReleaseSearchId("both")).map { it.providerId } shouldBe listOf(other)
            searches.findResults(ReleaseSearchId("unchanged")).size shouldBe 1
        }
    })
