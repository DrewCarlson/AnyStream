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

import anystream.acquisition.decision.nameOf
import anystream.acquisition.tracking.TrackerFixture
import anystream.db.ACQUISITION_TIME
import anystream.db.ReleaseGroupStatsDao
import anystream.db.bindTestDatabase
import anystream.models.ReleaseGroupStatsRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class GroupStatisticsTest :
    FunSpec({
        val db by bindTestDatabase()

        test("the usual properties of a group are learned, each release once and nothing before it's saved") {
            val dao = ReleaseGroupStatsDao(db)
            val statistics = GroupStatistics(dao, TrackerFixture(db).clock)
            for (number in 1..4) {
                val codec = if (number == 4) "x265" else "x264"
                repeat(3) { statistics.add(nameOf("Weekly.Show.S01E0$number.1080p.WEB-DL.DDP5.1.$codec-FOX")) }
            }
            statistics.add(nameOf("Weekly.Show.S01E01.720p.WEB-DL.x264-OWL"))
            dao.find("fox").shouldBeNull()
            statistics.save()
            dao.find("fox").shouldNotBeNull().releaseCount shouldBe 4
            statistics.find("Fox").shouldNotBeNull().run {
                name shouldBe "FOX"
                labels.first() shouldBe "WEB"
                labels.any { "H.264" in it } shouldBe true
                labels.none { "HEVC" in it } shouldBe true
                delayMinutes.shouldBeNull()
            }
            statistics.find("owl").shouldNotBeNull().name shouldBe "OWL"
            // It also makes other resolutions.
            repeat(4) { statistics.add(nameOf("Other.Show.S01E0$it.2160p.WEB-DL.DDP5.1.H.264-FOX")) }
            statistics.save()
            statistics.add(nameOf("Weekly.Show.S01E05.1080p.WEB-DL.DDP5.1.x264-FOX"))
            statistics.save()
            dao.find("fox").shouldNotBeNull().releaseCount shouldBe 9
            statistics
                .find("fox")
                .shouldNotBeNull()
                .labels
                .first() shouldBe "WEB"
        }

        test("what can't be stored never stops the search that it was learned from") {
            val dao = ReleaseGroupStatsDao(db)
            val statistics = GroupStatistics(dao, TrackerFixture(db).clock)
            dao.update(setOf("fox")) { key, _ -> ReleaseGroupStatsRow(key, "FOX", 9, seen = "broken", delays = "[]", ACQUISITION_TIME) }
            statistics.add(nameOf("Weekly.Show.S01E01.1080p.WEB-DL.x264-FOX"))
            statistics.save()
            dao.find("fox").shouldNotBeNull().releaseCount shouldBe 9
            statistics.add(nameOf("Weekly.Show.S01E01.1080p.WEB-DL.x264-OWL"))
            statistics.save()
            dao.find("owl").shouldNotBeNull().releaseCount shouldBe 1
        }
    })
