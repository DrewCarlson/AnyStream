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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.search.JudgingRound
import anystream.acquisition.search.LocatedRelease
import anystream.acquisition.search.ReleaseGroup
import anystream.acquisition.search.ReleaseGroups
import anystream.acquisition.search.ReleaseJudge
import anystream.acquisition.search.ReleaseJudges
import anystream.acquisition.search.SearchedRelease
import anystream.acquisition.search.ShowCheck
import anystream.acquisition.search.brings
import anystream.acquisition.search.merge
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.api.AcquisitionProblem
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** The title isn't there anymore, or its library. */
private val GONE_PROBLEMS =
    setOf(AcquisitionProblem.TITLE_NOT_FOUND, AcquisitionProblem.EPISODES_NOT_FOUND, AcquisitionProblem.LIBRARY_NOT_ALLOWED)

/** What was found for a movie or for episodes of a show, by the rules as they are now. */
internal class JudgedReleases(
    /** Also those that aren't good, the best one first. */
    val releases: List<SearchedRelease>,
    /** The good ones, divided into downloads. Only one for a movie. */
    val groups: List<ReleaseGroup>,
    val profile: QualityProfile,
)

/** Judges what was found or stored for wanted movies and episodes. */
@SingleIn(ServerScope::class)
@Inject
class WantedJudge(
    private val judges: ReleaseJudges,
    private val showCheck: ShowCheck,
    private val wantedDao: WantedTitleDao,
) {
    /**
     * @param needed the episodes that a download can be for. A release for one that is looked for can bring others that are missing
     *   as well.
     * @param ignoresMissingDates whether episodes without a date count as aired, so that people can decide about them. Never
     *   for a movie.
     * @return null when nothing can be downloaded for the title anymore.
     */
    internal suspend fun judge(
        group: WantedGroup,
        chosenBy: ChosenBy,
        locations: List<LocatedRelease>,
        round: JudgingRound?,
        needed: Set<MetadataId> = group.itemIds.toSet(),
        ignoresMissingDates: Boolean = false,
    ): JudgedReleases? {
        if (group.isMovie) {
            val judge = load(group, chosenBy, round) ?: return null
            val releases = judge.judgeAll(locations)
            val good = releases.filter { it.isGood }
            return JudgedReleases(releases, if (good.isEmpty()) emptyList() else listOf(ReleaseGroup(needed, good)), judge.profile)
        }
        val undated = if (ignoresMissingDates) {
            group.items
                .filter { it.availableAt == null }
                .map { it.metadataId }
                .toSet()
        } else {
            emptySet()
        }

        suspend fun loadAndJudge(): Pair<ReleaseJudge, List<SearchedRelease>>? {
            val judge = load(group, chosenBy, round) ?: return null
            return judge to judge.judgeAll(locations, undated)
        }
        val judged = loadAndJudge() ?: return null
        val title = wantedDao.find(group.titleId)?.title ?: return null
        val hasNewNamesake = showCheck.compare(title, checkNotNull(judged.first.subject), judged.second.mapNotNull { it.name })
        val (judge, releases) = if (hasNewNamesake) loadAndJudge() ?: return null else judged
        return JudgedReleases(releases, ReleaseGroups.split(releases, needed), judge.profile)
    }

    private suspend fun load(
        group: WantedGroup,
        chosenBy: ChosenBy,
        round: JudgingRound?,
    ): ReleaseJudge? =
        try {
            judges.load(group.target, ContentAccess.All, chosenBy, round = round)
        } catch (e: AcquisitionException) {
            if (e.problem !in GONE_PROBLEMS) throw e
            null
        }
}

internal val ReleaseJudge.profile: QualityProfile get() = checkNotNull(subject).profile

/** The best one first. @param undated episodes whose date nobody knows, which doesn't speak against their releases. */
internal fun ReleaseJudge.judgeAll(
    locations: List<LocatedRelease>,
    undated: Set<MetadataId> = emptySet(),
): List<SearchedRelease> {
    // The country of one release says something about all others.
    compare(locations)
    return sort(locations.merge().values.map { judge(it).ignoreMissingDate(undated) })
}

private fun SearchedRelease.ignoreMissingDate(undated: Set<MetadataId>): SearchedRelease {
    if (brings.isEmpty() || !undated.containsAll(brings)) return this
    return SearchedRelease(
        key = key,
        locations = locations,
        name = name,
        refusals = refusals.filter { it.reason != RefusalReason.NOT_AVAILABLE_YET },
        decision = decision,
        episodeChoices = episodeChoices,
        broughtItems = broughtItems,
        replacesFiles = replacesFiles,
    )
}

internal fun SearchedRelease.has(reason: RefusalReason): Boolean = refusals.any { it.reason == reason }
