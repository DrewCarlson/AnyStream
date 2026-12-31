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
package anystream.presentation.releases

import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.Refusal
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.api.AcquisitionInfo
import anystream.models.api.FoundRelease
import anystream.models.api.PresentFileInfo
import anystream.models.api.ReleaseLocation
import anystream.models.api.ReleaseScore
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchedProvider
import anystream.models.api.SearchedProviderState
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

internal const val SEARCHES = "/api/releases/searches"

internal fun site(
    id: String,
    state: SearchedProviderState = SearchedProviderState.DONE,
    problem: ProviderProblem? = null,
    pausedUntil: Instant? = null,
) = SearchedProvider(ReleaseProviderId(id), id.uppercase(), state, problem = problem, pausedUntil = pausedUntil)

internal fun release(
    id: String,
    vararg refusals: Refusal,
    title: String = "Varnholm.2020.1080p.WEB-DL-$id",
    quality: String? = "1080p WEB-DL",
    protocol: DownloadProtocol = DownloadProtocol.TORRENT,
    sites: List<String> = listOf("a"),
    seeders: Int? = 12,
    sizeBytes: Long? = 4_000_000_000,
    publishedAt: Instant? = null,
    canDownload: Boolean = true,
    needsToKeepOthers: Boolean = false,
    replacesFiles: Boolean = false,
    languages: List<String> = emptyList(),
    items: List<String> = emptyList(),
    grabs: Int? = null,
    filesToConfirm: List<String> = emptyList(),
    keptFiles: List<String> = emptyList(),
    labels: List<String> = emptyList(),
    group: String? = null,
    score: ReleaseScore? = null,
) = FoundRelease(
    id = id,
    title = title,
    protocol = protocol,
    locations = sites.map { ReleaseLocation(ReleaseProviderId(it), it.uppercase()) },
    sizeBytes = sizeBytes,
    publishedAt = publishedAt,
    seeders = seeders,
    quality = quality,
    refusals = refusals.toList(),
    canDownload = canDownload,
    needsToKeepOthers = needsToKeepOthers,
    replacesFiles = replacesFiles,
    languages = languages,
    items = items.map(::MetadataId),
    grabs = grabs,
    filesToConfirm = filesToConfirm.map(::MediaLinkId),
    keptFiles = keptFiles.map(::MediaLinkId),
    labels = labels,
    group = group,
    score = score,
)

internal fun search(
    vararg releases: FoundRelease,
    isRunning: Boolean = false,
    sites: List<SearchedProvider> = listOf(site("a")),
    files: List<PresentFileInfo>? = null,
    policyName: String? = null,
): ReleaseSearchInfo {
    val now = Clock.System.now()
    return ReleaseSearchInfo(
        id = ReleaseSearchId("s"),
        isRunning = isRunning,
        startedAt = now,
        expiresAt = now + 1.hours,
        providers = sites,
        releases = releases.toList(),
        files = files,
        policyName = policyName,
    )
}

internal val startedDownload = AcquisitionInfo(
    id = AcquisitionId("d"),
    protocol = DownloadProtocol.TORRENT,
    state = AcquisitionState.DOWNLOADING,
    releaseTitle = "Varnholm.2020.1080p.WEB-DL-GRP",
    createdAt = Instant.DISTANT_PAST,
)
