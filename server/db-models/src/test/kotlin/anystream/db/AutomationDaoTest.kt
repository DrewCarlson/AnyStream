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

import anystream.models.AutomationMode
import anystream.models.AutomationStateRow
import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.ReleaseFeedRow
import anystream.models.ReleaseProviderId
import anystream.models.SearchCategory
import anystream.models.TitleReleaseDateRow
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.hours

class AutomationDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        val now = ACQUISITION_TIME

        test("a new server only suggests releases") {
            AutomationStateDao(db).find() shouldBe AutomationStateRow(id = 1, mode = AutomationMode.SUGGEST)
        }

        test("a pause and a stop end on their own") {
            val dao = AutomationStateDao(db)
            dao.setMode(AutomationMode.ON)
            dao.pause(now, now + 1.hours, UserId("user"))
            dao.stop(now)
            val stopped = AutomationStateRow(id = 1, mode = AutomationMode.ON, stoppedAt = now)
            dao.find() shouldBe stopped.copy(pausedAt = now, resumeAt = now + 1.hours, pausedBy = UserId("user"))
            dao.resume(continuedAt = null)
            dao.find() shouldBe stopped
            dao.resume(continuedAt = now + 2.hours)
            dao.find() shouldBe stopped.copy(stoppedAt = null, continuedAt = now + 2.hours)
        }

        test("only the newest ids of a site are kept, for each category") {
            val dao = ReleaseFeedDao(db)
            val feed = ReleaseFeedRow(ReleaseProviderId("site"), SearchCategory.MOVIES, List(600) { "$it" }, now)
            dao.save(feed)
            dao.findAll() shouldBe listOf(feed.copy(knownIds = List(500) { "$it" }))
            val changed = feed.copy(knownIds = listOf("a", "\"b\""), readAt = now + 1.hours, startedAt = now)
            dao.save(changed)
            dao.save(feed.copy(category = SearchCategory.SHOWS, knownIds = emptyList()))
            dao.findAll().toSet() shouldBe setOf(changed, feed.copy(category = SearchCategory.SHOWS, knownIds = emptyList()))
        }

        test("the dates of a title are replaced, and the earliest counts") {
            val dao = TitleReleaseDateDao(db)
            val movie = TestLibrary(db).addMovie("movie", hasFile = false)

            fun date(
                type: ReleaseDateType,
                day: Int,
                country: String = "",
            ) = TitleReleaseDateRow(movie, type, country, LocalDate(2026, 3, day))
            val cinema = date(ReleaseDateType.CINEMA, 1)
            val digital = date(ReleaseDateType.DIGITAL, 12, "US")
            db.replaceReleaseDates(movie, listOf(date(ReleaseDateType.DIGITAL, 20, "US"), digital, cinema))
            dao.findAll(listOf(movie, MetadataId("other"))) shouldBe mapOf(movie to listOf(cinema, digital))

            val moved = date(ReleaseDateType.DIGITAL, 25, "DE")
            db.replaceReleaseDates(movie, listOf(moved))
            dao.findAll(listOf(movie)) shouldBe mapOf(movie to listOf(moved))
            db.replaceReleaseDates(movie, emptyList())
            dao.findAll(listOf(movie)).shouldBeEmpty()
        }
    })
