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
package anystream.acquisition.policy

import anystream.acquisition.automation.AutomationFixture
import anystream.acquisition.automation.RIVER_1080
import anystream.acquisition.automation.START_OF_DAY
import anystream.acquisition.automation.ShowSimulation
import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.item
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.wanted.SeasonGroups
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.SeenReleaseDao
import anystream.db.TEST_PROFILE
import anystream.db.TitleSearchDao
import anystream.db.bindTestDatabase
import anystream.db.createReleaseSearch
import anystream.db.createReleaseSearchResult
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.SeasonGroupRow
import anystream.models.WantedVersionRow
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private val DATES = List(2) { START_OF_DAY + (1 + it * 7).days }
private val PICTURE = item(PolicyType.PICTURE, "1080p", "720p", missing = PolicyMissing.REPLACE_LATER)
private val GROUP = item(PolicyType.GROUP_BEFORE, "same", "other", points = 5, missing = PolicyMissing.REPLACE_LATER)
private val FOLLOWING = ReleasePolicy(listOf(PICTURE, GROUP))

/** What people see of a policy before it's stored, for a show whose first episode came from FOX and the second one from OWL. */
class PolicySeasonGroupsTest :
    FunSpec({
        val db by bindTestDatabase()

        class Fixture(
            val show: ShowSimulation,
            val version: WantedVersionRow,
        ) {
            private val base = show.base
            private val wanted = base.tracking.wantedDao
            private val profiles = QualityProfileDao(db)
            private val groups = SeasonGroups(base.seasonGroupDao, wanted)
            private val previews = PolicyPreviews(
                seenDao = SeenReleaseDao(db),
                metadataDao = MetadataDao(db),
                searchDao = TitleSearchDao(db),
                profileDao = profiles,
                providers = base.providers,
                wantedDao = wanted,
                seasonGroups = groups,
                clock = base.clock,
            )
            private val effects = PolicyEffects(
                wantedDao = wanted,
                itemDao = base.itemDao,
                releaseDao = MediaLinkReleaseDao(db),
                searchDao = TitleSearchDao(db),
                metadataDao = MetadataDao(db),
                seasonGroups = groups,
                clock = base.clock,
            )

            /** The percent of each release of the second episode, by its group. */
            suspend fun preview(policy: ReleasePolicy = FOLLOWING): Map<String?, Int> {
                val preview = previews.find(policy, MetadataId("show-s1e2"), PreviewKind.ALL_SHOWS, ContentAccess.All)
                preview.title.shouldNotBeNull()
                return preview.releases.associate { it.group to it.score.percent }
            }

            suspend fun countReplaced(policy: ReleasePolicy = FOLLOWING): Int =
                effects.find(profiles.find(TEST_PROFILE).shouldNotBeNull().toProfile(), policy, ContentAccess.All).fileCount

            suspend fun choose(
                group: String,
                order: String = "",
            ) = base.seasonGroupDao.choose(SeasonGroupRow(version.id, 1, order, group, isChosen = true, episodeId = null, show.now))
        }

        suspend fun prepare(): Fixture {
            val profiles = QualityProfileDao(db)
            val profile = profiles.find(TEST_PROFILE).shouldNotBeNull().toProfile()
            profiles.save(profile.withPolicy(FOLLOWING, savedAt = null).toRow())
            val show = ShowSimulation(db).setUp()
            val site = show.addSite(hasLatest = false)
            val version = show.addShow("show", "Weekly Show", mapOf(1 to DATES))
            with(show) {
                site.publishShow(version, "S01E01", DATES[0] + 2.hours, group = "FOX")
                site.publishShow(version, "S01E02", DATES[1] + 2.hours, group = "OWL")
            }
            show.base.advanceTo(DATES[1] + 1.days)
            show.findDownloads(version).size shouldBe 2
            val search = createReleaseSearch(ReleaseSearchId("search"), version).copy(itemIds = listOf(MetadataId("show-s1e2")))
            val results = listOf("OWL", "FOX").mapIndexed { index, group ->
                createReleaseSearchResult(search.id, index).copy(releaseTitle = "Weekly.Show.S01E02.1080p.WEB-DL.x264-$group")
            }
            show.base.searchDao.save(search, results)
            return Fixture(show, version)
        }

        /** With a file in 720p. */
        suspend fun prepareMovie(duration: Duration?): Fixture {
            val show = ShowSimulation(db).setUp()
            val version = show.base.addMovie()
            show.base.addForeignFile(version, "Quiet.River.2026.720p.WEB-DL.x264-OLD", duration = duration)
            return Fixture(show, version)
        }

        test("releases are rated with the group that the season really has") {
            prepare().run {
                preview() shouldBe mapOf("FOX" to 100, "OWL" to 67)
                choose("OWL")
                preview() shouldBe mapOf("OWL" to 100, "FOX" to 67)
                // Only counts while the show has that order.
                choose("FOX", order = "dvd")
                preview() shouldBe mapOf("OWL" to 100, "FOX" to 67)
                preview(ReleasePolicy(listOf(PICTURE))) shouldBe mapOf("OWL" to 100, "FOX" to 100)
            }
        }

        test("a release counts as it is at its best site, whose name is known while it's off") {
            val base = AutomationFixture(db)
            val version = base.addMovie()
            listOf("first", "second").forEach { base.addSite(it) }
            base.providerDao.save(
                base.providerDao
                    .find(ReleaseProviderId("second"))
                    .shouldNotBeNull()
                    .copy(isEnabled = false),
            )
            val search = createReleaseSearch(ReleaseSearchId("search"), version)
            val results = listOf("first" to 1.0, "second" to 0.0).mapIndexed { index, (site, factor) ->
                createReleaseSearchResult(search.id, index)
                    .copy(releaseTitle = RIVER_1080, providerId = ReleaseProviderId(site), downloadFactor = factor)
            }
            base.searchDao.save(search, results)
            val previews = PolicyPreviews(
                seenDao = SeenReleaseDao(db),
                metadataDao = MetadataDao(db),
                searchDao = TitleSearchDao(db),
                profileDao = QualityProfileDao(db),
                providers = base.providers,
                wantedDao = base.tracking.wantedDao,
                seasonGroups = SeasonGroups(base.seasonGroupDao, base.tracking.wantedDao),
                clock = base.clock,
            )
            val policy = ReleasePolicy(listOf(item(PolicyType.FREELEECH, "yes", "no"), item(PolicyType.SITE, "second")))
            val release = previews
                .find(policy, version.metadataId, PreviewKind.MOVIES, ContentAccess.All)
                .releases
                .single()
            release.score.percent shouldBe 100
            release.score.parts
                .single { it.type == PolicyType.SITE }
                .value shouldBe "Site second"
        }

        for (duration in listOf(100.minutes, 111.minutes, null)) {
            test("a file that the server didn't download only counts when it can really go, with a length of $duration") {
                val policy = ReleasePolicy(listOf(PICTURE))
                prepareMovie(duration).run {
                    countReplaced(policy) shouldBe 0
                    show.base.tracking.wantedDao
                        .setReplacesOwnFiles(version.metadataId, true, show.now)
                    countReplaced(policy) shouldBe if (duration == 100.minutes) 1 else 0
                }
            }
        }

        test("a stand-in counts as a file that can be replaced, but not what is from before") {
            prepare().run {
                countReplaced() shouldBe 1
                countReplaced(ReleasePolicy(listOf(PICTURE))) shouldBe 0
                choose("LYNX")
                countReplaced() shouldBe 0
                show.base.itemDao.updateAll(version.id) { it.copy(replaceRequestedAt = show.now) }
                countReplaced() shouldBe 2
            }
        }
    })
