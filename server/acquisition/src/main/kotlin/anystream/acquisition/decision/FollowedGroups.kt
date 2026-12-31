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
package anystream.acquisition.decision

import anystream.models.SeasonGroupRow
import anystream.models.api.PolicyItem
import kotlin.time.Instant

/** What decides about the same group every week, null when releases of all groups are alike. */
internal val QualityProfile.groupItem: PolicyItem?
    get() = policy?.items?.find { it.type == PolicyType.GROUP_BEFORE && it.points > 0 && it.missing != null }

/**
 * Whose releases a season has.
 *
 * @property since files from before stay, whoever made them.
 */
internal data class FollowedGroup(
    val name: String,
    val since: Instant,
) {
    /**
     * The group that counts for an episode with a file.
     *
     * @param present the group of the file.
     * @param comparedSince see [PresentFile.comparedSince].
     */
    fun nameFor(
        present: String?,
        comparedSince: Instant?,
    ): String? = if (comparedSince == null || comparedSince < since) present else name
}

/** The groups of all seasons of a show. */
internal class FollowedGroups(
    rows: Collection<SeasonGroupRow>,
) {
    private val rows: Map<Int, SeasonGroupRow> = rows.associateBy { it.season }

    /** What is stored for the [season], or else for the last one before it. */
    fun findRow(season: Int?): SeasonGroupRow? = season?.let { rows[it] ?: findBefore(it) }

    fun find(season: Int?): FollowedGroup? =
        findRow(season)?.takeIf { it.releaseGroup.isNotEmpty() }?.let { FollowedGroup(it.releaseGroup, it.updatedAt) }

    /** Specials come from anywhere, so they decide about nothing else. */
    private fun findBefore(season: Int): SeasonGroupRow? = rows.filterKeys { it in 1 until season }.maxByOrNull { it.key }?.value
}
