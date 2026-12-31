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
package anystream.db

import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import kotlin.time.Instant

/** The grant that counts for its movie or episodes. A newer one counts once [MediaRequestDao.grant] has applied it. */
val MediaRequestRow.activeGrant: Instant? get() = appliedAt.takeIf { grantedAt != null && suspendedAt == null }

/** Whether the server has said yes by itself. It never brings back what somebody has deleted. */
val MediaRequestRow.isGrantedByServer: Boolean get() = !needsApproval && decidedBy == null

/**
 * Whether what was deleted stays away. A movie that was here because of the request had what a person has said yes to, so its other
 * version doesn't come either once somebody has deleted it.
 */
val MediaRequestRow.leavesDeleted: Boolean
    get() {
        val since = grantedAt ?: return isGrantedByServer
        val wasHere = mediaKind == MediaKind.MOVIE && readyAt?.let { it >= since } == true
        return isGrantedByServer || wasHere
    }

/**
 * Whether the request asks for this movie or episode, never for specials.
 *
 * @param season of the episode in the order that is shown. Ignored for movies.
 * @param order see [WantedTitleDao.findAppliedOrders].
 */
fun MediaRequestRow.covers(
    season: Int?,
    order: String?,
): Boolean =
    when {
        mediaKind == MediaKind.MOVIE -> true

        season == null || season == 0 -> false

        // The number of a season means something else in another order.
        else -> this.season == null || (this.season == season && episodeOrder == order.orEmpty())
    }

/**
 * Decides what the server may download because it was requested.
 *
 * @param requests of one or more versions, those without a grant are ignored.
 * @param choices of the show.
 * @param order see [WantedTitleDao.findAppliedOrders].
 * @param deleted titles that were deleted, see [DeletedTitleDao].
 */
class RequestGrants(
    private val requests: List<MediaRequestRow>,
    private val choices: StoredChoices = StoredChoices(),
    private val order: String? = null,
    private val deleted: Set<MetadataId> = emptySet(),
) {
    /**
     * Since when a request lets the server download the item. Null when none does, when it has or had a file, and when a person has
     * turned its season or episode off since.
     *
     * @param season see [covers].
     */
    fun find(
        item: WantedItemRow,
        season: Int?,
    ): Instant? {
        if (item.fileState != WantedFileState.NONE) return null
        return requests
            .filter { it.versionId == item.versionId && it.covers(season, order) }
            .filterNot { it.leavesDeleted && item.metadataId in deleted }
            .filterNot { it.refuses(item.metadataId, season) }
            .mapNotNull { it.activeGrant }
            .maxOrNull()
            ?.takeUnless { isTurnedOff(item.metadataId, season, since = it) }
    }

    /** Until a person turns it on again. */
    private fun MediaRequestRow.refuses(
        id: MetadataId,
        season: Int?,
    ): Boolean {
        val refused = refused ?: return false
        val isRefused = id in refused.episodeIds || (season in refused.seasons && refused.episodeOrder == order.orEmpty())
        if (!isRefused) return false
        val episode = choices.episodes.find { it.episodeId == id && it.userId != null }
        val chosen = choices.seasons.find { it.season == season && it.episodeOrder == order.orEmpty() && it.userId != null }
        return (episode?.isMonitored ?: chosen?.isMonitored) != true
    }

    internal fun isTurnedOff(
        id: MetadataId,
        season: Int?,
        since: Instant,
    ): Boolean {
        // What came over from another program was decided there, maybe long before.
        val episode = choices.episodes.find { it.episodeId == id && it.userId != null }
        if (episode?.isMonitored == true) return false
        val chosen = choices.seasons.find { it.season == season && it.episodeOrder == order.orEmpty() && it.userId != null }
        return listOfNotNull(episode?.chosenAt, chosen?.takeIf { it.isMonitored == false }?.chosenAt).any { it > since }
    }
}
