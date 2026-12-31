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

import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.search.SearchedRelease
import anystream.db.key
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.ReleaseSearchRow
import anystream.models.StoredSearchPurpose
import anystream.models.UserId
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionTarget
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** Sites forget releases, and new ones appear. */
internal val RESULT_AGE = 24.hours

/** What one release brings: a movie, or episodes of one show. */
internal class WantedGroup(
    val version: WantedVersionRow,
    val items: List<WantedItemRow>,
    /** What was stored for all of them, null when nothing was. */
    val stored: ReleaseSearchRow?,
) {
    /** Of the movie or the show. */
    val titleId = version.metadataId
    val itemIds = items.map { it.metadataId }
    val isMovie = itemIds == listOf(titleId)
    val target = AcquisitionTarget(titleId, episodeIds = if (isMovie) emptySet() else itemIds.toSet(), versionId = version.id)
    val keys = items.map { it.key }

    /** Null when others would lose it as well. */
    val ownStoredId = stored?.takeIf { itemIds.containsAll(it.itemIds) }?.id
}

/** Releases that were found for a [WantedGroup], and for whom. */
internal class OfferedReleases(
    /** The best one first, only good ones. */
    val releases: List<SearchedRelease>,
    val profile: QualityProfile,
    val chosenBy: ChosenBy,
    val start: AcquisitionStart,
    val userId: UserId?,
    val searchedAt: Instant,
    /** When the first good release was found, for the waiting times. */
    val foundAt: Instant,
    /** False when a person has just asked for this movie or episode alone. */
    val needsPlace: Boolean = true,
    /** The same with those of an old suggestion. They aren't fresh enough to be downloaded, but still can be the best. */
    val suggestion: OfferedReleases? = null,
) {
    /** With only these of its [releases], the others can't be used. */
    fun copy(left: List<SearchedRelease>): OfferedReleases {
        val lost = releases.map { it.key }.toSet() - left.map { it.key }.toSet()
        return OfferedReleases(
            releases = left,
            profile = profile,
            chosenBy = chosenBy,
            start = start,
            userId = userId,
            searchedAt = searchedAt,
            foundAt = foundAt,
            needsPlace = needsPlace,
            suggestion = suggestion?.run { copy(releases.filter { it.key !in lost }) },
        )
    }
}

/** Not when the clock was wrong before, as nobody knows how old it is then. */
internal fun ReleaseSearchRow.age(now: Instant) = (now - searchedAt).takeIf { !it.isNegative() } ?: RESULT_AGE

internal fun ReleaseSearchRow.isFresh(now: Instant): Boolean = age(now) < RESULT_AGE

/** Releases that wait are only given up then. Suggestions stay, as one of the sites may not have answered. */
internal fun ReleaseSearchRow.hasWaitedTooLong(now: Instant): Boolean = purpose == StoredSearchPurpose.WAITING && !isFresh(now)

/**
 * When the time to wait for a better release has begun. A policy doesn't count from a suggestion, which can be days old and which it might
 * not have taken itself.
 */
internal fun ReleaseSearchRow.findStart(profile: QualityProfile?): Instant? =
    foundAt.takeUnless { profile?.policy != null && purpose == StoredSearchPurpose.SUGGESTED }
