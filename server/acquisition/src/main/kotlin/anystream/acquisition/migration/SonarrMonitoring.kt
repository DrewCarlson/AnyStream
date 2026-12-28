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
import kotlin.time.Instant

/** An episode of the server, and what the program says about it. */
class EpisodeToMonitor(
    val id: MetadataId,
    /** In the order that is shown, null when that one doesn't have it. */
    val season: Int?,
    val airsAt: Instant?,
    /** In the program, null when it doesn't have the episode. */
    val isMonitored: Boolean?,
    /** Whether it isn't certain which episode of the program it is. */
    val isUnclear: Boolean = false,
)

/** What the server has to store so that the same episodes are monitored. */
data class ShowMonitoring(
    val rule: MonitoringRule,
    /** Only counts for [MonitoringRule.NEW]. */
    val ruleSetAt: Instant,
    /** Those that differ from the rule. */
    val seasons: Map<Int, Boolean>,
    /** Those that differ from their season and the rule, and all that must stay off whatever the rule says. */
    val episodes: Map<MetadataId, Boolean>,
)

/**
 * The program only has a value for each episode and one for new seasons, the server a rule and what differs from it.
 *
 * Episodes that have aired and that the program doesn't have, or that aren't clear, are off. Otherwise they'd be downloaded, although
 * nobody has chosen that.
 *
 * @param seasons see [findSeasonValues].
 * @param ruleSetAt from an earlier import, it stays when the rule does.
 */
fun translateMonitoring(
    episodes: List<EpisodeToMonitor>,
    seasons: Map<Int, Boolean>,
    monitorsNewSeasons: Boolean,
    now: Instant,
    ruleSetAt: Instant? = null,
): ShowMonitoring {
    val aired = episodes.filter { it.airsAt != null && it.airsAt <= now }
    val rule = when {
        !monitorsNewSeasons -> MonitoringRule.NONE
        aired.all { it.season == SPECIALS || it.isUnclear || it.isMonitored != false } -> MonitoringRule.ALL
        else -> MonitoringRule.NEW
    }
    // New specials are never monitored.
    val chosenSeasons = seasons.filter { (season, isMonitored) -> season > SPECIALS && isMonitored != (rule != MonitoringRule.NONE) }
    val choices = MonitoringChoices(
        rule = rule,
        ruleSetAt = ruleSetAt ?: now,
        order = null,
        seasons = chosenSeasons.map { (season, isMonitored) ->
            MonitoredSeasonRow(
                metadataId = NO_SHOW,
                season = season,
                episodeOrder = "",
                isMonitored = isMonitored,
                chosenAt = now,
            )
        },
        episodes = emptyMap(),
    )
    val airedIds = aired.mapTo(mutableSetOf()) { it.id }
    val chosenEpisodes = buildMap<MetadataId, Boolean> {
        for (episode in episodes) {
            val isUsual = EpisodeMonitoring.decide(EpisodeOfShow(episode.id, episode.season, episode.airsAt), choices).isMonitored
            when {
                episode.isUnclear -> {
                    if (episode.season != SPECIALS || isUsual) put(episode.id, false)
                }

                episode.isMonitored != null -> {
                    if (episode.isMonitored != isUsual) put(episode.id, episode.isMonitored)
                }

                episode.id in airedIds -> {
                    if (episode.season != SPECIALS || isUsual) put(episode.id, false)
                }
            }
        }
    }
    return ShowMonitoring(rule, choices.ruleSetAt ?: now, chosenSeasons, chosenEpisodes)
}

/**
 * What the program does with new episodes of each season here. Seasons can have other numbers there, so the one that has the newest
 * episode of a season counts.
 *
 * @param episodes the season here and the episode there of all that are certain.
 */
fun SonarrShow.findSeasonValues(episodes: List<Pair<Int, SonarrEpisode>>): Map<Int, Boolean> {
    val there = seasons.filter { it.seasonNumber > SPECIALS }.associate { it.seasonNumber to it.monitored }
    val newest = compareBy<SonarrEpisode>({ it.airsOn }, { it.seasonNumber }, { it.episodeNumber })
    val matched = episodes
        .filter { (season, episode) -> season > SPECIALS && episode.seasonNumber > SPECIALS }
        .groupBy({ it.first }, { it.second })
        .mapNotNull { (season, found) -> there[found.maxWith(newest).seasonNumber]?.let { season to it } }
        .toMap()
    // Usually, a season without a certain episode has the same number. If not, something stays off, which is safe.
    val withoutEpisodes = there.filter { (season, isMonitored) -> !isMonitored && season !in matched }
    return matched + withoutEpisodes
}

private const val SPECIALS = 0

/** The choices aren't stored, only looked at. */
private val NO_SHOW = MetadataId("")
