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
package anystream.acquisition.automation

import anystream.acquisition.FileChoiceException
import anystream.acquisition.provider.ReleaseFile
import anystream.db.ImportSourceDao
import anystream.db.ReleaseProviderDao
import anystream.db.bindTestDatabase
import anystream.db.createImportSource
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.ChosenBy
import anystream.models.ReleaseProviderId
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** One every 15 minutes, and one more as they aren't read at the full quarter of an hour. */
private const val FEEDS_PER_DAY = 98

/** Weeks and months of the server, in which nobody does anything. */
class AutomationSimulationTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun fixture(mode: AutomationMode = AutomationMode.ON) = AutomationFixture(db).setUp(mode)

        test("a movie is downloaded soon after its release, and not before its date") {
            fixture().run {
                checkInterval = 6.hours
                val site = addSite()
                site.publishOthers(count = 2_000, every = 30.minutes)
                val movie = addMovie(availableAt = START_OF_DAY + 21.days)
                val availableAt = item(movie).availableAt.shouldNotBeNull()
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-FAKE", 1, availableAt - 5.days)
                advanceTo(availableAt - 1.hours)
                findDownloads().shouldBeEmpty()
                item(movie).earlyReleaseAt.shouldNotBeNull()
                site.findRequests(SiteRequestKind.SEARCH).shouldBeEmpty()

                site.remove("Quiet.River.2026.1080p.WEB-DL.x264-FAKE")
                site.publish(RIVER_1080, 2, availableAt + 5.hours)
                onDownload = { importMovie(it) }
                advanceTo(availableAt + 21.days)
                val download = findDownloads().single()
                download.releaseTitle shouldBe RIVER_1080
                download.startedBy shouldBe AcquisitionStart.FEED
                download.chosenBy shouldBe ChosenBy.SERVER
                download.userId.shouldBeNull()
                download.createdAt - (availableAt + 5.hours) shouldBeLessThanOrEqualTo 15.minutes
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
                site.findRequests(SiteRequestKind.LATEST).findMost(1.days) shouldBeInRange 95..FEEDS_PER_DAY
            }
        }

        test("without the newest releases of a site, a movie is found by the next planned search") {
            fixture().run {
                val site = addSite(hasLatest = false)
                val movie = addMovie(availableAt = START_OF_DAY + 21.days)
                val availableAt = item(movie).availableAt.shouldNotBeNull()
                site.publish(RIVER_1080, 1, availableAt + 5.hours)
                onDownload = { importMovie(it) }
                advanceTo(availableAt + 21.days)
                val download = findDownloads().single()
                download.createdAt shouldBe availableAt + 6.hours
                download.startedBy shouldBe AcquisitionStart.PLANNED_SEARCH
                site.findRequests(SiteRequestKind.SEARCH).distinct() shouldBe listOf(availableAt, availableAt + 6.hours)
                site.findRequests(SiteRequestKind.LATEST).shouldBeEmpty()
            }
        }

        test("nothing is searched at a date that has moved or isn't there anymore") {
            fixture().run {
                val site = addSite(hasLatest = false)
                addMovie(availableAt = START_OF_DAY + 10.days)
                advance(5.days)
                setDate(RIVER, START_OF_DAY + 20.days)
                advance(10.days)
                setDate(RIVER, START_OF_DAY + 40.days)
                advance(15.days)
                setDate(RIVER, null)
                advance(30.days)
                site.requests.shouldBeEmpty()
            }
        }

        test("a new movie that never appears is searched less and less often") {
            fixture().run {
                val site = addSite(hasLatest = false)
                val movie = addMovie(availableAt = START_OF_DAY + 1.days)
                val availableAt = item(movie).availableAt.shouldNotBeNull()
                advanceTo(availableAt + 90.days)
                site.findRequests(SiteRequestKind.SEARCH).distinct().map { it - availableAt } shouldBe
                    listOf(0.hours, 6.hours, 1.days, 3.days, 7.days, 14.days, 44.days, 74.days)
                findDownloads().shouldBeEmpty()
            }
        }

        test("many old movies are searched slowly, and a new one goes before them") {
            fixture().run {
                checkInterval = 1.days
                val site = addSite(hasLatest = false)
                val old = List(500) { addMovie("old$it", "Old Movie $it", availableAt = START_OF_DAY - 400.days) }
                advance(90.minutes)
                val movie = addMovie("new", "New Movie", availableAt = START_OF_DAY)
                val addedAt = now
                advance(60.days)
                val searches = site.requests.filter { it.kind == SiteRequestKind.SEARCH }
                searches.map { it.at }.findMost(1.hours) shouldBeLessThanOrEqualTo 60
                val firstOfNew = searches.first { "new movie" in it.text }.at
                firstOfNew - addedAt shouldBeLessThanOrEqualTo 1.hours
                searches.count { it.at > firstOfNew && "old movie" in it.text } shouldBeInRange 1_000..2_000
                for (version in listOf(old.first(), old.last())) {
                    val name = "old movie ${version.metadataId.value.removePrefix("old")} "
                    // Each search asks in several ways.
                    val times = searches.filter { "${it.text} ".startsWith(name) }.map { it.at }.fold(emptyList<Instant>()) { found, at ->
                        if (found.isEmpty() || at - found.last() > 1.days) found + at else found
                    }
                    times.size shouldBe 3
                }
                item(movie).lastSearchAt.shouldNotBeNull()
            }
        }

        test("movies that were missing before are only downloaded when somebody wants that, and slowly") {
            fixture(AutomationMode.SUGGEST).run {
                checkInterval = 1.days
                val site = addSite()
                val movies = List(300) { number ->
                    val title = "Old Movie $number"
                    site.publish("${title.replace(' ', '.')}.2025.1080p.WEB-DL.x264-GROUP", number + 1, START_OF_DAY - 200.days)
                    addMovie("old$number", title, availableAt = START_OF_DAY - 400.days)
                }
                automation.setMode(AutomationMode.ON, includesMissing = false)
                advance(5.days)
                findDownloads().shouldBeEmpty()
                site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                item(movies.first()).suggestsBecause shouldBe SuggestReason.EXISTING

                automation.setMode(AutomationMode.OFF, includesMissing = false)
                automation.setMode(AutomationMode.ON, includesMissing = true)
                advance(1.days)
                // None of them is ever done, so there is no place for more.
                findDownloads().size shouldBe 5
                findDownloads().map { it.createdAt }.findMost(1.hours) shouldBe 2

                onDownload = { importMovie(it) }
                advance(2.days)
                val downloads = findDownloads()
                downloads.map { it.createdAt }.findMost(1.hours) shouldBe 2
                downloads.map { it.metadataId }.distinct().size shouldBe downloads.size
                downloads.size shouldBeInRange 60..110
                site.findRequests(SiteRequestKind.OPEN).size shouldBe downloads.size
                site.findRequests(SiteRequestKind.SEARCH).findMost(1.hours) shouldBeLessThanOrEqualTo 60
                site.findRequests(SiteRequestKind.LATEST).findMost(1.days) shouldBeLessThanOrEqualTo FEEDS_PER_DAY
            }
        }

        test("a file is only replaced by a better one, or by a correction soon after") {
            fixture().run {
                checkInterval = 6.hours
                val site = addSite()
                addMovie()
                val proper = "Quiet.River.2026.PROPER.1080p.WEB-DL.x264-GROUP"
                site.publish(RIVER_720, 1, now + 1.hours)
                site.publish(RIVER_1080, 2, now + 2.days)
                site.publish(proper, 3, now + 12.days)
                site.publish("Quiet.River.2026.REPACK2.1080p.WEB-DL.x264-GROUP", 4, now + 32.days)
                onDownload = { importMovie(it) }
                advance(60.days)
                findDownloaded() shouldBe listOf(RIVER_720, RIVER_1080, proper)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 3
                site.findRequests(SiteRequestKind.SEARCH).size shouldBe 1
                site.findRequests(SiteRequestKind.LATEST).findMost(1.days) shouldBeLessThanOrEqualTo FEEDS_PER_DAY
            }
        }

        test("a movie whose releases are all bad is only suggested in the end") {
            fixture().run {
                val site = addSite()
                val movie = addMovie()
                repeat(16) { site.publish("Quiet.River.2026.1080p.WEB-DL.x264-GROUP$it", it + 1) }
                onDownload = { fail(it, AcquisitionReason.WRONG_QUALITY) }
                advance(20.hours)
                findDownloads().size shouldBe 5
                advance(20.days)
                findDownloads().size shouldBe 10
                item(movie).suggestsBecause shouldBe SuggestReason.TOO_MANY_ATTEMPTS
                stateDao.find().stoppedAt.shouldBeNull()
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 10
                // After 0 and 6 hours, 1, 3, 7 and 14 days.
                site.findRequests(SiteRequestKind.SEARCH).size shouldBe 6
                site.findRequests(SiteRequestKind.LATEST).findMost(1.days) shouldBeLessThanOrEqualTo FEEDS_PER_DAY
            }
        }

        test("after a month without the server, every movie is searched once") {
            fixture().run {
                checkInterval = 1.days
                val site = addSite(hasLatest = false)
                repeat(20) { addMovie("new$it", "New Movie $it", availableAt = START_OF_DAY) }
                advance(2.days)
                val before = site.requests.size
                clock.advance(30.days)
                restart()
                advance(1.days)
                val searches = site.requests.drop(before)
                before shouldBe 60
                searches.size shouldBe 20
                searches.map { it.text }.distinct().size shouldBe searches.size
                searches.map { it.text.substringBefore(" 2026") }.distinct().size shouldBe 20
            }
        }

        test("the limit of a site leaves enough for people") {
            fixture().run {
                checkInterval = 1.days
                val site = addSite(limit = 100)
                site.publishOthers(count = 3_000, every = 5.minutes)
                repeat(300) { addMovie("old$it", "Old Movie $it", availableAt = START_OF_DAY - 400.days) }
                advance(10.days)
                val latest = site.findRequests(SiteRequestKind.LATEST)
                latest.shouldNotBeEmpty()
                latest.findMost(1.days) shouldBeLessThanOrEqualTo 40
                site.requests.map { it.at }.findMost(1.days) shouldBeInRange 60..70
            }
        }

        test("after an update, no site is asked as long as nobody monitors a movie") {
            fixture(AutomationMode.SUGGEST).run {
                val site = addSite()
                addMovie { it.copy(isMonitored = false, monitoredAt = null) }
                advance(7.days)
                site.requests.shouldBeEmpty()
                ReleaseProviderDao(db).countRequests(ReleaseProviderId("site"), isDownload = false, since = START_OF_DAY) shouldBe 0
            }
        }

        test("one of several files is only downloaded when no other one fits") {
            fixture().run {
                val site = addSite()
                site.files[RIVER_1080] = listOf(
                    ReleaseFile("1", RIVER_1080.replace("WEB-DL", "CAM")),
                    ReleaseFile("2", RIVER_1080),
                    ReleaseFile("3", "Other.Movie.2020.1080p.WEB-DL.x264-GROUP"),
                )
                addMovie()
                site.publish(RIVER_1080, 1, now + 1.days)
                advance(2.days)
                site.chosenFiles.toList() shouldBe listOf("2")
                findDownloads().single().releaseTitle shouldBe RIVER_1080
            }
        }

        test("the server leaves files that are alike to a person") {
            fixture().run {
                val site = addSite()
                site.files[RIVER_1080] = listOf(ReleaseFile("1", RIVER_1080), ReleaseFile("2", RIVER_1080))
                val movie = addMovie()
                site.publish(RIVER_1080, 1, now + 1.days)
                advance(2.days)
                findDownloads().shouldBeEmpty()
                val stored = findStored(movie).shouldNotBeNull()
                stored.purpose shouldBe StoredSearchPurpose.SUGGESTED
                val options = shouldThrow<FileChoiceException> { downloads.accept(stored.id, tracking.everybody) }.choice.files
                options.map { it.id } shouldBe listOf("site:1", "site:2")
                downloads.accept(stored.id, tracking.everybody, fileId = "site:2")
                site.chosenFiles.toList() shouldBe listOf("2")
                findDownloads().single().releaseTitle shouldBe RIVER_1080
            }
        }

        test("movies of another program are neither searched nor downloaded") {
            fixture().run {
                checkInterval = 1.days
                val source = createImportSource()
                ImportSourceDao(db).save(source)
                val site = addSite()
                val movies = List(300) { number ->
                    val title = "Managed Movie $number"
                    site.publish("${title.replace(' ', '.')}.2026.1080p.WEB-DL.x264-GROUP", number + 1, now + 1.hours)
                    addMovie("managed$number", title) { it.copy(managedBy = source.id) }
                }
                advance(3.days)
                restart()
                advance(3.days)
                findDownloads().shouldBeEmpty()
                site.findRequests(SiteRequestKind.SEARCH).shouldBeEmpty()
                site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                site.findRequests(SiteRequestKind.LATEST).findMost(1.days) shouldBeLessThanOrEqualTo FEEDS_PER_DAY
                movies.take(3).forEach { findStored(it)?.purpose shouldBe StoredSearchPurpose.SUGGESTED }
            }
        }

        test("a suggestion disappears when another program has added the file") {
            fixture(AutomationMode.SUGGEST).run {
                val source = createImportSource()
                ImportSourceDao(db).save(source)
                val site = addSite()
                val movie = addMovie { it.copy(managedBy = source.id) }
                site.publish(RIVER_1080, 1, now + 1.days)
                advance(10.days)
                findStoredTitles(movie) shouldBe listOf(RIVER_1080)
                addForeignFile(movie, RIVER_1080)
                advance(4.days)
                findStored(movie).shouldBeNull()
                item(movie).fileState shouldBe WantedFileState.COMPLETE
                findDownloads().shouldBeEmpty()
                site.requests.all { it.kind == SiteRequestKind.LATEST } shouldBe true
                site.findRequests(SiteRequestKind.LATEST).findMost(1.days) shouldBeLessThanOrEqualTo FEEDS_PER_DAY
            }
        }

        test("failures that no release is to blame for stop everything until somebody continues") {
            fixture().run {
                val site = addSite()
                repeat(12) { number ->
                    site.publish("New.Movie.$number.2026.1080p.WEB-DL.x264-GROUP", number + 1)
                    addMovie("new$number", "New Movie $number")
                }
                onDownload = { fail(it, AcquisitionReason.CLIENT_ERROR) }
                work()
                stateDao.find().stoppedAt.shouldNotBeNull()
                val count = findDownloads().size
                advance(2.days)
                findDownloads().size shouldBe count
                val requests = site.requests.size
                advance(2.days)
                site.requests.size shouldBe requests

                onDownload = {}
                clock.advance(1.minutes)
                automation.resume()
                advance(1.hours)
                findDownloads().count { it.state != AcquisitionState.FAILED } shouldBe 5
                site.findRequests(SiteRequestKind.OPEN).size shouldBe findDownloads().size
            }
        }
    })
