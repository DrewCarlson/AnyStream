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

import anystream.db.AutomationStateDao
import anystream.db.SettingsDao
import anystream.db.bindTestDatabase
import anystream.models.MetadataId
import anystream.settings.ServerSettings
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Clock

class DownloadPlacesTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun create(count: Int): DownloadPlaces {
            val settings = SettingsDao(db)
            settings.createSettings(ServerSettings.all)
            settings.save(mapOf(ServerSettings.AutomaticDownloadsAtOnce.key to "$count"))
            return DownloadPlaces(AutomationStateDao(db), settings, Clock.System)
        }

        test("two downloads never take the last place, but others don't wait for a slow site") {
            val places = create(2)
            places.withPlace(StartCost(isOld = false), MetadataId("movie")) {
                places.isFree(StartCost(isOld = false), MetadataId("movie")) shouldBe true
                places.withPlace(StartCost(isOld = false), MetadataId("movie")) {
                    places.isFree(StartCost(isOld = false), MetadataId("movie")) shouldBe false
                    places.withPlace(StartCost(isOld = false), MetadataId("movie")) { "started" }.shouldBeNull()
                    "second"
                } shouldBe "second"
                "first"
            } shouldBe "first"
        }

        test("only two start in an hour for old movies") {
            val places = create(20)
            places.withPlace(StartCost(isOld = true), MetadataId("movie")) {
                places.withPlace(StartCost(isOld = true), MetadataId("movie")) {
                    places.isFree(StartCost(isOld = true), MetadataId("movie")) shouldBe false
                    places.isFree(StartCost(isOld = false), MetadataId("movie")) shouldBe true
                    "second"
                } shouldBe "second"
                "first"
            } shouldBe "first"
            places.isFree(StartCost(isOld = true), MetadataId("movie")) shouldBe true
        }

        test("a start that fails gives its place back") {
            val places = create(1)
            shouldThrow<IllegalStateException> { places.withPlace(StartCost(isOld = false), MetadataId("movie")) { error("No answer") } }
            places.isFree(StartCost(isOld = false), MetadataId("movie")) shouldBe true
        }

        test("eight old episodes start in the time of two movies") {
            val places = create(20)
            val show = MetadataId("show")
            val episode = StartCost(isOld = true, points = 1)

            suspend fun start(count: Int) {
                if (count > 0) {
                    places.withPlace(episode, show) { start(count - 1) }.shouldNotBeNull()
                } else {
                    places.isFree(episode, show) shouldBe false
                    places.isFree(StartCost(isOld = false), show) shouldBe true
                }
            }
            start(8)
            places.withPlace(StartCost(isOld = true), MetadataId("movie")) {
                places.isFree(StartCost(isOld = true, points = 5), show) shouldBe false
                places.isFree(StartCost(isOld = true, points = 4), show) shouldBe true
                "started"
            } shouldBe "started"
        }
    })
