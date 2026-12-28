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

import anystream.models.MetadataId
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** What people have set for a show. */
class MonitoringChoices(
    /** Null when nobody has decided it, then nothing is monitored. */
    val rule: MonitoringRule?,
    /** Since when [MonitoringRule.NEW] counts. */
    val ruleSetAt: Instant?,
    /** The order that is shown, null for the usual one. */
    val order: String?,
    val seasons: List<MonitoredSeasonRow>,
    val episodes: Map<MetadataId, Boolean>,
)

class EpisodeOfShow(
    val id: MetadataId,
    /** Null when the order that is shown doesn't have the episode. */
    val season: Int?,
    val airsAt: Instant?,
)

class EpisodeDecision(
    val isMonitored: Boolean,
    /** Whether seasons were only chosen in another order, so that nobody knows what was meant for this episode. */
    val hasOtherOrder: Boolean,
)

/** Decides which episodes of a show are searched. */
object EpisodeMonitoring {
    /** The choice for the episode counts first, then the one for its season, then the rule. Specials are only searched by choice. */
    fun decide(
        episode: EpisodeOfShow,
        choices: MonitoringChoices,
    ): EpisodeDecision {
        choices.episodes[episode.id]?.let { return EpisodeDecision(it, hasOtherOrder = false) }
        // The number of a season means something else in another order.
        val seasons = choices.seasons.filter { it.episodeOrder == choices.order.orEmpty() }
        seasons.find { it.season == episode.season }?.let { return EpisodeDecision(it.isMonitored, hasOtherOrder = false) }
        val hasOtherOrder = choices.seasons.isNotEmpty() && seasons.isEmpty()
        return EpisodeDecision(choices.allowsByRule(episode), hasOtherOrder)
    }

    private fun MonitoringChoices.allowsByRule(episode: EpisodeOfShow): Boolean {
        if (episode.season == null || episode.season == 0) return false
        return when (rule) {
            MonitoringRule.ALL -> true
            MonitoringRule.NEW -> episode.airsAt == null || (ruleSetAt != null && episode.airsAt >= ruleSetAt.toStartOfDay())
            MonitoringRule.NONE, null -> false
        }
    }
}

/** In UTC, like the dates of episodes are stored. */
fun Instant.toStartOfDay(): Instant = toLocalDateTime(TimeZone.UTC).date.atStartOfDayIn(TimeZone.UTC)
