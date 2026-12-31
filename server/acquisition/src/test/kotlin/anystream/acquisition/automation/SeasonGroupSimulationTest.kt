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

import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.item
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.db.QualityProfileDao
import anystream.db.TEST_PROFILE
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionReason
import anystream.models.SeasonGroupRow
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private fun weekly(
    count: Int,
    from: Instant = START_OF_DAY + 1.days,
): List<Instant> = List(count) { from + (it * 7).days }

private val PICTURE = item(PolicyType.PICTURE, "1080p", "720p", missing = PolicyMissing.REPLACE_LATER)
private val GROUP = item(PolicyType.GROUP_BEFORE, "same", "other", points = 5, missing = PolicyMissing.WAIT)

/** Weeks of a show whose policy prefers the same release group every week. */
class SeasonGroupSimulationTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun simulation(
            vararg items: PolicyItem = arrayOf(PICTURE, GROUP),
            waitMinutes: Int = 60,
        ): ShowSimulation {
            val profiles = QualityProfileDao(db)
            val profile = profiles.find(TEST_PROFILE).shouldNotBeNull().toProfile()
            profiles.save(profile.withPolicy(ReleasePolicy(items.toList(), waitMinutes), savedAt = null).toRow())
            return ShowSimulation(db).setUp()
        }

        /** The group of each download, like `1:FOX`. */
        suspend fun ShowSimulation.groups(version: WantedVersionRow): List<String> =
            findDownloads(version).map { "${findEpisodes(it).single().substringAfterLast('e')}:${it.releaseTitle.substringAfterLast('-')}" }

        suspend fun ShowSimulation.followed(version: WantedVersionRow): Map<Int, String> =
            base.seasonGroupDao.findAll(listOf(version.id)).associate { it.season to it.releaseGroup }

        fun TimelineSite.searches() = findRequests(SiteRequestKind.SEARCH)

        test("the group of the first episode is preferred in all weeks, and a release of it that is only a bit late is waited for") {
            simulation().run {
                val site = addSite()
                val dates = weekly(4)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                site.publishShow(version, "S01E01", dates[0] + 2.hours, group = "FOX")
                dates.drop(1).forEachIndexed { index, airsAt ->
                    site.publishShow(version, "S01E0${index + 2}", airsAt + 2.hours, group = "OWL")
                    site.publishShow(version, "S01E0${index + 2}", airsAt + 2.hours + 30.minutes, group = "FOX")
                }
                live(30)
                groups(version) shouldBe listOf("1:FOX", "2:FOX", "3:FOX", "4:FOX")
                followed(version) shouldBe mapOf(1 to "FOX")
            }
        }

        for (hasLatest in listOf(true, false)) {
            val way = if (hasLatest) "the newest releases" else "searches"
            test("a stand-in is replaced exactly once when the group comes days later, with $way") {
                simulation().run {
                    val site = addSite(hasLatest = hasLatest)
                    val dates = weekly(3)
                    val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                    dates.forEachIndexed { index, airsAt ->
                        val isLate = index == 1
                        if (isLate) site.publishShow(version, "S01E02", airsAt + 2.hours, group = "OWL")
                        site.publishShow(version, "S01E0${index + 1}", airsAt + if (isLate) 4.days else 2.hours, group = "FOX")
                        site.publishShow(version, "S01E0${index + 1}", airsAt + 5.days, group = "LYNX")
                    }
                    live(60)
                    // A search can find it after the next episode was downloaded.
                    groups(version).sorted() shouldBe listOf("1:FOX", "2:FOX", "2:OWL", "3:FOX")
                    if (hasLatest) groups(version).last() shouldBe "3:FOX"
                    followed(version) shouldBe mapOf(1 to "FOX")
                    items(version).values.map { it.fileState }.toSet() shouldBe setOf(WantedFileState.COMPLETE)
                    items(version).values.mapNotNull { it.improvesUntil }.shouldBeEmpty()
                }
            }
        }

        test("a release of the group that appeared while the stand-in was loading replaces it without a search") {
            simulation().run {
                loadTime = 3.hours
                val site = addSite()
                val dates = weekly(2)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                site.publishShow(version, "S01E01", dates[0] + 2.hours, group = "FOX")
                site.publishShow(version, "S01E02", dates[1] + 2.hours, group = "OWL")
                site.publishShow(version, "S01E02", dates[1] + 4.hours, group = "FOX")
                base.advanceTo(dates[1] + 5.hours)
                groups(version) shouldBe listOf("1:FOX", "2:OWL")
                val searches = site.searches().size
                base.advanceTo(dates[1] + 6.hours + 50.minutes)
                groups(version) shouldBe listOf("1:FOX", "2:OWL", "2:FOX")
                site.searches().size shouldBe searches
            }
        }

        test("of several releases of the group, the one like the episodes before is taken") {
            simulation().run {
                val site = addSite()
                val dates = weekly(2)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                site.publishShow(version, "S01E01", dates[0] + 2.hours, group = "FOX")
                val names = listOf("x265", "x264", "AV1").map { "Weekly.Show.S01E02.1080p.WEB-DL.$it-FOX" }
                names.forEach { site.publishShow(it, dates[1] + 2.hours) }
                live(20)
                findDownloads(version).map { it.releaseTitle }.drop(1) shouldBe listOf("Weekly.Show.S01E02.1080p.WEB-DL.x264-FOX")
            }
        }

        test("a group that never comes is looked for with few searches, until the days of the policy are over") {
            simulation().run {
                val site = addSite(hasLatest = false)
                val dates = weekly(2)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                site.publishShow(version, "S01E01", dates[0] + 2.hours, group = "FOX")
                site.publishShow(version, "S01E02", dates[1] + 2.hours, group = "OWL")
                live(10)
                val before = site.searches().size
                live(20)
                items(version).getValue("s1e2").run {
                    fileState shouldBe WantedFileState.BELOW_TARGET
                    improvesUntil.shouldNotBeNull()
                }
                live(15)
                groups(version) shouldBe listOf("1:FOX", "2:OWL")
                followed(version) shouldBe mapOf(1 to "FOX")
                items(version).getValue("s1e2").run {
                    fileState shouldBe WantedFileState.COMPLETE
                    improvesUntil.shouldBeNull()
                    nextSearchAt.shouldBeNull()
                }
                withClue("searches") { site.searches().size - before shouldBeLessThanOrEqualTo 7 }
                val after = site.searches().size
                live(40)
                site.searches().size shouldBe after
            }
        }

        test("a group that stopped is followed by the best other one, and what was finished stays") {
            simulation().run {
                val site = addSite()
                val dates = weekly(7)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                dates.forEachIndexed { index, airsAt ->
                    val name = "S01E0${index + 1}"
                    if (index < 2) site.publishShow(version, name, airsAt + 2.hours, group = "FOX")
                    if (index >= 1) site.publishShow(version, name, airsAt + 3.hours, group = "OWL")
                    if (index >= 5) site.publishShow(version, name, airsAt + 2.hours + 30.minutes, group = "LYNX")
                }
                live(95)
                followed(version) shouldBe mapOf(1 to "OWL")
                groups(version) shouldBe listOf("1:FOX", "2:FOX", "3:OWL", "4:OWL", "5:OWL", "6:OWL", "7:OWL")
            }
        }

        test("a new season waits for the group of the one before") {
            simulation().run {
                val site = addSite()
                val dates = weekly(2)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates.take(1), 2 to dates.drop(1)))
                site.publishShow(version, "S01E01", dates[0] + 2.hours, group = "FOX")
                site.publishShow(version, "S02E01", dates[1] + 2.hours, group = "OWL")
                site.publishShow(version, "S02E01", dates[1] + 2.hours + 40.minutes, group = "FOX")
                live(12)
                groups(version) shouldBe listOf("1:FOX", "1:FOX")
                followed(version) shouldBe mapOf(1 to "FOX", 2 to "FOX")
            }
        }

        test("a release of the group with a worse picture doesn't replace the stand-in") {
            simulation().run {
                val site = addSite()
                val dates = weekly(2)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                site.publishShow(version, "S01E01", dates[0] + 2.hours, group = "FOX")
                site.publishShow(version, "S01E02", dates[1] + 2.hours, group = "OWL")
                site.publishShow(version, "S01E02", dates[1] + 1.days, quality = "720p", group = "FOX")
                live(30)
                groups(version) shouldBe listOf("1:FOX", "2:OWL")
            }
        }

        test("a stand-in stays when the release of the group doesn't work, and that one isn't tried again") {
            simulation().run {
                val site = addSite()
                val dates = weekly(2)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                site.publishShow(version, "S01E01", dates[0] + 2.hours, group = "FOX")
                site.publishShow(version, "S01E02", dates[1] + 2.hours, group = "OWL")
                site.publishShow(version, "S01E02", dates[1] + 2.days, group = "FOX")
                findProblem = { if ("E02" in it.releaseTitle && it.releaseTitle.endsWith("FOX")) AcquisitionReason.WRONG_QUALITY else null }
                live(45)
                groups(version) shouldBe listOf("1:FOX", "2:OWL", "2:FOX")
            }
        }

        test("a pack of another group doesn't replace the episodes, but the group's own releases go before it") {
            simulation().run {
                val site = addSite()
                val dates = weekly(3)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                dates.forEachIndexed { index, airsAt -> site.publishShow(version, "S01E0${index + 1}", airsAt + 2.hours, group = "FOX") }
                site.publishShow(version, "S01", dates.last() + 2.days, episodes = 3, group = "OWL")
                site.publishShow(version, "S01", dates.last() + 3.days, episodes = 3, group = "FOX")
                live(40)
                groups(version) shouldBe listOf("1:FOX", "2:FOX", "3:FOX")
            }
        }

        test("another choice of a person counts from the next episode on, and is never changed by the server") {
            simulation().run {
                val site = addSite()
                val dates = weekly(6)
                val version = addShow("show", "Weekly Show", mapOf(1 to dates))
                dates.forEachIndexed { index, airsAt ->
                    site.publishShow(version, "S01E0${index + 1}", airsAt + 2.hours, group = "FOX")
                    if (index < 3) site.publishShow(version, "S01E0${index + 1}", airsAt + 2.hours + 30.minutes, group = "OWL")
                }
                live(5)
                base.seasonGroupDao.choose(SeasonGroupRow(version.id, 1, "", "owl", isChosen = true, episodeId = null, updatedAt = now))
                refresh(version.metadataId)
                live(80)
                groups(version) shouldBe listOf("1:FOX", "2:OWL", "3:OWL", "4:FOX", "5:FOX", "6:FOX")
                followed(version) shouldBe mapOf(1 to "owl")
            }
        }

        test("episodes of other groups are replaced once when a person asks for it, a few at a time") {
            simulation().run {
                val site = addSite(hasLatest = false)
                val dates = weekly(6, START_OF_DAY - 100.days)
                val version = addShow("show", "Old Show", mapOf(1 to dates), includesMissing = true)
                dates.forEachIndexed { index, airsAt -> site.publishShow(version, "S01E0${index + 1}", airsAt + 2.hours, group = "OWL") }
                live(5)
                findDownloads(version) shouldHaveSize 6
                dates.indices.forEach { site.publishShow(version, "S01E0${it + 1}", now, group = "FOX") }
                base.seasonGroupDao.choose(SeasonGroupRow(version.id, 1, "", "FOX", isChosen = true, episodeId = null, updatedAt = now))
                refresh(version.metadataId)
                live(20)
                // Nothing happens with the present files before somebody asks for it.
                findDownloads(version) shouldHaveSize 6
                base.itemDao.updateAll(version.id) { it.copy(replaceRequestedAt = now) }
                refresh(version.metadataId)
                live(20)
                groups(version).drop(6).sorted() shouldContainExactly List(6) { "${it + 1}:FOX" }
                items(version).values.map { it.fileState }.toSet() shouldBe setOf(WantedFileState.COMPLETE)
                val searches = site.searches().size
                live(40)
                findDownloads(version) shouldHaveSize 12
                site.searches().size shouldBe searches
            }
        }
    })
