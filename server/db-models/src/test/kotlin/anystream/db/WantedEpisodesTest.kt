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

import anystream.db.tables.references.WANTED_ITEM
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.MonitoredEpisodeRow
import anystream.models.MonitoredSeasonRow
import anystream.models.Namesake
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import anystream.models.api.WantedKey
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class WantedEpisodesTest :
    FunSpec({
        val db by bindTestDatabase()
        val now = ACQUISITION_TIME

        class Fixture {
            val library = TestLibrary(db)
            val titles = WantedTitleDao(db)
            val items = WantedItemDao(db)

            suspend fun addShow(
                id: String = "show",
                seasons: Map<Int, Int> = mapOf(0 to 1, 1 to 2),
            ): WantedVersionRow {
                val show = library.addShow(id, seasons, hasFile = { _, _ -> false }, airedAt = now - 9.days)
                val version = createWantedVersion(show, library.libraryId(MediaKind.TV))
                titles.add(createWantedTitle(show), version)
                return version
            }
        }

        val fixture by bindForTest({ Fixture() })

        fun id(value: String) = MetadataId(value)

        test("episodes are sorted, and every id leads to its title") {
            with(fixture) {
                addShow(seasons = mapOf(2 to 1, 1 to 2))
                addShow("other")
                titles.findEpisodes(listOf(id("show"))).run {
                    map { it.id.value } shouldBe listOf("show-s1e1", "show-s1e2", "show-s2e1")
                    first().run {
                        season shouldBe 1
                        number shouldBe 1
                        airsAt shouldBe now - 9.days
                    }
                }
                val movie = library.addMovie("movie")
                titles.findTitleIds(listOf(id("show-s1e2"), id("show-s1"), id("other"), movie, id("unknown"))) shouldBe
                    setOf(id("show"), id("other"), movie, id("unknown"))
            }
        }

        test("only what differs is written") {
            with(fixture) {
                val version = addShow()
                val first = createEpisodeItem(version, id("show-s1e1"))
                items.saveEpisodes(version.id, listOf(first)) { it }
                items.saveEpisodes(version.id, listOf(createEpisodeItem(version, id("show-s1e2")))) { it.copy(lastSearchAt = now) }
                items.findByVersions(listOf(version.id)) shouldContainExactlyInAnyOrder
                    listOf(first.copy(lastSearchAt = now), createEpisodeItem(version, id("show-s1e2")))
            }
        }

        test("the next episode is the first one from today on, without specials") {
            with(fixture) {
                val version = addShow()
                val dates = mapOf("show-s0e1" to now + 1.days, "show-s1e1" to now - 1.days, "show-s1e2" to now + 5.days)
                items.save(dates.map { (episode, date) -> createEpisodeItem(version, id(episode)).copy(availableAt = date) })
                items.findNextAirDates(listOf(version.id), now) shouldBe mapOf(version.id to now + 5.days)
                items.findNextAirDates(listOf(version.id), now + 6.days) shouldBe emptyMap()
            }
        }

        test("only monitored episodes that need something are incomplete") {
            with(fixture) {
                val version = addShow(seasons = mapOf(1 to 4))
                val all = (1..4).map { createEpisodeItem(version, id("show-s1e$it")) }
                items.save(
                    listOf(
                        all[0],
                        all[1].copy(isMonitored = false),
                        all[2].copy(fileState = WantedFileState.COMPLETE),
                        all[3].copy(fileState = WantedFileState.BELOW_TARGET),
                    ),
                )
                items.findIncomplete(listOf(version.id)).map { it.metadataId.value } shouldContainExactlyInAnyOrder
                    listOf("show-s1e1", "show-s1e4")
                items.countAlike(now).sumOf { it.count } shouldBe db.fetchCount(WANTED_ITEM)
            }
        }

        test("a missing video has all of its episodes, and only counts in its library") {
            with(fixture) {
                val version = addShow()
                val file = library.addFile(listOf(id("show-s1e1"), id("show-s1e2")), id("show"))
                items.findMissingVideos(version.libraryId, listOf(id("show"))).shouldBeEmpty()
                db.execute("UPDATE media_link SET missing_since = 1 WHERE id = ?", file.value)
                items.findMissingVideos(version.libraryId, listOf(id("show"))).single().titleIds shouldBe
                    setOf(id("show-s1e1"), id("show-s1e2"))
                items.findMissingVideos(LibraryId("other"), listOf(id("show"))).shouldBeEmpty()
            }
        }

        test("only what is suggested for nobody else is decided again") {
            with(fixture) {
                val version = addShow(seasons = mapOf(1 to 3))
                val stored = StoredReleaseDao(db)
                val keys = (1..3).map { WantedKey(version.id, id("show-s1e$it")) }
                items.save(keys.map { createEpisodeItem(version, it.metadataId) })

                suspend fun store(
                    name: String,
                    of: List<WantedKey>,
                ) {
                    val search = createReleaseSearch(ReleaseSearchId(name), version)
                    stored.save(of, search.copy(purpose = StoredSearchPurpose.SUGGESTED, itemIds = of.map { it.metadataId }), emptyList())
                }
                store("own", keys.take(1))
                store("shared", keys.drop(1))
                titles.decideAgain(keys.take(2), now + 1.hours)
                val searches = stored.findAll().associateBy { it.id.value }
                searches.getValue("own").run {
                    purpose shouldBe StoredSearchPurpose.WAITING
                    decideAt shouldBe now + 1.hours
                }
                searches.getValue("shared").purpose shouldBe StoredSearchPurpose.SUGGESTED
            }
        }

        test("what was chosen looks the same before and after it's stored") {
            with(fixture) {
                val version = addShow()
                val show = version.metadataId
                val dao = MonitoringChoiceDao(db)

                fun season(
                    number: Int,
                    order: String = "",
                ) = MonitoredSeasonRow(show, number, order, true, now)

                fun episode(name: String) = MonitoredEpisodeRow(id("show-$name"), show, false, now)
                val changes = listOf(
                    MonitoringChange(listOf(season(1), season(2)), listOf(episode("s1e1"), episode("s1e2"))),
                    MonitoringChange(removedSeasons = setOf(2), removedEpisodes = setOf(id("show-s1e2"))),
                    MonitoringChange(listOf(season(3, "dvd"))),
                    MonitoringChange(episodes = listOf(episode("s0e1")), removesAll = true),
                )
                for (change in changes) {
                    val expected = dao.find(show).changedBy(change)
                    dao.change(show, change)
                    dao.find(show).run {
                        seasons shouldContainExactlyInAnyOrder expected.seasons
                        episodes shouldContainExactlyInAnyOrder expected.episodes
                    }
                }
            }
        }

        test("what a person says about the name is stored") {
            with(fixture) {
                val show = addShow().metadataId
                titles.setNamesake(show, Namesake.FOUND) shouldBe true
                titles
                    .find(show)
                    .shouldNotBeNull()
                    .title.namesake shouldBe Namesake.FOUND
                titles.setNamesake(id("other"), Namesake.FOUND) shouldBe false
                titles.find(id("other")).shouldBeNull()
            }
        }
    })
