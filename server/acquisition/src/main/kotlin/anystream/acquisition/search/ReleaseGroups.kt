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
package anystream.acquisition.search

import anystream.acquisition.decision.isBetterThanPack
import anystream.acquisition.release.ReleaseEpisodes
import anystream.models.DownloadProtocol
import anystream.models.MetadataId

/** Movies or episodes that one release brings together. */
internal class ReleaseGroup(
    val items: Set<MetadataId>,
    /** The best one first. Each of them brings all of the [items]. */
    val releases: List<SearchedRelease>,
)

/** Divides what was found for a show into downloads. */
internal object ReleaseGroups {
    /**
     * @param releases after they were judged, the best one first.
     * @param needed the episodes that are looked for. None of them is in two groups.
     */
    fun split(
        releases: List<SearchedRelease>,
        needed: Set<MetadataId>,
    ): List<ReleaseGroup> {
        // One that waits for something counts as well, but not instead of one that could start. Those that somebody has to be asked about
        // come last.
        val good = releases
            .filter { release -> release.isGood && release.brings.any { it in needed } }
            .sortedBy { it.isUpToPerson }
        val (packs, singles) = good.partition { it.isPack }
        val chosen = mutableListOf<SearchedRelease>()
        val taken = mutableSetOf<MetadataId>()

        fun choose(release: SearchedRelease) {
            chosen += release
            taken += release.brings
        }

        for (pack in packs) {
            if (pack.brings.any { it in taken } || !pack.bringsEnough(needed)) continue
            // Nobody has to be asked while others can start, now or later.
            if (pack.isUpToPerson && singles.any { single -> !single.isUpToPerson && single.brings.any { it in pack.brings } }) continue
            val better = singles.filter { it.isBetterThan(pack) }.flatMap { it.brings }.toSet()
            val worthy = pack.brings.filter { it in needed }
            if (worthy.count { it in better } * 2 < worthy.size) choose(pack)
        }
        for (single in singles) {
            if (single.brings.none { it in taken }) choose(single)
        }
        return chosen.map { release ->
            val items = release.brings.filter { it in needed }.toSet()
            val others = taken - release.brings
            val alternatives = good.filter { other ->
                other !== release && other.brings.containsAll(items) && other.brings.none { it in others } &&
                    (!other.isPack || other.bringsEnough(needed))
            }
            ReleaseGroup(items, listOf(release) + alternatives)
        }
    }

    /** Usenet always loads everything, so more of it has to be needed. */
    private fun SearchedRelease.bringsEnough(needed: Set<MetadataId>): Boolean {
        val all = decision?.items.orEmpty().size
        val useful = brings.count { it in needed }
        return if (decision?.candidate?.protocol == DownloadProtocol.USENET) useful * 3 >= all * 2 else useful * 2 >= all
    }

    private fun SearchedRelease.isBetterThan(pack: SearchedRelease): Boolean =
        (isAccepted || !pack.isAccepted) && decision != null && pack.decision != null && decision.isBetterThanPack(pack.decision)
}

/** What it would certainly bring. Empty when nobody knows its episodes, unlike [SearchedRelease.broughtItems]. */
internal val SearchedRelease.brings: Set<MetadataId> get() = decision?.run { items - skippedItems }.orEmpty()

/** Whether it has a file for each of its episodes. */
internal val SearchedRelease.isPack: Boolean
    get() = when (val episodes = name?.episodes) {
        is ReleaseEpisodes.Seasons, ReleaseEpisodes.CompleteSeries -> true
        is ReleaseEpisodes.Absolute -> episodes.isPack
        else -> false
    }
