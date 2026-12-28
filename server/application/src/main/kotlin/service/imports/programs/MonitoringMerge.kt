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
import anystream.acquisition.migration.MergedValue
import anystream.acquisition.migration.ShowMonitoring
import anystream.acquisition.migration.ValueChange
import anystream.acquisition.migration.merge
import anystream.acquisition.migration.translateMonitoring
import anystream.acquisition.wanted.EpisodeMonitoring
import anystream.acquisition.wanted.EpisodeOfShow
import anystream.acquisition.wanted.MonitoringChoices
import anystream.db.StoredChoices
import anystream.models.MetadataId
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import kotlin.time.Instant

private const val SPECIALS = 0

/** Not one of the show, to ask what new episodes would be. */
private val NEW_EPISODE = MetadataId("")

/** What the other program says about the episodes of a show. */
internal class RemoteMonitoring(
    /** All that the server has. */
    val episodes: List<EpisodeToMonitor>,
    /** For episodes that are added later, by the seasons here. */
    val seasons: Map<Int, Boolean>,
    val monitorsNewSeasons: Boolean,
)

/** What the server has stored for the show. */
internal class PresentMonitoring(
    /** Its choices are kept when it isn't wanted anymore, and mean nothing then. */
    private val isWanted: Boolean,
    val rule: MonitoringRule?,
    val ruleSetAt: Instant?,
    /** Empty for the usual one. */
    val order: String,
    val choices: StoredChoices,
) {
    /** Of people, an import never changes them. */
    val ownSeasons = choices.seasons.filter { it.userId != null && it.episodeOrder == order }
    val ownEpisodes = choices.episodes.filter { it.userId != null }.associate { it.episodeId to it.isMonitored }

    /** Whether a person has decided what is monitored. */
    val isDecided: Boolean
        get() = rule != null || (isWanted && (choices.seasons.any { it.userId != null } || ownEpisodes.isNotEmpty()))

    fun toChoices() =
        MonitoringChoices(
            rule = rule,
            ruleSetAt = ruleSetAt,
            order = order.ifEmpty { null },
            seasons = choices.seasons,
            episodes = choices.episodes.associate { it.episodeId to it.isMonitored },
        )
}

internal class MergedMonitoring(
    /** What is stored afterwards, without the choices of people. Null when nothing changes. */
    val target: ShowMonitoring?,
    val known: KnownEpisodes,
    val rule: MergedValue<MonitoringRule>,
    val seasons: Map<Int, ValueChange>,
    val episodes: Map<MetadataId, EpisodeChange>,
) {
    val changes: List<ValueChange> get() = listOf(rule.change) + seasons.values + episodes.values.map { it.change }
}

internal class EpisodeChange(
    val change: ValueChange,
    val remote: Boolean,
    val present: Boolean,
)

/**
 * Compares the rule, each season and each episode by itself, by what is monitored in the end.
 *
 * @param known from the last import, null at the first one. What people have chosen here before stays then.
 */
internal fun RemoteMonitoring.merge(
    known: KnownEpisodes?,
    present: PresentMonitoring,
    now: Instant,
): MergedMonitoring {
    val translated = translateMonitoring(episodes, seasons, monitorsNewSeasons, now, present.ruleSetAt)
    if (known == null) {
        val all = if (present.isDecided) compareWithPresent(present) else emptyMap()
        return MergedMonitoring(
            target = translated.takeUnless { present.isDecided },
            known = toKnown(translated.rule, seasons) { it.isMonitored },
            rule = MergedValue(ValueChange.NONE, translated.rule, translated.rule),
            seasons = emptyMap(),
            episodes = all,
        )
    }
    return MonitoringMerger(this, known, present, translated.rule, now).merge()
}

private fun RemoteMonitoring.compareWithPresent(present: PresentMonitoring): Map<MetadataId, EpisodeChange> {
    val choices = present.toChoices()
    return episodes
        .mapNotNull { episode ->
            val remote = episode.isMonitored ?: return@mapNotNull null
            val isMonitored = choices.monitors(episode)
            if (remote == isMonitored) null else episode.id to EpisodeChange(ValueChange.HERE, remote, isMonitored)
        }.toMap()
}

/** @param read null for one that the program doesn't have. */
private fun RemoteMonitoring.toKnown(
    rule: MonitoringRule,
    seasons: Map<Int, Boolean>,
    read: (EpisodeToMonitor) -> Boolean?,
): KnownEpisodes {
    val sorted = episodes.sortedBy { it.id.value }
    val (unclear, others) = sorted.partition { it.isUnclear }
    val values = others.associate { it.id to read(it) }
    return KnownEpisodes(
        rule = rule,
        seasons = seasons.toSortedMap(),
        monitored = values.filterValues { it == true }.keys.toList(),
        unmonitored = values.filterValues { it == false }.keys.toList(),
        unclear = unclear.map { it.id },
        onlyHere = values.filterValues { it == null }.keys.toList(),
    )
}

private fun MonitoringChoices.monitors(episode: EpisodeToMonitor): Boolean =
    EpisodeMonitoring.decide(EpisodeOfShow(episode.id, episode.season, episode.airsAt), this).isMonitored

/** Whether a new episode of the season is monitored. */
private fun MonitoringChoices.monitorsNew(season: Int): Boolean =
    EpisodeMonitoring.decide(EpisodeOfShow(NEW_EPISODE, season, airsAt = null), this).isMonitored

