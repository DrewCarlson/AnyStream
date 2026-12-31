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

import anystream.acquisition.automation.AutomationFixture
import anystream.acquisition.automation.RIVER_1080
import anystream.acquisition.automation.START_OF_DAY
import anystream.acquisition.automation.ShowSimulation
import anystream.acquisition.automation.SiteRequestKind
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.db.TitleSearchDao
import anystream.db.bindTestDatabase
import anystream.models.AutomationMode
import anystream.models.ReleaseNumbering
import anystream.models.ReleaseProviderId
import anystream.models.SearchCategory
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class ReleaseFeedsTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun AutomationFixture.findKnown(id: String = "site"): List<String> =
            feedDao
                .findAll()
                .filter { it.providerId == ReleaseProviderId(id) && it.category == SearchCategory.MOVIES }
                .flatMap { it.knownIds }

        test("nothing is read as long as nobody waits for a movie, or nothing may start") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                site.publish("Other.Movie.2024.1080p.WEB-DL.x264-GROUP", 1)
                feeds.findWait().shouldBeNull()
                feeds.run()
                addMovie()
                feeds.findWait() shouldBe Duration.ZERO
                for (mode in listOf(AutomationMode.OFF, AutomationMode.ON)) {
                    automation.setMode(mode, includesMissing = false)
                    if (mode == AutomationMode.ON) automation.pause(null, null)
                    feeds.findWait().shouldBeNull()
                    feeds.run()
                }
                site.requests.shouldBeEmpty()
                automation.resume()
                feeds.run()
                site.requests shouldHaveSize 1
            }
        }

        test("every site is read once in a quarter of an hour, also without an answer") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovie()
                feeds.run()
                feeds.run()
                site.requests shouldHaveSize 1
                val wait = feeds.findWait().shouldNotBeNull()
                (wait > Duration.ZERO && wait <= 15.minutes) shouldBe true
                clock.advance(wait)
                feeds.run()
                site.requests shouldHaveSize 2
                feeds.findWait() shouldBe 15.minutes
                feeds.run(all = true)
                site.requests shouldHaveSize 3
            }
        }

        test("groups are only known by their videos") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovie()
                site.publish("Other.Movie.2020.1080p.WEB-DL.x264-FOX", 1) { this.category = ReleaseCategory.MOVIES }
                site.publish("Unknown.Movie.2020.1080p.WEB-DL.x264-OWL", 2)
                site.publish("Artist.Album.2020.1080p.WEB-DL.x264-LYNX", 3) { this.category = ReleaseCategory.MUSIC }
                feeds.run()
                statistics.save()
                listOf("FOX", "OWL", "LYNX").mapNotNull { statistics.find(it)?.name } shouldBe listOf("FOX", "OWL")
            }
        }

        test("only the first page is read at first, then all up to a known release") {
            AutomationFixture(db).setUp().run {
                val site = addSite(pageSize = 2)
                addMovie()
                repeat(6) { site.publish("Other.Movie.$it.2020.1080p.WEB-DL.x264-GROUP", null, now - 1.days + it.minutes) }
                feeds.run()
                site.requests.map { it.text } shouldBe listOf("1")
                repeat(5) { site.publish("New.Movie.$it.2020.1080p.WEB-DL.x264-GROUP", null, now + it.minutes) }
                clock.advance(15.minutes)
                feeds.run()
                site.requests.drop(1).map { it.text } shouldBe listOf("1", "2", "3")
                findKnown() shouldHaveSize 7
            }
        }

        test("releases that can have been missed bring the searches of new movies forward") {
            AutomationFixture(db).setUp().run {
                val site = addSite(pageSize = 1)
                val new = addMovie("new", "New Movie", availableAt = START_OF_DAY - 1.days)
                val old = addMovie("old", "Old Movie", availableAt = START_OF_DAY - 100.days)
                val later = addMovie("later", "Later Movie", availableAt = START_OF_DAY + 10.days)
                for (version in listOf(new, old)) {
                    itemDao.update(version.id, version.metadataId) { it.copy(lastSearchAt = now, nextSearchAt = now + 6.days) }
                }
                val planned = item(later).nextSearchAt
                site.publish("Other.Movie.2020.1080p.WEB-DL.x264-GROUP", null)
                feeds.run()
                repeat(20) { site.publish("Other.Movie.$it.2020.1080p.WEB-DL.x264-GROUP", null, now + 1.minutes) }
                clock.advance(15.minutes)
                feeds.run()
                site.requests shouldHaveSize 11
                item(new).nextSearchAt shouldBe now + 24.hours
                item(old).nextSearchAt shouldBe now - 15.minutes + 6.days
                item(later).nextSearchAt shouldBe planned
            }
        }

        test("what is behind pages without anything that fits counts as missed") {
            AutomationFixture(db).setUp().run {
                val site = addSite(pageSize = 1)
                val new = addMovie("new", "New Movie", availableAt = START_OF_DAY - 1.days)
                itemDao.update(new.id, new.metadataId) { it.copy(lastSearchAt = now, nextSearchAt = now + 6.days) }
                site.publish("Other.Movie.2020.1080p.WEB-DL.x264-GROUP", null)
                feeds.run()
                repeat(8) { site.publish("Other.Movie.$it.2020.1080p.WEB-DL.x264-GROUP", null, now + 1.minutes) }
                site.isFiltered = { it in 2..5 }
                clock.advance(15.minutes)
                feeds.run()
                site.requests.map { it.text } shouldBe listOf("1", "1", "2", "3", "4")
                item(new).nextSearchAt shouldBe now + 24.hours
            }
        }

        test("an empty answer and an error aren't stored as read") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovie()
                feeds.run()
                findKnown().shouldBeEmpty()
                site.publish(RIVER_1080, 1)
                site.problem = ReleaseProviderProblem.UNEXPECTED_ANSWER
                clock.advance(15.minutes)
                feeds.run()
                findKnown().shouldBeEmpty()
                findDownloads().shouldBeEmpty()
                site.problem = null
                clock.advance(1.days)
                feeds.run()
                findDownloaded() shouldBe listOf(RIVER_1080)
            }
        }

        test("what is found during a pause is new again when it goes on") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovie()
                site.publish(RIVER_1080, 1)
                site.beforeAnswer = { automation.pause(null, null) }
                feeds.run()
                findDownloads().shouldBeEmpty()
                findKnown().shouldBeEmpty()
                site.beforeAnswer = {}
                automation.resume()
                feeds.run(all = true)
                findDownloaded() shouldBe listOf(RIVER_1080)
            }
        }

        test("a release before its movie is only remembered") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie(availableAt = START_OF_DAY + 10.days)
                site.publish(RIVER_1080, 1)
                feeds.run()
                val noticedAt = now
                item(version).earlyReleaseAt shouldBe noticedAt
                findStored(version).shouldBeNull()
                site.publish("Quiet.River.2026.720p.WEB-DL.x264-GROUP", 2)
                clock.advance(1.hours)
                feeds.run()
                item(version).earlyReleaseAt shouldBe noticedAt
                findDownloads().shouldBeEmpty()
            }
        }

        test("a new release without seeders is looked for again an hour later") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                val version = addMovie()
                itemDao.update(version.id, version.metadataId) { it.copy(lastSearchAt = now - 2.days, nextSearchAt = now + 5.days) }
                site.publish(RIVER_1080, 1) { seeders = 0 }
                feeds.run()
                item(version).nextSearchAt shouldBe now + 1.hours
                itemDao.update(version.id, version.metadataId) { it.copy(lastSearchAt = now, nextSearchAt = now + 5.days) }
                site.publish("Quiet.River.2026.1080p.WEB-DL.x264-OTHER", 2) { seeders = 0 }
                clock.advance(15.minutes)
                feeds.run()
                item(version).nextSearchAt shouldBe now - 15.minutes + 5.days
            }
        }

        test("the best release of all sites is taken") {
            AutomationFixture(db).setUp().run {
                val first = addSite("first")
                val second = addSite("second")
                addMovie()
                first.publish("Quiet.River.2026.720p.WEB-DL.x264-GROUP", 1)
                second.publish(RIVER_1080, 2)
                feeds.run()
                findDownloaded() shouldBe listOf(RIVER_1080)
                first.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
            }
        }

        test("the same release isn't downloaded again when the server stops before the site counts as read") {
            AutomationFixture(db).setUp().run {
                val site = addSite()
                addMovie()
                site.publish(RIVER_1080, 1)
                feeds.run()
                db.execute("DELETE FROM release_feed")
                restart()
                feeds.run()
                site.findRequests(SiteRequestKind.LATEST) shouldHaveSize 2
                findDownloaded() shouldBe listOf(RIVER_1080)
            }
        }

        test("what a site has given before it stopped counts, and the rest is searched") {
            AutomationFixture(db).setUp().run {
                val site = addSite(pageSize = 1)
                val movies = List(2) { addMovie("new$it", "New Movie $it") }
                movies.forEach { movie ->
                    itemDao.update(movie.id, movie.metadataId) { it.copy(lastSearchAt = now, nextSearchAt = now + 6.days) }
                }
                site.publish("Other.Movie.2020.1080p.WEB-DL.x264-GROUP", null)
                feeds.run()
                repeat(8) { site.publish("Other.Movie.$it.2020.1080p.WEB-DL.x264-GROUP", null, now + it.minutes) }
                site.beforeAnswer = { request -> site.problem = ReleaseProviderProblem.UNEXPECTED_ANSWER.takeIf { request.text == "3" } }
                val searchedAt = now
                clock.advance(15.minutes)
                feeds.run()
                site.requests.drop(1).map { it.text } shouldBe listOf("1", "2", "3")
                findKnown() shouldHaveSize 3
                // Not earlier than a day after the last search, or a site that never gets to the end would cause one search after another.
                movies.map { item(it).nextSearchAt }.toSet() shouldBe setOf(searchedAt + 24.hours, now + 24.hours)
                clock.advance(15.minutes)
                feeds.run()
                site.requests.drop(4).map { it.text } shouldBe listOf("1")
            }
        }

        test("shows and anime are only read when somebody waits for them, and every category by itself") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                base.addMovie()
                base.feeds.run(all = true)
                site.requests shouldHaveSize 1
                addShow("show", "Quiet Show", mapOf(1 to listOf(START_OF_DAY + 9.days)))
                base.feeds.run(all = true)
                site.requests shouldHaveSize 3
                addShow("anime", "Silver Coast", mapOf(1 to listOf(START_OF_DAY + 9.days))) {
                    it.copy(numbering = ReleaseNumbering.ABSOLUTE)
                }
                base.feeds.run(all = true)
                site.requests shouldHaveSize 6
            }
        }

        test("titles that a search looks for as anime are also read there") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                val version = addShow("show", "Silver Coast", mapOf(1 to listOf(START_OF_DAY + 9.days)), language = "zh")
                base.feeds.run(all = true)
                site.requests shouldHaveSize 2
                TitleSearchDao(db).chooseAnime(version.metadataId, false)
                base.feeds.run(all = true)
                site.requests shouldHaveSize 3
            }
        }

        test("a site with one list for everything is read once") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                site.abilities.hasOneLatestList = true
                base.addMovie()
                addShow("show", "Quiet Show", mapOf(1 to listOf(START_OF_DAY + 9.days)))
                site.publish("Other.Movie.2024.1080p.WEB-DL.x264-GROUP", 1)
                base.feeds.run()
                site.requests shouldHaveSize 1
                base.feedDao
                    .findAll()
                    .map { it.category }
                    .toSet() shouldBe setOf(SearchCategory.MOVIES, SearchCategory.SHOWS)
            }
        }

        test("a release before its episode is only remembered") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                val version = addShow("show", "Quiet Show", mapOf(1 to List(2) { START_OF_DAY + 9.days }))
                site.publishShow(version, "S01E02")
                base.feeds.run()
                items(version).getValue("s1e2").earlyReleaseAt.shouldNotBeNull()
                items(version).getValue("s1e1").earlyReleaseAt.shouldBeNull()
                findDownloads(version).shouldBeEmpty()
            }
        }
    })
