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
package anystream.service.imports.programs

import anystream.acquisition.migration.EpisodeToMonitor
import anystream.acquisition.migration.ShowMonitoring
import anystream.acquisition.migration.ValueChange
import anystream.acquisition.wanted.EpisodeMonitoring
import anystream.acquisition.wanted.EpisodeOfShow
import anystream.acquisition.wanted.MonitoringChoices
import anystream.db.StoredChoices
import anystream.models.MetadataId
import anystream.models.MonitoredEpisodeRow
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private val NOW = Instant.parse("2020-06-01T00:00:00Z")
private val SHOW = MetadataId("show")
private val PERSON = UserId("person")

private fun id(number: Int) = MetadataId("episode-$number")

private fun episode(
    number: Int,
    isMonitored: Boolean?,
    isUnclear: Boolean = false,
    season: Int = 1,
    airsAt: Instant? = NOW - 300.days + number.days,
) = EpisodeToMonitor(id(number), season, airsAt, isMonitored, isUnclear)

private fun remote(
    vararg episodes: EpisodeToMonitor,
    seasons: Map<Int, Boolean> = mapOf(1 to true),
    monitorsNewSeasons: Boolean = true,
) = RemoteMonitoring(episodes.toList(), seasons, monitorsNewSeasons)

/** What the server has after it was stored. [own] are the choices of a person for single episodes. */
private fun ShowMonitoring.toPresent(own: Map<Int, Boolean> = emptyMap()): PresentMonitoring {
    val ownRows = own.map { (number, isMonitored) -> MonitoredEpisodeRow(id(number), SHOW, isMonitored, NOW, PERSON) }
    val ownIds = ownRows.map { it.episodeId }
    return PresentMonitoring(
        isWanted = true,
        rule = rule,
        ruleSetAt = ruleSetAt,
        order = "",
        choices = StoredChoices(
            seasons = seasons.map { (season, isMonitored) -> MonitoredSeasonRow(SHOW, season, "", isMonitored, NOW) },
            episodes = ownRows + episodes
                .filterKeys { it !in ownIds }
                .map { (id, isMonitored) -> MonitoredEpisodeRow(id, SHOW, isMonitored, NOW) },
        ),
    )
}

private val NOTHING = PresentMonitoring(isWanted = false, rule = null, ruleSetAt = null, order = "", choices = StoredChoices())

private fun PresentMonitoring.find(remote: RemoteMonitoring): Set<MetadataId> {
    val all = MonitoringChoices(rule, ruleSetAt, null, choices.seasons, choices.episodes.associate { it.episodeId to it.isMonitored })
    return remote.episodes
        .filter { EpisodeMonitoring.decide(EpisodeOfShow(it.id, it.season, it.airsAt), all).isMonitored }
        .mapTo(mutableSetOf()) { it.id }
}

