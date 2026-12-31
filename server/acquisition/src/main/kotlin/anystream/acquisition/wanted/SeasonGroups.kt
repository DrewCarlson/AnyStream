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

import anystream.acquisition.decision.FollowedGroups
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.groupItem
import anystream.db.SeasonGroupDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.SeasonGroupRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** So late, a release that is missing doesn't come anymore. */
private val GIVEN_UP_AFTER = 14.days

/** After so many episodes in a row without a release, the group has stopped. */
private const val MISSING_UNTIL_STOPPED = 2

/**
 * An episode, as far as it says something about the group of its season.
 *
 * @property group of the present file, null when its name has none.
 * @property points of the present file, null when nothing is known about it.
 * @property isLookedFor whether the server would take a release of the group for it.
 */
internal class EpisodeOfGroup(
    val id: MetadataId,
    val season: Int,
    val number: Int,
    val airsAt: Instant?,
    val hasFile: Boolean = false,
    val group: String? = null,
    val importedAt: Instant? = null,
    val points: Int? = null,
    val isLookedFor: Boolean = true,
    val lastSearchAt: Instant? = null,
)

/** Finds out which group is followed in each season. */
internal object SeasonGroupRules {
    /**
     * @param stored of the version, also those that were made for another [order].
     * @param order the order of the episodes, empty for the usual one.
     * @return only what is different now.
     */
    fun findChanges(
        versionId: WantedVersionId,
        order: String,
        stored: Collection<SeasonGroupRow>,
        episodes: Collection<EpisodeOfGroup>,
        now: Instant,
    ): List<SeasonGroupRow> {
        val rows = stored.filter { it.episodeOrder == order }.associateByTo(mutableMapOf()) { it.season }
        val changed = mutableListOf<SeasonGroupRow>()
        for ((season, ofSeason) in episodes.groupBy { it.season }.toSortedMap()) {
            val present = rows[season]
            val next = when {
                present == null -> learn(ofSeason, FollowedGroups(rows.values).findRow(season), now)
                present.releaseGroup.isEmpty() -> learnFromNext(ofSeason, present.updatedAt, now)
                present.isChosen -> null
                else -> findSuccessor(present, ofSeason, now)
            } ?: continue
            val row = SeasonGroupRow(
                versionId = versionId,
                season = season,
                episodeOrder = order,
                releaseGroup = next.group,
                isChosen = false,
                episodeId = next.episodeId,
                updatedAt = next.since,
            )
            rows[season] = row
            changed += row
        }
        return changed
    }

    private class Learned(
        val group: String,
        val episodeId: MetadataId?,
        val since: Instant,
    )

    /** @param before what is followed in the season before. */
    private fun learn(
        episodes: List<EpisodeOfGroup>,
        before: SeasonGroupRow?,
        now: Instant,
    ): Learned? {
        val files = episodes.filter { it.group != null }.ifEmpty { return null }
        val hasBegunLater = files.all { file -> before != null && file.importedAt?.let { it > before.updatedAt } == true }
        // Then a file of another group is only there until one of this group appears.
        if (before != null && before.releaseGroup.isNotEmpty() && hasBegunLater) return Learned(before.releaseGroup, null, before.updatedAt)
        val common = files
            .groupBy { it.groupKey }
            .values
            .maxWith(compareBy<List<EpisodeOfGroup>> { it.size }.thenByDescending { some -> some.minOf { it.firstTime } })
        return common.minWith(FIRST_FILE).let { Learned(it.group.orEmpty(), it.id, now) }
    }

    private fun learnFromNext(
        episodes: List<EpisodeOfGroup>,
        since: Instant,
        now: Instant,
    ): Learned? =
        episodes
            .filter { episode -> episode.group != null && episode.importedAt?.let { it > since } == true }
            .minWithOrNull(FIRST_FILE)
            ?.let { Learned(it.group.orEmpty(), it.id, now) }

    /**
     * The best other group when the present one has stopped, null when it goes on. In a season that aired long ago that's known after
     * two files of others, also for the group of the season before: whatever it has made would have been found with them.
     */
    private fun findSuccessor(
        present: SeasonGroupRow,
        episodes: List<EpisodeOfGroup>,
        now: Instant,
    ): Learned? {
        val sorted = episodes.sortedBy { it.number }

        fun EpisodeOfGroup.isOfGroup() = group.equals(present.releaseGroup, ignoreCase = true)
        // Nobody has looked for the group before it was followed.
        val judged = sorted.filter { episode ->
            val isKnown = if (episode.hasFile) {
                episode.isOfGroup() || (episode.isLookedFor && episode.importedAt?.let { it > present.updatedAt } == true)
            } else {
                episode.isLookedFor && episode.lastSearchAt != null
            }
            isKnown && episode.airsAt?.let { it + GIVEN_UP_AFTER <= now } == true
        }
        val last = judged.takeLast(MISSING_UNTIL_STOPPED)
        if (last.size < MISSING_UNTIL_STOPPED || last.any { it.isOfGroup() }) return null
        val since = sorted.filter { it.number >= last.first().number }
        if (since.any { it.isOfGroup() }) return null
        val best = since
            .filter { it.group != null && it.importedAt?.let { time -> time > present.updatedAt } == true }
            .groupBy { it.groupKey }
            .values
            .maxWithOrNull(compareBy({ it.size }, { some -> some.maxOf { it.points ?: 0 } }, { some -> some.maxOf { it.firstTime } }))
            ?: return null
        return best.minWith(FIRST_FILE).let { Learned(it.group.orEmpty(), it.id, now) }
    }

    private val EpisodeOfGroup.groupKey: String get() = group.orEmpty().lowercase()
    private val EpisodeOfGroup.firstTime: Instant get() = importedAt ?: Instant.DISTANT_PAST
    private val FIRST_FILE: Comparator<EpisodeOfGroup> = compareBy({ it.firstTime }, { it.number })
}

/** Which release group each season of a wanted version has. */
@SingleIn(ServerScope::class)
@Inject
class SeasonGroups(
    private val dao: SeasonGroupDao,
    private val wantedDao: WantedTitleDao,
) {
    /** Null when the profile makes no difference between groups. */
    internal suspend fun find(
        version: WantedVersionRow?,
        profile: QualityProfile?,
    ): FollowedGroups? {
        if (version == null || profile?.groupItem == null) return null
        val order = wantedDao.findAppliedOrders(listOf(version.metadataId))[version.metadataId].orEmpty()
        return FollowedGroups(dao.findAll(listOf(version.id)).filter { it.episodeOrder == order })
    }

    internal suspend fun findAll(versionIds: Collection<WantedVersionId>): Map<WantedVersionId, List<SeasonGroupRow>> =
        dao.findAll(versionIds).groupBy { it.versionId }

    internal suspend fun learn(groups: Collection<SeasonGroupRow>) = dao.learn(groups)

    internal suspend fun choose(group: SeasonGroupRow) = dao.choose(group)
}
