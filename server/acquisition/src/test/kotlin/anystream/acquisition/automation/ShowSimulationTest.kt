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

import anystream.acquisition.provider.ReleaseCategory
import anystream.db.ImportSourceDao
import anystream.db.ReleaseOrderDao
import anystream.db.bindTestDatabase
import anystream.db.createImportSource
import anystream.db.tables.references.METADATA
import anystream.metadata.core.api.ProviderOrder
import anystream.metadata.core.api.ProviderOrderEpisode
import anystream.metadata.core.api.ProviderOrders
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.ImportProgram
import anystream.models.MetadataId
import anystream.models.Namesake
import anystream.models.ReleaseNumbering
import anystream.models.RemoteId
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import anystream.models.api.EpisodeOrderKind
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val OLD = START_OF_DAY - 400.days

/** One episode in each week. */
private fun weekly(
    count: Int,
    from: Instant = OLD,
): List<Instant> = List(count) { from + (it * 7).days }

private fun episode(
    season: Int,
    number: Int,
) = "S${"$season".padStart(2, '0')}E${"$number".padStart(2, '0')}"

/** In what the packs have. */
private val AcquisitionRow.isSeason: Boolean get() = !Regex("S\\d\\dE\\d\\d").containsMatchIn(releaseTitle)

/** Weeks and months of the server with shows, in which nobody does anything unless the test says so. */
class ShowSimulationTest :
    FunSpec({
        val db by bindTestDatabase()

        /** The order in which the four episodes of the second season come after the four of the first one. */
        suspend fun putInOneSeason(showId: String) {
            db.execute(
                "INSERT INTO show_order (metadata_id, applied_order, display_order) VALUES (?, 'one-season', 'one-season')",
                showId,
            )
            for (number in 1..4) {
                db
                    .update(METADATA)
                    .set(METADATA.PARENT_INDEX, 1)
                    .set(METADATA.INDEX, number + 4)
                    .set(METADATA.PARENT_ID, MetadataId("$showId-s1"))
                    .where(METADATA.ID.eq(MetadataId("$showId-s2e$number")))
                    .execute()
            }
        }

        suspend fun simulation(mode: AutomationMode = AutomationMode.ON) = ShowSimulation(db).setUp(mode)

        test("1: every episode of a weekly show is downloaded once and within a day, also after a break and with a new date") {
            simulation().run {
                val site = addSite()
                val dates = weekly(2, START_OF_DAY + 1.days) + weekly(3, START_OF_DAY + 36.days)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                val moved = dates.last() + 7.days
                (dates.dropLast(1) + moved).forEachIndexed { index, airsAt ->
                    site.publishShow(version, episode(1, index + 1), airsAt + 20.hours)
                    site.publishShow(version, episode(1, index + 1), airsAt + 30.hours, group = "OTHER")
                }
                live(20)
                setDates(version, mapOf(MetadataId("show-s1e5") to moved))
                live(42)
                findDownloaded(version) shouldBe listOf("s1e1", "s1e2", "s1e3", "s1e4", "s1e5")
                findDownloads(version).zip(dates.dropLast(1) + moved) { download, airsAt ->
                    download.createdAt - (airsAt + 20.hours) shouldBeLessThanOrEqualTo 1.days
                }
            }
        }

        test("2: a pack that appears after the season brings nothing twice") {
            simulation().run {
                val site = addSite()
                val dates = weekly(3, START_OF_DAY + 1.days)
                val version = addShow("show", "Short Show", mapOf(1 to dates))
                dates.forEachIndexed { index, airsAt -> site.publishShow(version, episode(1, index + 1), airsAt + 5.hours) }
                site.publishShow(version, "S01", dates.last() + 3.days, episodes = 3)
                live(25)
                findDownloaded(version) shouldBe listOf("s1e1", "s1e2", "s1e3")
                findDownloads(version).none { it.isSeason } shouldBe true
            }
        }

        test("3: ten episodes of one day arrive five at a time, and the one whose release was wrong after another search") {
            simulation().run {
                loadTime = 2.hours
                val site = addSite(hasLatest = false)
                val airsAt = START_OF_DAY + 1.days
                val version = addShow("show", "Sudden Show", mapOf(1 to List(10) { airsAt }))
                repeat(10) { site.publishShow(version, episode(1, it + 1), airsAt + 2.hours, group = if (it == 6) "FAKE" else "GROUP") }
                site.publishShow(version, episode(1, 7), airsAt + 3.days)
                findProblem = { if (it.releaseTitle.endsWith("FAKE")) AcquisitionReason.WRONG_QUALITY else null }
                base.advanceTo(airsAt + 7.hours)
                findDownloads(version) shouldHaveSize 5
                live(1)
                findDownloaded(version) shouldHaveSize 9
                live(8)
                findDownloaded(version) shouldContainExactlyInAnyOrder List(10) { "s1e${it + 1}" }
                findDownloads(version) shouldHaveSize 11
            }
        }

        test("4: old seasons are downloaded slowly, as packs where there are some") {
            simulation().run {
                loadTime = 1.minutes
                val site = addSite(hasLatest = false)
                val seasons = (1..5).associateWith { weekly(8) }
                val version = addShow("show", "Old Show", seasons, includesMissing = true)
                for (season in seasons.keys) {
                    if (season == 3) {
                        repeat(8) { site.publishShow(version, episode(3, it + 1), OLD + 100.days) }
                    } else {
                        site.publishShow(version, "S0$season", OLD + 100.days, episodes = 8)
                    }
                }
                live(4)
                val downloads = findDownloads(version)
                downloads.count { it.isSeason } shouldBe 4
                findDownloaded(version).distinct() shouldHaveSize 40
                findDownloaded(version) shouldHaveSize 40
                // A pack takes as much of the budget as four episodes.
                val points = downloads.flatMap { download -> List(if (download.isSeason) 4 else 1) { download.createdAt } }
                points.findMost(1.hours) shouldBeLessThanOrEqualTo 8
            }
        }

        test("5: a daily show gets one release for each day") {
            simulation().run {
                base.checkInterval = 1.days
                val site = addSite(hasLatest = false)
                val dates = List(200) { START_OF_DAY + (it + 1).days }
                val version = addShow("show", "Daily Show", mapOf(1 to dates)) { it.copy(numbering = ReleaseNumbering.DAILY) }
                for (airsAt in dates) {
                    val date = airsAt
                        .toLocalDateTime(TimeZone.UTC)
                        .date
                        .toString()
                        .replace('-', '.')
                    site.publishShow(version, date, airsAt + 3.hours)
                    site.publishShow(version, date, airsAt + 4.hours, group = "OTHER")
                }
                live(203)
                val downloads = findDownloads(version)
                downloads shouldHaveSize 200
                findDownloaded(version).distinct() shouldHaveSize 200
                for (download in downloads.filterIndexed { index, _ -> index % 20 == 0 }) {
                    val number = findEpisodes(download).single().substringAfter('e').toInt()
                    val date = dates[number - 1].toLocalDateTime(TimeZone.UTC).date
                    (date.toString().replace('-', '.') in download.releaseTitle) shouldBe true
                }
            }
        }

        test("6: anime is found by its absolute numbers, and only the same group can correct a file") {
            simulation().run {
                val site = addSite()
                val dates = weekly(3, START_OF_DAY + 1.days)
                val seasons = mapOf(1 to weekly(2), 2 to dates)
                val version = addShow("show", "Silver Coast", seasons, language = "ja") { it.copy(numbering = ReleaseNumbering.ABSOLUTE) }

                fun publish(
                    group: String,
                    content: String,
                    at: Instant,
                    episodes: Int = 1,
                ) = site.publishShow("[$group] Silver Coast - $content [WEB-DL 1080p]", at, episodes, ReleaseCategory.ANIME)
                dates.forEachIndexed { index, airsAt -> publish("Foxes", "0${index + 3}", airsAt + 5.hours) }
                publish("Owls", "03v2", dates[0] + 1.days)
                publish("Foxes", "04v2", dates[1] + 1.days)
                publish("Foxes", "01-05", dates[2] + 3.days, episodes = 5)
                live(22)
                findDownloads(version).map { it.releaseTitle } shouldBe
                    listOf("03", "04", "04v2", "05").map { "[Foxes] Silver Coast - $it [WEB-DL 1080p]" }
            }
        }

        test("7: an episode without a date is only suggested, also when its date turns out to be long ago") {
            simulation().run {
                val site = addSite()
                val version = addShow("show", "Unknown Show", mapOf(1 to weekly(2) + listOf(null, null)))
                site.publishShow(version, episode(1, 3), now + 1.days)
                live(3)
                items(version).getValue("s1e3").storedSearchId.shouldNotBeNull()
                setDates(version, mapOf(MetadataId("show-s1e4") to START_OF_DAY - 60.days))
                live(3)
                findDownloads(version).shouldBeEmpty()
                val item = items(version).getValue("s1e4")
                item.suggestsBecause shouldBe SuggestReason.ADDED_LATER
                val suggestion = base.storedDao.findAll().single()
                suggestion.purpose shouldBe StoredSearchPurpose.SUGGESTED
                suggestion.itemIds shouldBe listOf(MetadataId("show-s1e3"))
            }
        }

        test("8: old episodes that the metadata adds later aren't downloaded") {
            simulation().run {
                val site = addSite()
                val version = addShow("show", "Long Show", mapOf(3 to weekly(2)))
                live(2)
                val added = (1..2).flatMap { season ->
                    weekly(20, OLD - 400.days).mapIndexed { index, airsAt -> Triple(season, index + 1, airsAt) }
                }
                addEpisodes(version, *added.toTypedArray())
                for (season in 1..2) site.publishShow(version, "S0$season", episodes = 20)
                site.publishShow(version, episode(1, 1))
                live(5)
                findDownloads(version).shouldBeEmpty()
                val items = items(version).filterKeys { it.startsWith("s1") || it.startsWith("s2") }
                items.values.map { it.suggestsBecause }.distinct() shouldBe listOf(SuggestReason.ADDED_LATER)
                // They were found, and nothing but the reason keeps them from being downloaded.
                findSuggested(version) shouldBe items.keys
            }
        }

        test("9: an episode that a person deleted doesn't come back with a pack months later") {
            simulation().run {
                loadTime = 1.minutes
                val site = addSite()
                val version = addShow("show", "Spring Show", mapOf(1 to weekly(6)), includesMissing = true)
                for (number in 1..2) site.publishShow(version, episode(1, number))
                live(3)
                findDownloaded(version) shouldBe listOf("s1e1", "s1e2")
                deleteFile(MetadataId("show-s1e1"))
                items(version).getValue("s1e1").fileState shouldBe WantedFileState.GONE
                base.clock.advance(120.days)
                site.publishShow(version, "S01", episodes = 6)
                live(5)
                val pack = findDownloads(version).last()
                pack.isSeason shouldBe true
                findEpisodes(pack) shouldBe setOf("s1e3", "s1e4", "s1e5", "s1e6")
                items(version).getValue("s1e1").fileState shouldBe WantedFileState.GONE
            }
        }

        test("10: another order of the seasons starts nothing and keeps the episodes") {
            simulation().run {
                val site = addSite()
                val version = addShow("show", "Ordered Show", mapOf(1 to weekly(4), 2 to weekly(4, OLD + 100.days)))
                live(1)
                val before = items(version).mapValues { (_, item) -> item.metadataId to item.suggestsBecause }
                putInOneSeason("show")
                refresh(version.metadataId)
                for (number in 1..8) site.publishShow(version, episode(1, number))
                site.publishShow(version, "S01", episodes = 8)
                site.publishShow(version, "S02", episodes = 4)
                live(8)
                findDownloads(version).shouldBeEmpty()
                items(version).mapValues { (_, item) -> item.metadataId to item.suggestsBecause } shouldBe before
                findSuggested(version).containsAll(listOf("s1e1", "s1e2", "s1e3", "s1e4")) shouldBe true
            }
        }

        test("10: a season that is off stays off in another order, and nobody knows what was meant for new episodes") {
            simulation().run {
                loadTime = 1.minutes
                val site = addSite()
                val seasons = mapOf(1 to weekly(4), 2 to weekly(4, OLD + 100.days))
                val version = addShow("show", "Chosen Show", seasons, includesMissing = true, offSeasons = setOf(2))
                for (season in 1..2) site.publishShow(version, "S0$season", episodes = 4)
                live(2)
                val first = List(4) { "s1e${it + 1}" }
                findDownloaded(version) shouldBe first
                putInOneSeason("show")
                val airsAt = now + 1.days
                addEpisodes(version, Triple(1, 9, airsAt))
                for (number in 5..8) site.publishShow(version, episode(1, number))
                site.publishShow(version, "S01", episodes = 8, group = "OTHER")
                site.publishShow(version, episode(1, 9), airsAt + 2.hours)
                live(8)
                findDownloaded(version) shouldBe first
                val items = items(version)
                items.filterValues { it.isMonitored == true }.keys shouldBe (first + "s1e9").toSet()
                items.getValue("s1e9").suggestsBecause shouldBe SuggestReason.ADDED_LATER
                findSuggested(version) shouldBe setOf("s1e9")
            }
        }

        test("11: nothing comes twice after a restart, without the disk, with a wrong clock or an older database") {
            simulation().run {
                loadTime = 2.hours
                val site = addSite()
                val airsAt = START_OF_DAY + 5.days
                val version = addShow("show", "Sturdy Show", mapOf(1 to weekly(4), 2 to listOf(airsAt)), includesMissing = true)
                site.publishShow(version, "S01", episodes = 4)
                base.work()
                findDownloads(version) shouldHaveSize 1
                restart()
                live(2)
                val all = List(4) { "s1e${it + 1}" }
                findDownloaded(version) shouldBe all
                deleteFile(MetadataId("show-s1e4"))

                base.tracking.files.isConnected = false
                site.publishShow(version, episode(2, 1), airsAt + 2.hours)
                site.publishShow(version, "S01", episodes = 4, group = "OTHER")
                live(7)
                findDownloads(version) shouldHaveSize 1
                items(version).getValue("s1e1").fileState shouldBe WantedFileState.COMPLETE
                base.tracking.files.isConnected = true

                base.clockCheck.report("site.test", now + 730.days)
                live(2)
                findDownloads(version) shouldHaveSize 1
                base.clockCheck.report("site.test", now)
                live(3)
                findDownloaded(version) shouldBe all + "s2e1"

                // The backup is from before these were imported.
                base.automation.pause(null, null)
                forgetFile(MetadataId("show-s2e1"))
                live(1)
                findDownloads(version).map { it.releaseTitle } shouldBe listOf("${nameOf(version)}.S01.1080p.WEB-DL.x264-GROUP")
                base.automation.resume()
                live(5)
                findDownloads(version) shouldHaveSize 1
                items(version).getValue("s1e4").fileState shouldBe WantedFileState.GONE
            }
        }

        test("12: a show never gets the episodes of another one with its name, also from the first feed") {
            simulation().run {
                val site = addSite()
                val airsAt = START_OF_DAY - 1.days
                val dates = List(3) { airsAt } + (START_OF_DAY + 20.days)
                val version = addShow("show", "Twin Show", mapOf(1 to dates), includesMissing = true)
                site.publishShow(version, "UK.S01E01", airsAt + 2.hours)
                site.publishShow(version, "S01E02", airsAt + 2.hours)
                live(3)
                findDownloads(version).shouldBeEmpty()
                base.tracking.wantedDao
                    .find(version.metadataId)
                    ?.title
                    ?.namesake shouldBe Namesake.FOUND
                val own = site.publishShow(version, "2026.S01E03")
                live(3)
                findDownloads(version).map { it.releaseTitle } shouldBe listOf(own)
            }
        }

        test("13: 300 missing episodes aren't downloaded when only new ones are wanted") {
            simulation(AutomationMode.SUGGEST).run {
                val site = addSite()
                val airsAt = START_OF_DAY + 4.days
                val seasons = (1..10).associateWith { weekly(30, OLD - 300.days) } + (11 to listOf(airsAt))
                val version = addShow("show", "Endless Show", seasons, includesMissing = true)
                base.automation.setMode(AutomationMode.ON, includesMissing = false)
                for (season in 1..10) {
                    site.publishShow(version, "S${"$season".padStart(2, '0')}", episodes = 30)
                    site.publishShow(version, episode(season, 1))
                }
                site.publishShow(version, episode(11, 1), airsAt + 2.hours)
                live(8)
                findDownloaded(version) shouldBe listOf("s11e1")
                findSuggested(version) shouldHaveSize 300
            }
        }

        test("13: the missing episodes of a show that is turned on for new ones aren't downloaded") {
            simulation().run {
                val site = addSite()
                val airsAt = START_OF_DAY + 4.days
                val seasons = (1..10).associateWith { weekly(30, OLD - 300.days) } + (11 to listOf(airsAt))
                val version = addShow("show", "Endless Show", seasons)
                for (season in 1..10) site.publishShow(version, "S${"$season".padStart(2, '0')}", episodes = 30)
                site.publishShow(version, episode(11, 1), airsAt + 2.hours)
                live(8)
                findDownloaded(version) shouldBe listOf("s11e1")
                findSuggested(version) shouldHaveSize 300
            }
        }

        for (includesMissing in listOf(false, true)) {
            test("a week after switching over from another program, with the missing ones: $includesMissing") {
                simulation().run {
                    val site = addSite()
                    val airsAt = START_OF_DAY + 10.days
                    val seasons = (1..10).associateWith { weekly(10, OLD - 300.days) } + (11 to listOf(airsAt))
                    val version = addShow("show", "Endless Show", seasons, includesMissing = true)
                    val source = createImportSource(ImportProgram.SONARR)
                    val sources = ImportSourceDao(db)
                    sources.save(source)
                    db.execute("UPDATE wanted_version SET managed_by = ? WHERE id = ?", source.id.value, version.id.value)
                    addFileOfPerson(MetadataId("show-s1e1"))
                    for (season in 1..10) {
                        for (number in 1..10) site.publishShow(version, episode(season, number))
                        site.publishShow(version, "S${"$season".padStart(2, '0')}", episodes = 10)
                    }
                    site.publishShow(version, episode(11, 1), airsAt + 2.hours)
                    live(7)
                    findDownloads(version).shouldBeEmpty()
                    site.findRequests(SiteRequestKind.SEARCH).shouldBeEmpty()

                    // The other program had a file of the second episode, which isn't there anymore.
                    val changed = items(version).values.filter { it.fileState == WantedFileState.NONE }.map { item ->
                        val hasAired = item.availableAt.shouldNotBeNull() <= now
                        when {
                            item.metadataId.value == "show-s1e2" -> item.copy(fileState = WantedFileState.GONE)
                            hasAired && !includesMissing -> item.copy(suggestsBecause = SuggestReason.EXISTING)
                            else -> item
                        }
                    }
                    changed shouldHaveSize 100
                    sources.handOver(source.id, now, changed)
                    refresh(version.metadataId)
                    live(7)
                    val downloaded = findDownloads(version).flatMap { findEpisodes(it) }
                    downloaded.filter { it == "s1e1" || it == "s1e2" }.shouldBeEmpty()
                    downloaded.contains("s11e1") shouldBe true
                    if (includesMissing) downloaded.size shouldBeGreaterThan 1 else downloaded shouldBe listOf("s11e1")
                    items(version).getValue("s1e2").fileState shouldBe WantedFileState.GONE
                }
            }
        }

        test("14: after two bad packs of a season, its episodes are downloaded one by one") {
            simulation().run {
                loadTime = 1.minutes
                val site = addSite(hasLatest = false)
                val version = addShow("show", "Broken Show", mapOf(1 to weekly(6)), includesMissing = true)
                for (group in listOf("FIRST", "SECOND")) site.publishShow(version, "S01", OLD + 90.days, 6, group = group)
                repeat(6) { site.publishShow(version, episode(1, it + 1), OLD + 90.days) }
                findProblem = { download -> if (download.isSeason) AcquisitionReason.WRONG_QUALITY else null }
                live(9)
                val downloads = findDownloads(version)
                downloads.count { it.isSeason } shouldBe 2
                downloads.filter { it.isSeason }.all { it.state == AcquisitionState.FAILED } shouldBe true
                findDownloaded(version) shouldBe List(6) { "s1e${it + 1}" }
            }
        }

        test("15: when sites divide the seasons in another way, nothing wrong is downloaded until a person has chosen") {
            simulation().run {
                loadTime = 1.minutes
                val site = addSite()
                val airsAt = START_OF_DAY + 1.days
                val version = addShow("show", "Split Show", mapOf(1 to List(4) { airsAt }, 2 to List(4) { airsAt }))
                val remoteId = remoteIdOf(version.metadataId)
                // The fourth episode is the first one of the second season there.
                val places = listOf(1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2, 2 to 3, 2 to 4, 2 to 5)
                base.orders.orders[remoteId] = createOrders(remoteId, places)
                for ((season, number) in places) site.publishShow(version, episode(season, number), airsAt + 2.hours)
                live(5)
                // S02E05 can only be the last one, as only one way to count has it.
                findDownloaded(version) shouldBe listOf("s1e1", "s1e2", "s1e3", "s2e4")
                findDownloads(version).map { it.releaseTitle.substringAfter("Split.Show.").take(6) } shouldContainExactlyInAnyOrder
                    listOf("S01E01", "S01E02", "S01E03", "S02E05")
                base.tracking.wantedDao.setConfirmedOrder(version.metadataId, "sites") shouldBe true
                refresh(version.metadataId)
                live(10)
                val downloads = findDownloads(version).associate { download ->
                    download.releaseTitle.substringAfter("Split.Show.").take(6) to findEpisodes(download).single()
                }
                downloads.getValue("S02E01") shouldBe "s1e4"
                downloads.getValue("S02E05") shouldBe "s2e4"
                findDownloaded(version).distinct() shouldHaveSize 8
            }
        }

        test("16: a remake that appears later is never taken for the show") {
            simulation().run {
                val site = addSite()
                val dates = weekly(3, START_OF_DAY + 1.days)
                val version = addShow("show", "Old Town", mapOf(3 to dates), year = 2015)
                site.publishShow(version, episode(3, 1), dates[0] + 2.hours)
                // From then on, a name without a year can be both.
                site.publishShow(version, "2026.S03E02", dates[1] + 2.hours)
                site.publishShow(version, episode(3, 2), dates[1] + 2.hours)
                val own = site.publishShow(version, "2015.S03E02", dates[1] + 2.days)
                site.publishShow(version, episode(3, 3), dates[2] + 2.hours)
                live(20)
                findDownloads(version).map { it.releaseTitle } shouldBe
                    listOf("Old.Town.S03E01.1080p.WEB-DL.x264-GROUP", own)
            }
        }

        test("17: an episode that the metadata inserts replaces no file and starts nothing") {
            simulation().run {
                loadTime = 1.minutes
                val site = addSite()
                val dates = weekly(6)
                val version = addShow("show", "Moved Show", mapOf(1 to dates), includesMissing = true)
                repeat(6) { site.publishShow(version, episode(1, it + 1), OLD + 60.days, quality = "720p") }
                live(4)
                findDownloads(version) shouldHaveSize 6
                // The new one is the third, and all others have the content of the one before.
                val moved = (dates.take(2) + (dates[1] + 1.days) + dates.drop(2)).withIndex().associate { (index, at) -> index + 1 to at }
                setDates(
                    version = version,
                    dates = (3..6).associate { MetadataId("show-s1e$it") to moved.getValue(it) },
                    added = listOf(Triple(1, 7, moved.getValue(7))),
                )
                for (number in 3..7) site.publishShow(version, episode(1, number))
                site.publishShow(version, "S01", episodes = 7)
                live(8)
                findDownloads(version) shouldHaveSize 6
                val renumbered = List(5) { "s1e${it + 3}" }.toSet()
                items(version).filterValues { it.suggestsBecause == SuggestReason.RENUMBERED }.keys shouldBe renumbered
                // All of the releases would be better or are missing.
                findSuggested(version) shouldBe renumbered
            }
        }

        test("a file of a person stays, also next to a pack") {
            simulation().run {
                val site = addSite()
                val version = addShow("show", "Own Show", mapOf(1 to weekly(4)), includesMissing = true)
                addFileOfPerson(MetadataId("show-s1e2"))
                site.publishShow(version, "S01", episodes = 4)
                live(4)
                findDownloaded(version) shouldBe listOf("s1e1", "s1e3", "s1e4")
            }
        }

        test("a year with 30 shows and 60 movies") {
            simulation().run {
                base.checkInterval = 1.days
                loadTime = 1.minutes
                val site = addSite(hasLatest = false)
                findProblem = { if (it.releaseTitle.endsWith("FAKE")) AcquisitionReason.WRONG_QUALITY else null }
                val expected = mutableMapOf<WantedVersionRow, List<String>>()
                var showCount = 0

                suspend fun add(
                    seasons: Map<Int, List<Instant?>>,
                    includesMissing: Boolean = false,
                    numbering: ReleaseNumbering? = null,
                ): WantedVersionRow {
                    val index = showCount++
                    val title = "Common Show ${'A' + index % 26}${'A' + index / 26}"
                    return addShow("show$index", title, seasons, includesMissing = includesMissing) { it.copy(numbering = numbering) }
                }

                fun namesOf(
                    season: Int,
                    count: Int,
                ) = List(count) { "s${season}e${it + 1}" }

                fun publishSeason(
                    version: WantedVersionRow,
                    season: Int,
                    dates: List<Instant>,
                ) = dates.forEachIndexed { index, airsAt -> site.publishShow(version, episode(season, index + 1), airsAt + 3.hours) }

                // Weekly shows, some with a release that is wrong at first, and some with a pack at the end that nobody needs.
                repeat(18) { index ->
                    val dates = weekly(8, START_OF_DAY + (1 + index * 15).days)
                    val version = add(mapOf(1 to dates))
                    publishSeason(version, 1, if (index % 3 == 1) dates.dropLast(1) else dates)
                    if (index % 3 == 0) site.publishShow(version, "S01", dates.last() + 5.days, episodes = 8)
                    if (index % 3 == 1) {
                        site.publishShow(version, episode(1, 8), dates.last() + 3.hours, group = "FAKE")
                        site.publishShow(version, episode(1, 8), dates.last() + 1.days)
                    }
                    expected[version] = namesOf(1, 8)
                }
                // Old seasons, one of them only as single episodes, before a new one.
                repeat(4) { index ->
                    val old = mapOf(1 to weekly(8), 2 to weekly(8, OLD + 100.days))
                    val dates = weekly(6, START_OF_DAY + (100 + index * 10).days)
                    val version = add(old + (3 to dates), includesMissing = true)
                    site.publishShow(version, "S01", OLD + 90.days, episodes = 8)
                    repeat(8) { site.publishShow(version, episode(2, it + 1), OLD + 200.days) }
                    publishSeason(version, 3, dates)
                    expected[version] = namesOf(1, 8) + namesOf(2, 8) + namesOf(3, 6)
                }
                // Seasons that come at once.
                repeat(2) { index ->
                    val dates = List(8) { START_OF_DAY + (60 + index * 140).days }
                    val version = add(mapOf(1 to dates))
                    publishSeason(version, 1, dates)
                    expected[version] = namesOf(1, 8)
                }
                // One that comes daily.
                val days = List(100) { START_OF_DAY + (120 + it).days }
                val daily = add(mapOf(1 to days), numbering = ReleaseNumbering.DAILY)
                for (airsAt in days) {
                    site.publishShow(
                        daily,
                        airsAt
                            .toLocalDateTime(TimeZone.UTC)
                            .date
                            .toString()
                            .replace('-', '.'),
                        airsAt + 3.hours,
                    )
                }
                expected[daily] = namesOf(1, 100)
                // Only new episodes are wanted.
                val onlyNew = List(2) { index ->
                    val dates = weekly(5, START_OF_DAY + (30 + index * 30).days)
                    val version = add(mapOf(1 to weekly(10), 2 to dates))
                    site.publishShow(version, "S01", OLD + 90.days, episodes = 10)
                    publishSeason(version, 2, dates)
                    version.also { expected[it] = namesOf(2, 5) }
                }
                val airing = weekly(8, START_OF_DAY + 10.days)
                val thinnedOut = add(mapOf(1 to airing))
                publishSeason(thinnedOut, 1, airing)
                expected[thinnedOut] = namesOf(1, 8)
                site.publishShow(thinnedOut, "S01", START_OF_DAY + 150.days, episodes = 8, group = "OTHER")
                val shared = add(mapOf(1 to weekly(6)), includesMissing = true)
                val own = MetadataId("${shared.metadataId}-s1e3")
                addFileOfPerson(own)
                site.publishShow(shared, "S01", OLD + 90.days, episodes = 6)
                expected[shared] = namesOf(1, 6) - "s1e3"
                val absolute = weekly(6, START_OF_DAY + 40.days)
                val anime = add(mapOf(1 to weekly(4), 2 to absolute), numbering = ReleaseNumbering.ABSOLUTE)
                absolute.forEachIndexed { index, airsAt ->
                    val number = "${index + 5}".padStart(2, '0')
                    val title = "[Foxes] ${nameOf(anime).replace('.', ' ')} - $number [WEB-DL 1080p]"
                    site.publishShow(title, airsAt + 3.hours, category = ReleaseCategory.ANIME)
                }
                expected[anime] = namesOf(2, 6)
                expected.size shouldBe 30

                val movies = List(60) { index ->
                    val availableAt = START_OF_DAY + (index * 6).days
                    // The movies were in the cinemas in the year before.
                    site.publish("Common.Movie.$index.2026.1080p.WEB-DL.x264-GROUP", 100_000 + index, availableAt + 3.hours)
                    base.addMovie("movie$index", "Common Movie $index", availableAt)
                }

                live(5)
                for (version in onlyNew) findSuggested(version) shouldBe namesOf(1, 10).toSet()
                live(85)
                deleteFile(MetadataId("${thinnedOut.metadataId}-s1e2"))
                live(275)

                for ((version, episodes) in expected) {
                    withClue(nameOf(version)) { findDownloaded(version) shouldContainExactlyInAnyOrder episodes }
                }
                items(thinnedOut).getValue("s1e2").fileState shouldBe WantedFileState.GONE
                val downloads = base.findDownloads()
                downloads.count { it.state == AcquisitionState.FAILED } shouldBe 6
                downloads.filter { it.metadataId in movies.map { movie -> movie.metadataId } } shouldHaveSize 60
                // Everything new is there within two days, and what was wrong at first within a week.
                for ((version, _) in expected) {
                    val items = items(version)
                    for (download in findDownloads(version).filter { it.state != AcquisitionState.FAILED }) {
                        val airsAt = findEpisodes(download).mapNotNull { items.getValue(it).availableAt }.max()
                        if (airsAt < START_OF_DAY) continue
                        withClue(download.releaseTitle) { download.createdAt - airsAt shouldBeLessThanOrEqualTo 7.days }
                    }
                }
                downloads.last().createdAt - START_OF_DAY shouldBeGreaterThan 300.days
            }
        }

        test("a month in which 20 shows and 30 movies are found by the feeds, among many others") {
            simulation().run {
                base.checkInterval = 1.days
                loadTime = 1.minutes
                val site = addSite()
                site.publishOthers(2_000, 20.minutes)
                val shows = List(20) { index ->
                    val dates = weekly(4, START_OF_DAY + (1 + index % 7).days)
                    val version = addShow("show$index", "Common Show ${'A' + index}", mapOf(1 to dates))
                    dates.forEachIndexed { number, airsAt -> site.publishShow(version, episode(1, number + 1), airsAt + 3.hours) }
                    version to dates
                }
                val movies = List(30) { index ->
                    val availableAt = START_OF_DAY + (1 + index).days
                    site.publish("Common.Movie.$index.2026.1080p.WEB-DL.x264-GROUP", 100_000 + index, availableAt + 13.hours)
                    base.addMovie("movie$index", "Common Movie $index", availableAt)
                }
                live(31)
                for ((version, dates) in shows) {
                    findDownloaded(version) shouldBe List(4) { "s1e${it + 1}" }
                    findDownloads(version).zip(dates) { download, airsAt ->
                        // Long before the first planned search.
                        download.createdAt - (airsAt + 3.hours) shouldBeLessThanOrEqualTo 1.hours
                        download.startedBy shouldBe AcquisitionStart.FEED
                    }
                }
                movies.count { it.metadataId in base.findDownloads().map { download -> download.metadataId } } shouldBe 30
            }
        }

        test("nothing starts before the order of the sites is known, and then at once") {
            simulation().run {
                val site = addSite()
                base.orders.isAvailable = false
                val airsAt = START_OF_DAY + 1.days
                val version = addShow("show", "Patient Show", mapOf(1 to listOf(airsAt)))
                site.publishShow(version, episode(1, 1), airsAt + 2.hours)
                live(2)
                findDownloads(version).shouldBeEmpty()
                val stored = base.storedDao.findAll().single()
                stored.purpose shouldBe StoredSearchPurpose.WAITING
                stored.chosenBy.shouldNotBeNull()
                base.orders.isAvailable = true
                live(1)
                findDownloaded(version) shouldBe listOf("s1e1")
                ReleaseOrderDao(db)
                    .find(version.metadataId)
                    .shouldNotBeNull()
                    .orderId
                    .shouldBeNull()
            }
        }
    })

/** Those of a service whose site order has the episodes at these [places]. */
private fun createOrders(
    showId: RemoteId,
    places: List<Pair<Int, Int>>,
): ProviderOrders {
    val own = (1..2).flatMap { season -> (1..4).map { season to it } }

    fun create(
        id: String,
        source: String,
        numbers: List<Pair<Int, Int>>,
    ) = ProviderOrder(
        id = id,
        name = id,
        kind = EpisodeOrderKind.AIRED,
        source = source,
        seasonCount = 2,
        episodeCount = numbers.size,
        episodes = numbers.zip(own) { (season, number), (ownSeason, ownNumber) ->
            ProviderOrderEpisode(season, number, RemoteId("$showId-$ownSeason-$ownNumber"))
        },
    )

    return ProviderOrders(default = create("default", "tmdb", own), others = listOf(create("sites", "tvdb", places)))
}
