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
package anystream.acquisition.tracking

import anystream.acquisition.decision.SeedingMinimum
import anystream.acquisition.decision.SeedingTarget
import anystream.models.AcquisitionId
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.PresentFileVersion
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import kotlin.time.Instant

/** A result of a search that is downloaded, see [AcquisitionQueue.addRelease]. */
class ChosenRelease(
    val providerId: ReleaseProviderId,
    val providerName: String,
    /** Its id at the provider. */
    val key: String,
    /** The complete name. */
    val title: String,
    /** [AcquisitionStart.USER] when a person chose it against the advice of the server. Ignored without a title. */
    val start: AcquisitionStart,
    val chosenBy: ChosenBy,
    val infoHash: String? = null,
    /** Without any key. */
    val detailsUrl: String? = null,
    val sizeBytes: Long? = null,
    val publishedAt: Instant? = null,
    val tier: Int? = null,
    val points: Int? = null,
    /** What is set for the provider, null for the goal of the client. */
    val seedingTarget: SeedingTarget? = null,
    val seedingMinimum: SeedingMinimum = SeedingMinimum(),
    /** Null for what is set for the client. */
    val seeds: Boolean? = null,
    /** The stored search whose other results can take its place. */
    val searchId: ReleaseSearchId? = null,
    /** The download whose place it takes. */
    val previousId: AcquisitionId? = null,
    /** The files that were there, and which of them it may replace. Null when nobody has looked. */
    val presentFiles: List<PresentFileVersion>? = null,
    /** The order that a person has chosen for its episodes, null for the one of the show. */
    val episodeOrder: String? = null,
    /** Whether a person knows that it's blocked. Doesn't help when it has a program. */
    val ignoresBlocking: Boolean = false,
)
