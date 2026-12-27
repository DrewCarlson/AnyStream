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

import anystream.acquisition.release.ReleaseIdentity
import anystream.acquisition.release.ReleaseName
import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Refusal
import kotlin.time.Duration
import kotlin.time.Instant

/** One result of a provider, as the rules see it. */
data class ReleaseCandidate(
    val providerId: String,
    /** Known to the provider only. */
    val releaseId: String,
    val protocol: DownloadProtocol,
    /** Null when the name wasn't understood. */
    val name: ReleaseName?,
    val identity: ReleaseIdentity?,
    val sizeBytes: Long? = null,
    val publishedAt: Instant? = null,
    val grabs: Int? = null,
    /** Null for Usenet, like the two below. */
    val seeders: Int? = null,
    val infoHash: String? = null,
    /** 0.0 for freeleech. */
    val downloadFactor: Double? = null,
    val provider: ProviderRules = ProviderRules(),
    val isBlocked: Boolean = false,
    /** The same release was imported before, and its file still exists. */
    val isImported: Boolean = false,
    /** Known to contain a program or script, from its list of files. */
    val hasDangerousFile: Boolean = false,
)

/** What is set for the provider of a release. */
data class ProviderRules(
    /** The lowest is asked for first. */
    val priority: Int = 25,
    val minimumSeeders: Int = 1,
    /** What a release that only says MULTI has there, as ISO 639-2/T codes. */
    val multiLanguages: Set<String> = emptySet(),
    /** Doesn't get requests at the moment, after errors or because its limit is reached. */
    val isPaused: Boolean = false,
)

/** What is searched: a movie, or episodes of one show, for one version of it. */
data class WantedRelease(
    /** The movie, or every known episode of the seasons that the release or the search is about. */
    val items: List<WantedItemState>,
    /** Those that were searched. The others only count for packs. */
    val searchedItems: Set<MetadataId>,
    val isShow: Boolean,
    /** An ISO 639-2/T code, null when unknown. */
    val originalLanguage: String?,
)

/** A movie or an episode. */
data class WantedItemState(
    val id: MetadataId,
    /** Null for movies. */
    val seasonId: MetadataId? = null,
    val isMonitored: Boolean,
    /** Whether the movie is published, or the episode has aired. */
    val isAvailable: Boolean,
    val availableAt: Instant? = null,
    val runtime: Duration? = null,
    /** The file of this version. */
    val file: PresentFile? = null,
    val downloads: List<ActiveDownload> = emptyList(),
)

data class PresentFile(
    val id: MediaLinkId,
    /** Everything that it has. It may only be replaced when all of them get another file. */
    val items: Set<MetadataId>,
    /** Whether it belongs to the version. Others are never replaced. */
    val isBound: Boolean,
    /** What was stored at the import, never what its present name says. */
    val release: ReleaseName?,
    /** Those of the present profile, null when the source of the file isn't known. */
    val tier: Int?,
    val points: Int = 0,
    val importedAt: Instant? = null,
)

data class ActiveDownload(
    val tier: Int?,
    val points: Int,
    val release: ReleaseName?,
    /** Has no sources anymore, so another release may be downloaded. */
    val isStalled: Boolean = false,
)

enum class AutomaticDownloads { OFF, SUGGEST, ON }

/** Everything else that decides about a release. */
data class DecisionState(
    val now: Instant,
    /** Whether a person searches, so that rules about time and monitoring don't apply. */
    val isByHand: Boolean = false,
    val automaticDownloads: AutomaticDownloads = AutomaticDownloads.ON,
    /** Those with a client. */
    val protocols: Set<DownloadProtocol>,
    /** On the disk of the download folder and that of the library. Null when unknown. */
    val freeDownloadBytes: Long? = null,
    val freeLibraryBytes: Long? = null,
    /** What has to stay free. */
    val reservedBytes: Long = 0,
    /** When the first acceptable release was found, for waiting times. */
    val firstFoundAt: Instant? = null,
)

/** The result for one release. It's accepted when nothing speaks against it. */
data class ReleaseDecision(
    val candidate: ReleaseCandidate,
    /** All reasons, not only the first one. */
    val refusals: List<Refusal>,
    /** The place in the tiers of the profile, null when the quality isn't in it. */
    val tier: Int?,
    val points: Int,
    /** What it would bring. */
    val items: Set<MetadataId>,
    /** Files that are already as good, and are left out if the client can do that. */
    val skippedItems: Set<MetadataId> = emptySet(),
    val replacedFiles: Set<MediaLinkId> = emptySet(),
    /** When it may be downloaded, if it only waits for a better one. */
    val waitsUntil: Instant? = null,
) {
    val isAccepted: Boolean get() = refusals.isEmpty()
}
