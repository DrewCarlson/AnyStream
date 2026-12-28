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
package anystream.acquisition.migration

import anystream.acquisition.wanted.EpisodeMonitoring
import anystream.acquisition.wanted.EpisodeOfShow
import anystream.acquisition.wanted.MonitoringChoices
import anystream.models.MetadataId
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private val now = Instant.parse("2026-06-15T12:00:00Z")

private fun episode(
    season: Int,
    number: Int,
    isMonitored: Boolean?,
    airsInDays: Int? = -100,
    isUnclear: Boolean = false,
) = EpisodeToMonitor(
    id = MetadataId("s${season}e$number"),
    season = season,
    airsAt = airsInDays?.let { now + it.days },
    isMonitored = isMonitored,
    isUnclear = isUnclear,
)

private fun show(
    seasons: Map<Int, Boolean>,
    newItems: String? = "all",
) = SonarrShow(
    id = 1,
    title = "Show",
    qualityProfileId = 1,
    monitored = true,
    monitorNewItems = newItems,
    seasons = seasons.map { (number, isMonitored) -> SonarrSeason(number, isMonitored) },
)

private fun there(
    season: Int,
    number: Int,
    airDate: String? = null,
) = SonarrEpisode(id = season * 100 + number, seasonNumber = season, episodeNumber = number, airDate = airDate)

class SonarrMonitoringTest :
    FunSpec({
        test("a show with everything on only has a rule") {
            val episodes = listOf(episode(0, 1, false), episode(1, 1, true), episode(1, 2, true), episode(2, 1, true, airsInDays = 30))
            translateMonitoring(episodes, mapOf(1 to true, 2 to true), monitorsNewSeasons = true, now = now).run {
                rule shouldBe MonitoringRule.ALL
                seasons.shouldBeEmpty()
                this.episodes.shouldBeEmpty()
            }
        }

        test("the rule follows the new seasons and whether old episodes are off") {
            fun findRule(
                isOldOn: Boolean,
                monitorsNew: Boolean,
            ) = translateMonitoring(listOf(episode(1, 1, isOldOn), episode(1, 2, true)), mapOf(1 to true), monitorsNew, now).rule

            findRule(isOldOn = true, monitorsNew = true) shouldBe MonitoringRule.ALL
            findRule(isOldOn = false, monitorsNew = true) shouldBe MonitoringRule.NEW
            findRule(isOldOn = true, monitorsNew = false) shouldBe MonitoringRule.NONE
        }

        test("what isn't certain or not there stays off") {
            val result = translateMonitoring(
                episodes = listOf(
                    episode(1, 1, true),
                    episode(1, 2, true, isUnclear = true),
                    episode(1, 3, null),
                    episode(1, 4, null, airsInDays = 10),
                    episode(1, 5, null, airsInDays = 10, isUnclear = true),
                    episode(0, 1, null),
                ),
                seasons = mapOf(1 to true),
                monitorsNewSeasons = true,
                now = now,
            )
            result.rule shouldBe MonitoringRule.ALL
            result.episodes shouldBe listOf("s1e2", "s1e3", "s1e5").associate { MetadataId(it) to false }
        }

        test("the time of the rule stays when a show is imported again") {
            val before = now - 40.days
            translateMonitoring(listOf(episode(1, 1, false)), emptyMap(), true, now, before).ruleSetAt shouldBe before
            translateMonitoring(listOf(episode(1, 1, false)), emptyMap(), true, now).ruleSetAt shouldBe now
        }

        test("the season of the newest episode decides for a season") {
            val show = show(mapOf(0 to true, 1 to false, 2 to true, 7 to false, 8 to true))
            val matched = listOf(
                0 to there(0, 1),
                1 to there(1, 20, "2020-01-01"),
                1 to there(2, 1, "2021-01-01"),
            )
            show.findSeasonValues(matched) shouldBe mapOf(1 to true, 7 to false)
        }

        test("without a value for new seasons, the newest one counts") {
            show(mapOf(0 to false, 1 to false, 2 to true), newItems = null).monitorsNewSeasons shouldBe true
            show(mapOf(1 to true, 2 to false), newItems = null).monitorsNewSeasons shouldBe false
            show(mapOf(1 to true), newItems = "none").monitorsNewSeasons shouldBe false
            show(mapOf(1 to false), newItems = "all").monitorsNewSeasons shouldBe true
        }

        test("the same episodes are monitored as in Sonarr") {
            repeat(500) { seed ->
                val random = Random(seed)
                val episodes = (0..random.nextInt(1, 6)).flatMap { season ->
                    (1..random.nextInt(1, 12)).map { number ->
                        episode(
                            season = season,
                            number = number,
                            isMonitored = random.nextBoolean().takeIf { random.nextInt(10) > 0 },
                            airsInDays = random.nextInt(-900, 100).takeIf { random.nextInt(10) > 0 },
                            isUnclear = random.nextInt(10) == 0,
                        )
                    }
                }
                val seasons = (1..6).filter { random.nextBoolean() }.associateWith { random.nextBoolean() }
                val ruleSetAt = (now - 300.days).takeIf { random.nextBoolean() }
                val result = translateMonitoring(episodes, seasons, random.nextBoolean(), now, ruleSetAt)
                val choices = MonitoringChoices(
                    rule = result.rule,
                    ruleSetAt = result.ruleSetAt,
                    order = null,
                    seasons = result.seasons.map { (season, isMonitored) ->
                        MonitoredSeasonRow(MetadataId("show"), season, "", isMonitored = isMonitored, chosenAt = now)
                    },
                    episodes = result.episodes,
                )
                for (episode in episodes) {
                    withClue("$seed: ${episode.id}") {
                        val isMonitored = EpisodeMonitoring
                            .decide(EpisodeOfShow(episode.id, episode.season, episode.airsAt), choices)
                            .isMonitored
                        val hasAired = episode.airsAt != null && episode.airsAt <= now
                        when {
                            episode.isUnclear -> isMonitored shouldBe false
                            episode.isMonitored != null -> isMonitored shouldBe episode.isMonitored
                            hasAired -> isMonitored shouldBe false
                            else -> Unit
                        }
                    }
                }
            }
        }
    })