class MonitoringMergeTest :
    FunSpec({
        /** Imports [before], and then [after] with what a person has chosen in between. */
        fun merge(
            before: RemoteMonitoring,
            after: RemoteMonitoring,
            own: Map<Int, Boolean> = emptyMap(),
        ): Pair<MergedMonitoring, Set<MetadataId>> {
            val first = before.merge(null, NOTHING, NOW)
            val target = first.target.shouldNotBeNull()
            val present = target.toPresent(own)
            val second = after.merge(first.known, present, NOW + 1.days)
            return second to (second.target?.toPresent(own) ?: present).find(after)
        }

        fun MergedMonitoring.changeOf(number: Int): ValueChange? = episodes[id(number)]?.change

        test("each episode is compared by itself") {
            val before = remote(episode(1, true), episode(2, true), episode(3, false), episode(4, true))
            val (same, all) = merge(before, before)
            same.target.shouldBeNull()
            all shouldBe setOf(id(1), id(2), id(4))

            // 1 is turned off there and 3 on. 4 is turned off here.
            val changed = remote(episode(1, false), episode(2, true), episode(3, true), episode(4, true))
            val (merged, monitored) = merge(before, changed, own = mapOf(4 to false))
            merged.changeOf(1) shouldBe ValueChange.THERE
            merged.changeOf(2) shouldBe ValueChange.NONE
            merged.changeOf(3) shouldBe ValueChange.THERE
            merged.changeOf(4) shouldBe ValueChange.HERE
            monitored shouldBe setOf(id(2), id(3))
        }

        test("what a person has chosen stays, also when it's the same as before") {
            val before = remote(episode(1, true), episode(2, true))
            val (merged, monitored) = merge(before, remote(episode(1, false), episode(2, true)), own = mapOf(1 to true))
            merged.changeOf(1) shouldBe ValueChange.BOTH
            merged.target.shouldBeNull()
            monitored shouldBe setOf(id(1), id(2))

            val (agreed, off) = merge(before, remote(episode(1, false), episode(2, true)), own = mapOf(1 to false))
            agreed.changeOf(1) shouldBe ValueChange.NONE
            off shouldBe setOf(id(2))
        }

        test("an episode that is certain now follows the program, as only the import had turned it off") {
            val before = remote(episode(1, true), episode(2, null, isUnclear = true), episode(3, null))
            val (_, unchanged) = merge(before, before)
            unchanged shouldBe setOf(id(1))
            val (merged, monitored) = merge(before, remote(episode(1, true), episode(2, true), episode(3, true)))
            merged.changeOf(2) shouldBe ValueChange.THERE
            merged.changeOf(3) shouldBe ValueChange.THERE
            monitored shouldBe setOf(id(1), id(2), id(3))
        }

        test("episodes that came later follow the rule unless the program says something else") {
            val before = remote(episode(1, true))
            val (same, all) = merge(before, remote(episode(1, true), episode(2, true)))
            same.target.shouldBeNull()
            all shouldBe setOf(id(1), id(2))
            val (merged, monitored) = merge(before, remote(episode(1, true), episode(2, false)))
            merged.changeOf(2) shouldBe ValueChange.THERE
            monitored shouldBe setOf(id(1))
            // Nobody has chosen an old one that the program doesn't have.
            merge(before, remote(episode(1, true), episode(2, null))).second shouldBe setOf(id(1))
        }

        test("a season or the rule doesn't change the present episodes") {
            val episodes = arrayOf(episode(1, true), episode(2, false), episode(3, true, airsAt = NOW + 100.days))
            val monitored = setOf(id(1), id(3))
            val (season, first) = merge(remote(*episodes), remote(*episodes, seasons = mapOf(1 to false)))
            season.seasons shouldBe mapOf(1 to ValueChange.THERE)
            season.target
                .shouldNotBeNull()
                .seasons shouldBe mapOf(1 to false)
            first shouldBe monitored
            val (rule, second) = merge(remote(*episodes), remote(*episodes, monitorsNewSeasons = false))
            rule.rule.change shouldBe ValueChange.THERE
            rule.target?.rule shouldBe MonitoringRule.NONE
            second shouldBe monitored
        }

        test("the choices of a show that isn't wanted anymore mean nothing") {
            val before = remote(episode(1, true), episode(2, false))
            val old = before
                .merge(null, NOTHING, NOW)
                .target
                .shouldNotBeNull()
                .toPresent()
            val present = PresentMonitoring(isWanted = false, rule = null, ruleSetAt = null, order = "", choices = old.choices)
            before.merge(null, present, NOW).target shouldBe before.merge(null, NOTHING, NOW).target
        }

        test("any changes there give the same episodes here") {
            val random = Random(7)

            fun create() =
                remote(
                    *Array(20) { number ->
                        val airsAt = NOW + (number * 10 - 100).days
                        episode(number, random.nextInt(4) > 0, season = number / 5, airsAt = airsAt)
                    },
                    seasons = (1..3).associateWith { random.nextBoolean() },
                    monitorsNewSeasons = random.nextBoolean(),
                )
            repeat(200) {
                val after = create()
                val (_, monitored) = merge(create(), after)
                monitored shouldBe after.episodes.filter { it.isMonitored == true }.mapTo(mutableSetOf()) { it.id }
            }
        }
    })
