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

import anystream.db.bindTestDatabase
import anystream.db.replaceTitleSearch
import anystream.models.AcquisitionReason
import anystream.models.AutomationMode
import anystream.models.StartObstacle
import anystream.models.SuggestReason
import anystream.models.TitleSearchInfoRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class AutomationStateTest :
    FunSpec({
        val db by bindTestDatabase()

        /** Each of five movies has a download that the client refuses. */
        suspend fun AutomationFixture.failDownloads() {
            val site = addSite()
            repeat(5) { number ->
                site.publish("New.Movie.$number.2026.1080p.WEB-DL.x264-GROUP", number + 1)
                addMovie("new$number", "New Movie $number")
            }
            onDownload = { fail(it, AcquisitionReason.CLIENT_ERROR) }
            work()
        }

        test("what stops everything goes before what is set for a movie") {
            AutomationFixture(db).setUp().run {
                val version = addMovie()

                suspend fun findObstacle() = automation.findObstacle(version, item(version))
                findObstacle().shouldBeNull()
                automation.findObstacle(version, null) shouldBe StartObstacle.SUGGESTS_ONLY
                automation.findObstacle(version.copy(isMonitored = false), item(version)) shouldBe StartObstacle.NOT_MONITORED
                automation.findObstacle(version, item(version).copy(isMonitored = false)) shouldBe StartObstacle.NOT_MONITORED
                automation.findObstacle(version, item(version).copy(suggestsBecause = SuggestReason.CANCELLED)) shouldBe
                    StartObstacle.SUGGESTS_ONLY

                clockCheck.report("site.test", now + 730.days)
                findObstacle() shouldBe StartObstacle.CLOCK_WRONG
                stateDao.stop(now)
                findObstacle() shouldBe StartObstacle.STOPPED
                automation.pause(resumeAt = null, userId = null)
                findObstacle() shouldBe StartObstacle.PAUSED
                automation.setMode(AutomationMode.OFF, includesMissing = false)
                findObstacle() shouldBe StartObstacle.OFF
                automation.findGeneralObstacle() shouldBe StartObstacle.OFF

                automation.setMode(AutomationMode.SUGGEST, includesMissing = false)
                automation.resume()
                clockCheck.report("site.test", now)
                findObstacle() shouldBe StartObstacle.SUGGESTS_ONLY
                automation.findGeneralObstacle().shouldBeNull()
            }
        }

        test("a pause ends at its time") {
            AutomationFixture(db).setUp().run {
                automation.pause(now + 1.hours, userId = null)
                automation.findGeneralObstacle() shouldBe StartObstacle.PAUSED
                clock.advance(1.hours)
                automation.findGeneralObstacle().shouldBeNull()
                automation.find().resumeAt.shouldBeNull()
            }
        }

        test("after a stop, the same failures don't stop it again") {
            AutomationFixture(db).setUp().run {
                failDownloads()
                automation.findGeneralObstacle() shouldBe StartObstacle.STOPPED
                clock.advance(1.minutes)
                automation.resume()
                automation.checkFailures()
                automation.findGeneralObstacle().shouldBeNull()

                restart()
                automation.checkFailures()
                automation.findGeneralObstacle().shouldBeNull()
            }
        }

        test("failures still stop it when somebody continued while the clock was ahead") {
            AutomationFixture(db).setUp().run {
                stateDao.resume(continuedAt = now + 365.days)
                failDownloads()
                automation.findGeneralObstacle() shouldBe StartObstacle.STOPPED
            }
        }

        test("a movie that nobody has looked at yet isn't taken for a new one") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val version = addMovie(availableAt = START_OF_DAY - 400.days)
                db.execute("DELETE FROM wanted_item")
                automation.setMode(AutomationMode.ON, includesMissing = false)
                itemDao.find(version.id, version.metadataId).shouldNotBeNull().suggestsBecause shouldBe SuggestReason.EXISTING
            }
        }

        test("a movie whose dates are only loaded later isn't taken for a new one") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val site = addSite()
                val version = addMovie(availableAt = START_OF_DAY - 150.days)
                db.replaceTitleSearch(TitleSearchInfoRow(version.metadataId, originalLanguage = "en"), emptyList())
                items.refresh(listOf(version.metadataId))
                item(version).availableAt.shouldNotBeNull() shouldBeGreaterThan now
                automation.setMode(AutomationMode.ON, includesMissing = false)
                site.publish(RIVER_1080, 1)
                setDate(RIVER, START_OF_DAY - 60.days)
                advance(2.days)
                findStoredTitles(version) shouldBe listOf(RIVER_1080)
                findDownloads().shouldBeEmpty()
            }
        }

        test("specials that somebody has chosen are only suggested, as every site has other numbers for them") {
            ShowSimulation(db).setUp().run {
                val aired = listOf(START_OF_DAY - 1.days)
                val version = addShow("show", "Quiet Show", mapOf(0 to aired, 1 to aired), includesMissing = true)
                base.itemDao.updateAll(version.id) { it.copy(isMonitored = true) }
                val round = base.automation.openRound()
                val items = items(version)
                round.find(version, items.getValue("s1e1")).shouldBeNull()
                round.find(version, items.getValue("s0e1")) shouldBe StartObstacle.SUGGESTS_ONLY
            }
        }
    })