private class MonitoringMerger(
    private val remote: RemoteMonitoring,
    private val known: KnownEpisodes,
    private val present: PresentMonitoring,
    private val translatedRule: MonitoringRule,
    private val now: Instant,
) {
    private val choices = present.toChoices()
    private val knownValues = known.monitored.associateWith { true } + known.unmonitored.associateWith { false }

    fun merge(): MergedMonitoring {
        val rule = merge(known.rule, findRule(), present.rule ?: known.rule)
        val seasons = remote.seasons.filterKeys { it > SPECIALS }.mapValues { (season, value) ->
            val isMonitored = choices.monitorsNew(season)
            val isOwn = present.ownSeasons.any { it.season == season }
            mergeValue(known.seasons[season] ?: isMonitored, value, isMonitored, isOwn)
        }
        val episodes = remote.episodes
            .mapNotNull { episode ->
                val value = episode.findValue() ?: return@mapNotNull null
                val isMonitored = choices.monitors(episode)
                // What the import has turned off itself is no choice.
                val before = knownValues[episode.id] ?: isMonitored
                episode.id to (value to mergeValue(before, value, isMonitored, episode.id in present.ownEpisodes))
            }.toMap()
        val changes = listOf(rule.change) + seasons.values.map { it.change } + episodes.values.map { (_, merged) -> merged.change }
        return MergedMonitoring(
            target = if (ValueChange.THERE in changes) findTarget(rule, seasons, episodes) else null,
            known = remote.toKnown(rule.known, known.seasons.filterKeys { it !in seasons } + seasons.mapValues { it.value.known }) {
                if (it.isMonitored == null) null else episodes[it.id]?.second?.known
            },
            rule = rule,
            seasons = seasons.mapValues { it.value.change },
            episodes = episodes.mapValues { (_, change) ->
                val (value, merged) = change
                EpisodeChange(merged.change, value, if (merged.change == ValueChange.THERE) !merged.value else merged.value)
            },
        )
    }

    /** Each present episode has a value of its own. So turning one of them off there doesn't make another rule of it. */
    private fun findRule(): MonitoringRule =
        if ((known.rule != MonitoringRule.NONE) == remote.monitorsNewSeasons) known.rule else translatedRule

    /** What a person has chosen stays. */
    private fun mergeValue(
        known: Boolean,
        remote: Boolean,
        present: Boolean,
        isOwn: Boolean,
    ): MergedValue<Boolean> {
        val merged = merge(known, remote, present)
        return if (isOwn && merged.change == ValueChange.THERE) MergedValue(ValueChange.BOTH, present, known) else merged
    }

    /** Null when nothing is said about it, so that the rule decides. */
    private fun EpisodeToMonitor.findValue(): Boolean? {
        val hasAired = airsAt.let { it != null && it <= now }
        return if (isUnclear) false else isMonitored ?: false.takeIf { hasAired }
    }

    private fun findTarget(
        rule: MergedValue<MonitoringRule>,
        seasons: Map<Int, MergedValue<Boolean>>,
        episodes: Map<MetadataId, Pair<Boolean, MergedValue<Boolean>>>,
    ): ShowMonitoring {
        val ruleSetAt = present.ruleSetAt?.takeIf { rule.change != ValueChange.THERE } ?: now
        val ownSeasons = present.ownSeasons.mapTo(mutableSetOf()) { it.season }
        val otherSeasons = present.choices.seasons
            .filter { it.userId == null && it.episodeOrder == present.order && it.season !in seasons }
            .associate { it.season to it.isMonitored }
        val newSeasons = otherSeasons + seasons
            .mapValues { it.value.value }
            .filter { (season, isMonitored) -> season !in ownSeasons && isMonitored != (rule.value != MonitoringRule.NONE) }
        val stored = present.choices.episodes
            .filter { it.userId == null }
            .associate { it.episodeId to it.isMonitored }
        val base = MonitoringChoices(
            rule = rule.value,
            ruleSetAt = ruleSetAt,
            order = present.order.ifEmpty { null },
            seasons = present.ownSeasons + newSeasons.map { (season, isMonitored) -> season.toRow(isMonitored, present.order, now) },
            episodes = emptyMap(),
        )
        val newEpisodes = buildMap<MetadataId, Boolean> {
            for (episode in remote.episodes) {
                if (episode.id in present.ownEpisodes) continue
                val value = episodes[episode.id]?.second?.value
                if (value == null) {
                    stored[episode.id]?.let { put(episode.id, it) }
                    continue
                }
                val isUsual = base.monitors(episode)
                // Whatever the rule says later, nobody has chosen these.
                val mustStayOff = !value && episode.season != SPECIALS && (episode.isUnclear || episode.isMonitored == null)
                if (value != isUsual || mustStayOff) put(episode.id, value)
            }
        }
        return ShowMonitoring(rule.value, ruleSetAt, newSeasons, newEpisodes)
    }
}

internal fun Int.toRow(
    isMonitored: Boolean,
    order: String,
    now: Instant,
    showId: MetadataId = NEW_EPISODE,
) = MonitoredSeasonRow(
    metadataId = showId,
    season = this,
    episodeOrder = order,
    isMonitored = isMonitored,
    chosenAt = now,
)
