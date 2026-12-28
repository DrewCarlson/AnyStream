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
import anystream.acquisition.automation.SiteRequestKind
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.tracking.Requester
import anystream.db.ImportSourceDao
import anystream.db.bindTestDatabase
import anystream.db.createImportSource
import anystream.models.AutomationMode
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.RefusalReason
import anystream.models.SuggestReason
import anystream.models.WantedFileState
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
                planner.searchNow(wanted.map { it.key() }, tracking.everybody, ignoresDate = false).leftOut.shouldBeEmpty()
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
                runAll()
                item(version).lastSearchAt.shouldBeNull()
                item(version).lastResult?.isUnanswered shouldBe true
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
                planner.searchNow(listOf(version.key()), tracking.everybody, ignoresDate = false).leftOut.shouldBeEmpty()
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
                val leftOut = planner.searchNow(keys, tracking.everybody, ignoresDate = false).leftOut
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
                planner.searchNow(movies.map { it.key() }, tracking.everybody, ignoresDate = false)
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
                planner.searchNow(movies.map { it.key() }, tracking.everybody, ignoresDate = false).leftOut shouldHaveSize 2
                movies.forEach { item(it).fileState shouldBe WantedFileState.GONE }
                val first = movies.first()
                planner.searchNow(listOf(first.key()), tracking.everybody, ignoresDate = false).leftOut.shouldBeEmpty()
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
                shouldThrow<AcquisitionException> { planner.searchNow(listOf(version.key()), limited, ignoresDate = true) }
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
    })
