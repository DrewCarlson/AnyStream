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
package anystream.acquisition.search

import anystream.acquisition.AcquisitionException
import anystream.acquisition.automation.AutomationFixture
import anystream.acquisition.automation.RIVER
import anystream.acquisition.automation.RIVER_1080
import anystream.acquisition.automation.START_OF_DAY
import anystream.acquisition.automation.ShowSimulation
import anystream.acquisition.automation.SiteRequestKind
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.tracking.Requester
import anystream.db.ImportSourceDao
import anystream.db.bindTestDatabase
import anystream.db.createEpisodeItem
import anystream.db.createImportSource
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.models.AutomationMode
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.RefusalReason
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedSearchResult
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.WantedKey
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SearchPlannerTest :
    FunSpec({
        val db by bindTestDatabase()

        fun WantedVersionRow.key() = WantedKey(id, metadataId)

        suspend fun AutomationFixture.runAll() {
            while (planner.run()) Unit
        }

        test("what a person wants goes before new movies, and those before old ones and better files") {
            AutomationFixture(db).setUp().run {
                val site = addSite(hasLatest = false)
                addMovie("old", "Old Movie", availableAt = START_OF_DAY - 100.days)
                addMovie("new", "New Movie")
                val wanted = List(2) { addMovie("wanted$it", "Wanted Movie $it", availableAt = START_OF_DAY - 200.days) }
                planner.searchNow(wanted.map { it.key() }, tracking.everybody, ignoresDate = false, isNamed = false).leftOut.shouldBeEmpty()
                runAll()
                site.requests.map { it.text.split(' ').first() }.distinct() shouldBe listOf("wanted", "new", "old")
            }
        }

        test("an old movie isn't searched as long as it couldn't be downloaded, but a new one is") {
            AutomationFixture(db).setUp().run {
                val site = addSite(hasLatest = false)
                repeat(4) {
                    addMovie("old$it", "Old Movie $it", availableAt = START_OF_DAY - 100.days)
                    site.publish("Old.Movie.$it.2026.1080p.WEB-DL.x264-GROUP", it + 1)
                }
                runAll()
                findDownloads() shouldHaveSize 2
                val count = site.requests.size
                addMovie("new", "New Movie")
                runAll()
                site.requests.drop(count).all { it.text.startsWith("new movie") } shouldBe true
                clock.advance(61.minutes)
                runAll()
                findDownloads() shouldHaveSize 4
            }
        }

        test("a search without any answer doesn't count and is tried again") {
            AutomationFixture(db).setUp().run {
                val site = addSite(hasLatest = false)
                val version = addMovie()
                site.publish(RIVER_1080, 1)
                site.problem = ReleaseProviderProblem.UNEXPECTED_ANSWER
                itemDao.update(version.id, version.metadataId) { it.copy(lastResult = WantedSearchResult(isSeason = true)) }
                runAll()
                item(version).lastSearchAt.shouldBeNull()
                item(version).lastResult shouldBe WantedSearchResult(isUnanswered = true, isSeason = true)
                val retryAt = planner.findNextTime().shouldNotBeNull()
                (retryAt > now) shouldBe true
                site.problem = null
                clock.advance(retryAt - now)
                runAll()
                findDownloaded() shouldBe listOf(RIVER_1080)
                item(version).lastSearchAt shouldBe now
                item(version).lastResult?.isUnanswered shouldBe false
            }
        }

        test("nothing is searched without a client, without sites or while everything is stopped") {
            AutomationFixture(db).setUp().run {
                addMovie()
                planner.run() shouldBe false
                val site = addSite(hasLatest = false)
                automation.pause(null, null)
                planner.run() shouldBe false
                automation.resume()
                clockCheck.report("site.test", now + 730.days)
                planner.run() shouldBe false
                site.requests.shouldBeEmpty()
                clockCheck.report("site.test", now)
                planner.run() shouldBe true
            }
        }

        test("a person can search while nothing starts by itself, and gets the download") {
            AutomationFixture(db).setUp(AutomationMode.OFF).run {
                val site = addSite(hasLatest = false)
                val version = addMovie()
                site.publish(RIVER_1080, 1)
                planner.searchNow(listOf(version.key()), tracking.everybody, ignoresDate = false, isNamed = true).leftOut.shouldBeEmpty()
                eventually(10.seconds) { item(version).searchRequestedAt.shouldBeNull() }
                val download = findDownloads().single()
                download.releaseTitle shouldBe RIVER_1080
                download.chosenBy shouldBe ChosenBy.SEARCH_NOW
            }
        }

        test("those that can't be searched are left out with the reason") {
            AutomationFixture(db).setUp(AutomationMode.OFF).run {
                val source = createImportSource()
                ImportSourceDao(db).save(source)
                val site = addSite(hasLatest = false)
                val later = addMovie("later", "Later Movie", availableAt = START_OF_DAY + 10.days)
                val undated = addMovie("undated", "Undated Movie", availableAt = null)
                val managed = addMovie("managed", "Managed Movie") { it.copy(managedBy = source.id) }
                val gone = addMovie("gone", "Gone Movie")
                itemDao.update(gone.id, gone.metadataId) { it.copy(fileState = WantedFileState.GONE) }
                val kept = addMovie("kept", "Kept Movie")
                itemDao.update(kept.id, kept.metadataId) { it.copy(keepsFile = true) }
                val fine = addMovie()

                val keys = listOf(later, undated, managed, gone, kept, fine).map { it.key() }
                val leftOut = planner.searchNow(keys, tracking.everybody, ignoresDate = false, isNamed = false).leftOut
                leftOut.associate { it.item.metadataId.value to it.reason } shouldBe mapOf(
                    "later" to RefusalReason.NOT_AVAILABLE_YET,
                    "undated" to RefusalReason.NOT_AVAILABLE_YET,
                    "managed" to RefusalReason.MANAGED_ELSEWHERE,
                    "gone" to RefusalReason.FILE_GONE,
                    "kept" to RefusalReason.FILE_KEPT,
                )
                leftOut.first().availableAt shouldBe item(later).availableAt
                runAll()
                site.requests.all { it.text.startsWith("quiet river") } shouldBe true
            }
        }

        test("a person's search forgets what has gone wrong before") {
            AutomationFixture(db).setUp(AutomationMode.OFF).run {
                addSite(hasLatest = false)
                val movies = List(2) { addMovie("movie$it", "Some Movie $it") }
                movies.forEach { movie ->
                    itemDao.update(movie.id, movie.metadataId) { it.copy(suggestsBecause = SuggestReason.TOO_MANY_ATTEMPTS) }
                }
                planner.searchNow(movies.map { it.key() }, tracking.everybody, ignoresDate = false, isNamed = false)
                movies.forEach { movie ->
                    item(movie).suggestsBecause.shouldBeNull()
                    item(movie).attemptsResetAt shouldBe now
                }
            }
        }

        test("only a search for a single movie brings back a deleted file, or replaces one that a person has chosen") {
            AutomationFixture(db).setUp(AutomationMode.OFF).run {
                addSite(hasLatest = false)
                val movies = List(2) { addMovie("movie$it", "Some Movie $it") }
                movies.forEach { movie ->
                    itemDao.update(movie.id, movie.metadataId) { it.copy(fileState = WantedFileState.GONE, keepsFile = true) }
                }
                planner.searchNow(movies.map { it.key() }, tracking.everybody, ignoresDate = false, isNamed = false).leftOut shouldHaveSize
                    2
                movies.forEach { item(it).fileState shouldBe WantedFileState.GONE }
                val first = movies.first()
                planner.searchNow(listOf(first.key()), tracking.everybody, ignoresDate = false, isNamed = true).leftOut.shouldBeEmpty()
                eventually(10.seconds) { item(first).searchRequestedAt.shouldBeNull() }
                item(first).fileState shouldBe WantedFileState.NONE
                item(first).keepsFile shouldBe false
                item(first).releasesResetAt.shouldBeNull()
                item(movies.last()).fileState shouldBe WantedFileState.GONE
            }
        }

        test("nobody can search a movie that they can't see") {
            AutomationFixture(db).setUp().run {
                val site = addSite(hasLatest = false)
                val version = addMovie(availableAt = START_OF_DAY + 10.days)
                val limited = Requester(userId = null, access = ContentAccess(libraryIds = emptySet()))
                shouldThrow<AcquisitionException> { planner.searchNow(listOf(version.key()), limited, ignoresDate = true, isNamed = true) }
                    .problem shouldBe AcquisitionProblem.TITLE_NOT_FOUND
                item(version).searchRequestedAt.shouldBeNull()
                site.requests.shouldBeEmpty()
            }
        }

        test("nothing is downloaded twice when the server stops before a search is stored") {
            AutomationFixture(db).setUp().run {
                val site = addSite(hasLatest = false)
                val version = addMovie()
                site.publish(RIVER_1080, 1)
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-OTHER", 2)
                runAll()
                itemDao.update(version.id, version.metadataId) { it.copy(lastSearchAt = null, nextSearchAt = now) }
                restart()
                runAll()
                advance(2.days)
                findDownloads() shouldHaveSize 1
                site.findRequests(SiteRequestKind.OPEN) shouldHaveSize 1
            }
        }

        test("nothing starts while the clock is two years ahead, nor after it was corrected") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie(availableAt = START_OF_DAY + 100.days)
                site.publish(RIVER_1080, 1)
                clock.advance(730.days)
                clockCheck.report("site.test", now - 730.days)
                repeat(3) {
                    work()
                    clock.advance(1.days)
                }
                site.requests.shouldBeEmpty()
                clock.advance((-733).days)
                setDate(RIVER, START_OF_DAY + 100.days)
                advance(5.days)
                item(version).lastSearchAt.shouldBeNull()
                site.findRequests(SiteRequestKind.SEARCH).shouldBeEmpty()
                findDownloads().shouldBeEmpty()
            }
        }

        test("an episode that nobody monitors is neither searched nor suggested") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                tracking.addShow(episodes = 1, title = "Quiet Show")
                val show = MetadataId("show")
                val version = createWantedVersion(show, tracking.library.libraryId(MediaKind.TV)).copy(createdAt = now, monitoredAt = now)
                tracking.wantedDao.add(createWantedTitle(show).copy(rule = MonitoringRule.NONE), version)
                val episode = createEpisodeItem(version, MetadataId("show-s1e1"))
                    .copy(availableAt = now, nextSearchAt = now, isMonitored = false)
                itemDao.save(listOf(episode))
                site.publish("Quiet.Show.S01E01.1080p.WEB-DL.x264-GROUP", 1, category = ReleaseCategory.SHOWS)
                site.publish("Quiet.Show.S01.1080p.WEB-DL.x264-GROUP", 2, category = ReleaseCategory.SHOWS)
                advance(1.days)
                findDownloads().shouldBeEmpty()
                storedDao.findAll().shouldBeEmpty()
            }
        }

        test("a season that is over is searched at once, and its episodes one by one after nothing was found") {
            ShowSimulation(db).setUp().run {
                val site = addSite(hasLatest = false)
                val aired = List(5) { START_OF_DAY - (100 - 7 * it).days }
                val version = addShow("show", "Quiet Show", mapOf(1 to aired), includesMissing = true)
                base.work()
                val texts = site.requests.map { it.text }
                texts.count { it == "quiet show s01" } shouldBe 1
                texts.none { "e0" in it } shouldBe true
                items(version).values.all { it.lastResult?.isSeason == true } shouldBe true
                items(version).values.map { it.lastSearchAt }.distinct() shouldHaveSize 1
                base.advance(3.hours)
                site.requests
                    .map { it.text }
                    .filter { "e0" in it }
                    .distinct() shouldHaveSize 5
                items(version).values.none { it.lastResult?.isSeason == true } shouldBe true
            }
        }

        test("a person can search one deleted episode, but a season leaves it alone") {
            ShowSimulation(db).setUp().run {
                hasRequests = true
                val site = addSite(hasLatest = false)
                val version = addShow("show", "Quiet Show", mapOf(1 to List(2) { START_OF_DAY - 100.days }))
                repeat(2) { site.publishShow(version, "S01E0${it + 1}") }
                val deleted = WantedKey(version.id, MetadataId("show-s1e1"))
                val other = WantedKey(version.id, MetadataId("show-s1e2"))
                base.itemDao.update(version.id, deleted.metadataId) { it.copy(fileState = WantedFileState.GONE) }
                val everybody = base.tracking.everybody
                val answer = base.planner.searchNow(listOf(deleted, other), everybody, ignoresDate = false, isNamed = false)
                answer.leftOut.map { it.item to it.reason } shouldBe listOf(deleted to RefusalReason.FILE_GONE)
                base.work()
                findDownloaded(version) shouldBe listOf("s1e2")
                base.planner
                    .searchNow(listOf(deleted), everybody, ignoresDate = false, isNamed = true)
                    .leftOut
                    .shouldBeEmpty()
                eventually(5.seconds) { findDownloaded(version) shouldBe listOf("s1e1", "s1e2") }
            }
        }

        test("a search for several episodes leaves out the one whose file can be another episode by now") {
            ShowSimulation(db).setUp(AutomationMode.OFF).run {
                addSite(hasLatest = false)
                val version = addShow("show", "Quiet Show", mapOf(1 to List(3) { START_OF_DAY - 100.days }))
                val (file, missing, other) = List(3) { WantedKey(version.id, MetadataId("show-s1e${it + 1}")) }
                for (key in listOf(file, missing)) {
                    base.itemDao.update(version.id, key.metadataId) { it.copy(suggestsBecause = SuggestReason.RENUMBERED) }
                }
                base.itemDao.update(version.id, file.metadataId) { it.copy(fileState = WantedFileState.BELOW_TARGET) }
                val everybody = base.tracking.everybody
                val answer = base.planner.searchNow(listOf(file, missing, other), everybody, ignoresDate = false, isNamed = false)
                answer.leftOut.map { it.item to it.reason } shouldBe listOf(file to RefusalReason.EPISODE_RENUMBERED)
                items(version).getValue("s1e1").suggestsBecause shouldBe SuggestReason.RENUMBERED
            }
        }

        test("the shows take turns") {
            ShowSimulation(db).setUp().run {
                val site = addSite(hasLatest = false)
                repeat(3) { index ->
                    // Each of them still airs, so that their episodes are searched one by one.
                    val dates = List(4) { START_OF_DAY - 3.days } + (START_OF_DAY + 7.days)
                    addShow("show$index", "Show Number $index", mapOf(1 to dates), includesMissing = true)
                }

                // New episodes are searched some hours after a show was turned on, when the feeds had their chance.
                base.clock.advance(7.hours)

                fun findSearched() =
                    site.requests
                        .map { it.text }
                        .filter { "s01e0" in it }
                        .map { it.substringBefore(" s01") }
                while (findSearched().size < 3) base.planner.run() shouldBe true
                findSearched().take(3).distinct() shouldHaveSize 3
            }
        }
    })
