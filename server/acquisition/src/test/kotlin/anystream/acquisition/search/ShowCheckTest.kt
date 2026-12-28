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

import anystream.acquisition.automation.START_OF_DAY
import anystream.acquisition.automation.ShowSimulation
import anystream.acquisition.automation.SiteRequestKind
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.models.Namesake
import anystream.models.WantedVersionRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class ShowCheckTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun ShowSimulation.addShow(year: Int = 2026) =
            addShow("show", "Quiet Show", mapOf(1 to listOf(START_OF_DAY + 9.days)), year = year)

        suspend fun ShowSimulation.find(version: WantedVersionRow) =
            base.tracking.wantedDao
                .find(version.metadataId)
                .shouldNotBeNull()

        suspend fun ShowSimulation.findNamesake(version: WantedVersionRow): Namesake? = find(version).title.namesake

        /** The metadata has changed after the order was loaded. */
        suspend fun ShowSimulation.outdateOrder(version: WantedVersionRow) {
            base.clock.advance(2.days)
            db
                .update(METADATA)
                .set(METADATA.UPDATED_AT, now)
                .where(METADATA.ID.eq(version.metadataId))
                .execute()
            base.clock.advance(1.hours)
        }

        test("a show is only checked once, with one search by its name") {
            ShowSimulation(db).setUp().run {
                val site = addSite(hasLatest = false)
                val version = addShow()
                base.showCheck.isDue(find(version)) shouldBe true
                base.showCheck.isDone(find(version).title) shouldBe false
                base.showCheck.findNext() shouldBe version.metadataId
                base.showCheck.check(version.metadataId) shouldBe true
                site.requests.map { it.text } shouldBe listOf("quiet show")
                findNamesake(version) shouldBe Namesake.NONE
                base.showCheck.isDue(find(version)) shouldBe false
                base.showCheck.isDone(find(version).title) shouldBe true
                base.showCheck.findNext().shouldBeNull()
            }
        }

        val cases = listOf(
            "Quiet.Show.UK.S01E01.1080p.WEB-DL.x264-GROUP" to Namesake.FOUND,
            "Quiet.Show.2010.S01E01.1080p.WEB-DL.x264-GROUP" to Namesake.FOUND,
            "Quiet.Show.2025.S01E01.1080p.WEB-DL.x264-GROUP" to Namesake.NONE,
            "Quiet.Show.S01E01.1080p.WEB-DL.x264-GROUP" to Namesake.NONE,
        )
        for ((release, expected) in cases) {
            test("another show with the name because of $release: $expected") {
                ShowSimulation(db).setUp().run {
                    val site = addSite(hasLatest = false)
                    val version = addShow()
                    site.publishShow(release)
                    base.showCheck.check(version.metadataId) shouldBe true
                    findNamesake(version) shouldBe expected
                }
            }
        }

        test("without an answer it's tried again an hour later") {
            ShowSimulation(db).setUp().run {
                addSite(hasLatest = false)
                val version = addShow()
                base.orders.isAvailable = false
                base.showCheck.check(version.metadataId) shouldBe false
                base.showCheck.isDue(find(version)) shouldBe false
                base.clock.advance(1.hours)
                base.showCheck.isDue(find(version)) shouldBe true
                base.orders.isAvailable = true
                base.showCheck.check(version.metadataId) shouldBe true
                base.orders.requests shouldHaveSize 2
            }
        }

        test("without a new order, the one from before isn't asked for again at once") {
            ShowSimulation(db).setUp().run {
                addSite(hasLatest = false)
                val version = addShow()
                base.showCheck.check(version.metadataId) shouldBe true
                outdateOrder(version)
                base.orders.isAvailable = false
                base.showCheck.isDue(find(version)) shouldBe true
                base.showCheck.check(version.metadataId) shouldBe false
                base.showCheck.isDue(find(version)) shouldBe false
                base.clock.advance(1.hours)
                base.showCheck.isDue(find(version)) shouldBe true
            }
        }

        test("a new episode waits for the new order of its show") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                val version = addShow("show", "Quiet Show", mapOf(1 to listOf(START_OF_DAY + 2.days)))
                base.showCheck.check(version.metadataId) shouldBe true
                outdateOrder(version)
                site.publishShow(version, "S01E01")
                base.feeds.run()
                findDownloads(version).shouldBeEmpty()
                while (base.planner.run()) Unit
                base.orders.requests shouldHaveSize 2
                findDownloaded(version) shouldBe listOf("s1e1")
            }
        }

        test("when nobody knows the new order, the old one is used some time later and other searches go on") {
            ShowSimulation(db).setUp().run {
                val site = addSite()
                val version = addShow("show", "Quiet Show", mapOf(1 to listOf(START_OF_DAY + 2.days)))
                base.showCheck.check(version.metadataId) shouldBe true
                outdateOrder(version)
                base.orders.isAvailable = false
                site.publishShow(version, "S01E01")
                base.feeds.run()
                base.addMovie()
                var steps = 0
                while (base.planner.run()) (++steps) shouldBeLessThan 10
                site.requests.any { it.text.startsWith("quiet river") } shouldBe true
                base.orders.requests shouldHaveSize 2
                base.advance(50.minutes)
                findDownloads(version).shouldBeEmpty()
                base.advance(2.hours)
                findDownloaded(version) shouldBe listOf("s1e1")
            }
        }

        test("what a person has said about the name stays") {
            ShowSimulation(db).setUp().run {
                addSite(hasLatest = false)
                val version = addShow()
                base.orderDao.saveNamesake(version.metadataId, Namesake.NONE) shouldBe true
                base.orderDao.saveNamesake(version.metadataId, Namesake.FOUND) shouldBe true
                base.orderDao.saveNamesake(version.metadataId, Namesake.NONE) shouldBe false
                findNamesake(version) shouldBe Namesake.FOUND
                val title = find(version).title
                base.tracking.wantedDao.update(title.copy(namesake = Namesake.ACCEPTED))
                base.orderDao.saveNamesake(version.metadataId, Namesake.FOUND) shouldBe false
                findNamesake(version) shouldBe Namesake.ACCEPTED
            }
        }

        test("the background check takes only a few requests") {
            ShowSimulation(db).setUp().run {
                val site = addSite(hasLatest = false)
                repeat(3) { addShow("show$it", "Quiet Show $it", mapOf(1 to listOf(START_OF_DAY + 9.days))) }
                while (base.planner.run()) Unit
                site.findRequests(SiteRequestKind.SEARCH) shouldHaveSize 1
            }
        }
    })
