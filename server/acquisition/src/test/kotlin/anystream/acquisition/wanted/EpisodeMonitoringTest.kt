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
package anystream.acquisition.wanted

import anystream.db.ACQUISITION_TIME
import anystream.models.MetadataId
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class EpisodeMonitoringTest :
    FunSpec({
        val setAt = ACQUISITION_TIME
        val show = MetadataId("show")
        val episode = MetadataId("episode")

        fun season(
            season: Int,
            isMonitored: Boolean,
            order: String = "",
        ) = MonitoredSeasonRow(show, season, order, isMonitored, setAt)

        fun decide(
            rule: MonitoringRule?,
            season: Int? = 1,
            airsAt: Instant? = setAt - 900.days,
            seasons: List<MonitoredSeasonRow> = emptyList(),
            own: Boolean? = null,
            order: String? = null,
            ruleSetAt: Instant? = setAt,
        ): EpisodeDecision {
            val episodes = if (own == null) emptyMap() else mapOf(episode to own)
            return EpisodeMonitoring.decide(
                EpisodeOfShow(episode, season, airsAt),
                MonitoringChoices(rule, ruleSetAt, order, seasons, episodes),
            )
        }

        test("without a choice, the rule decides") {
            decide(MonitoringRule.ALL).isMonitored shouldBe true
            decide(MonitoringRule.ALL, airsAt = null).isMonitored shouldBe true
            decide(MonitoringRule.NONE).isMonitored shouldBe false
            decide(null).isMonitored shouldBe false
            decide(MonitoringRule.NEW).isMonitored shouldBe false
            decide(MonitoringRule.NEW, airsAt = null).isMonitored shouldBe true
            decide(MonitoringRule.NEW, airsAt = setAt + 5.days).isMonitored shouldBe true
        }

        test("an episode of the day on which the rule was set is new") {
            // The time of the rule is 10:00, and dates of episodes are midnight.
            decide(MonitoringRule.NEW, airsAt = Instant.parse("2026-12-27T00:00:00Z")).isMonitored shouldBe true
            decide(MonitoringRule.NEW, airsAt = Instant.parse("2026-12-26T00:00:00Z")).isMonitored shouldBe false
            decide(MonitoringRule.NEW, airsAt = setAt, ruleSetAt = null).isMonitored shouldBe false
        }

        test("specials and episodes that aren't in the order are only searched by choice") {
            for (season in listOf(0, null)) {
                MonitoringRule.entries.forEach { decide(it, season).isMonitored shouldBe false }
                decide(MonitoringRule.NONE, season, own = true).isMonitored shouldBe true
            }
            decide(MonitoringRule.NONE, season = 0, seasons = listOf(season(0, true))).isMonitored shouldBe true
        }

        test("the episode counts before its season, and the season before the rule") {
            decide(MonitoringRule.ALL, seasons = listOf(season(1, false))).isMonitored shouldBe false
            decide(MonitoringRule.ALL, seasons = listOf(season(2, false))).isMonitored shouldBe true
            decide(MonitoringRule.NONE, seasons = listOf(season(1, true))).isMonitored shouldBe true
            decide(MonitoringRule.ALL, seasons = listOf(season(1, false)), own = true).isMonitored shouldBe true
            decide(MonitoringRule.NONE, seasons = listOf(season(1, true)), own = false).isMonitored shouldBe false
        }

        test("a season that was chosen in another order doesn't count") {
            val seasons = listOf(season(1, false, order = "dvd"))
            decide(MonitoringRule.ALL, seasons = seasons).run {
                isMonitored shouldBe true
                hasOtherOrder shouldBe true
            }
            decide(MonitoringRule.ALL, seasons = seasons, order = "dvd").run {
                isMonitored shouldBe false
                hasOtherOrder shouldBe false
            }
            decide(MonitoringRule.ALL, seasons = seasons, own = true).hasOtherOrder shouldBe false
        }
    })
