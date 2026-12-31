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

import anystream.acquisition.decision.PolicyItems
import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.QualityProfile
import anystream.db.QualityProfileDao
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.PolicyUse
import anystream.models.api.WANTED_VERSION_LABEL_LENGTH_MAX
import anystream.util.ObjectId
import kotlin.time.Duration.Companion.milliseconds

/**
 * The version that a new title gets next to its [first] one, like a copy in 4K. It isn't stored, and only titles that the server
 * didn't have or want before may get it.
 *
 * @return null when there are no second versions, or when both would be alike.
 */
suspend fun QualityProfileDao.createSecondVersion(
    first: WantedVersionRow,
    isShow: Boolean,
): WantedVersionRow? {
    val use = if (isShow) PolicyUse.SECOND_SHOWS else PolicyUse.SECOND_MOVIES
    val id = findAssignments()[use]?.takeIf { it != first.qualityProfileId } ?: return null
    val profile = find(id)?.toProfile() ?: return null
    val picture = profile.findPicture()?.takeIf { it != find(first.qualityProfileId)?.toProfile()?.findPicture() }
    return first.copy(
        id = WantedVersionId(ObjectId.next()),
        qualityProfileId = id,
        folder = null,
        label = (picture ?: profile.name).take(WANTED_VERSION_LABEL_LENGTH_MAX),
        // The first one stays the first.
        createdAt = first.createdAt + 1.milliseconds,
        followsId = first.id,
    )
}

/** The best one that it looks for, like "4K". */
private fun QualityProfile.findPicture(): String? {
    val best = policy
        ?.items
        ?.find { it.type == PolicyType.PICTURE }
        ?.choices
        ?.firstOrNull { !it.isNever }
        ?.value
        ?.substringBefore('/')
        ?: tiers
            .firstOrNull()
            ?.qualities
            ?.firstNotNullOfOrNull { it.resolution }
            ?.let { "${it.height}p" }
    return best?.let { PolicyItems(serverLanguage).nameChoice(PolicyType.PICTURE, it) }
}
