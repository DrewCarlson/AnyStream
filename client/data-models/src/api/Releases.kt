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
package anystream.models.api

import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.ProviderProblemSerializer
import anystream.models.Refusal
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.SearchCategory
import anystream.models.SearchCategorySerializer
import anystream.models.TolerantEnumSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

const val RELEASE_SEARCH_LENGTH_MAX = 200

/** Searches releases of a title, or everything that has a [text]. One of the two is needed. */
@Poko
@Serializable
class SearchReleasesBody(
    /** Results are checked against it. Null for a search without a title. */
    val target: AcquisitionTarget? = null,
    /** Is searched instead of the names and ids of the title. */
    val text: String? = null,
    /** Null for all of them, or the ones of the title. */
    @Serializable(SearchCategorySerializer::class)
    val category: SearchCategory? = null,
    /** Empty for all that are on. */
    val providerIds: Set<ReleaseProviderId> = emptySet(),
)

enum class SearchedProviderState {
    RUNNING,
    DONE,
    FAILED,

    /** Wasn't asked, since it's paused or can't search for this. */
    SKIPPED,
}

internal object SearchedProviderStateSerializer : TolerantEnumSerializer<SearchedProviderState>(SearchedProviderState.entries)

/** How far the search of one site is. */
@Poko
@Serializable
class SearchedProvider(
    val id: ReleaseProviderId,
    val name: String,
    @Serializable(SearchedProviderStateSerializer::class)
    val state: SearchedProviderState?,
    val resultCount: Int = 0,
    @Serializable(ProviderProblemSerializer::class)
    val problem: ProviderProblem? = null,
    /** When it's asked again. */
    val pausedUntil: Instant? = null,
)

/** Where a release was found. */
@Poko
@Serializable
class ReleaseLocation(
    val providerId: ReleaseProviderId,
    val providerName: String,
    /** The page about the release, without any key. */
    val detailsUrl: String? = null,
    val seeders: Int? = null,
    val leechers: Int? = null,
)

/** One way to read the numbers of a release whose episodes aren't clear. */
@Poko
@Serializable
class ReleaseEpisodeChoice(
    /** Of the episode order, for [DownloadReleaseBody.episodeOrder]. */
    val order: String,
    val episodeIds: List<MetadataId>,
)

/** A release that was found. The same torrent of several sites is one release. */
@Poko
@Serializable
class FoundRelease(
    /** Only valid together with the search. */
    val id: String,
    /** The complete name of the release. */
    val title: String,
    @Serializable(DownloadProtocolSerializer::class)
    val protocol: DownloadProtocol?,
    /** The one that it's downloaded from is the first. */
    val locations: List<ReleaseLocation>,
    @Serializable(SearchCategorySerializer::class)
    val category: SearchCategory? = null,
    val sizeBytes: Long? = null,
    val publishedAt: Instant? = null,
    /** The highest of all sites, null for Usenet. */
    val seeders: Int? = null,
    val leechers: Int? = null,
    /** How often it was downloaded. */
    val grabs: Int? = null,
    /** Like `1080p WEB-DL`, null when the name doesn't have it. */
    val quality: String? = null,
    /**
     * What the name says about the sound, as ISO 639-2/T codes. [MANY_LANGUAGES] when it has several without naming all. The original
     * language of the title when the name says nothing, and empty when nobody knows.
     */
    val languages: List<String> = emptyList(),
    /** Those of the quality profile. Null in a search without a title, like everything below. */
    val points: Int? = null,
    /** The movie or the episodes that it has, as far as that's certain. */
    val items: List<MetadataId> = emptyList(),
    /** Not empty when a person has to choose what its numbers mean. */
    val episodeChoices: List<ReleaseEpisodeChoice> = emptyList(),
    /** All reasons against it. It's accepted without any. */
    val refusals: List<Refusal> = emptyList(),
    /** Whether a person can download it, maybe against the [refusals]. */
    val canDownload: Boolean = true,
    /** Whether it's only possible next to the present file, see [AcquisitionTarget.keepsOthers]. */
    val needsToKeepOthers: Boolean = false,
    /** Whether files of the library would move into the recycle bin. */
    val replacesFiles: Boolean = false,
    /** How many deleted episodes it would bring back. */
    val deletedEpisodeCount: Int = 0,
    /** Those of [ReleaseSearchInfo.files] that it only replaces when a person agrees, see [DownloadReleaseBody.replacedFiles]. */
    val filesToConfirm: List<MediaLinkId> = emptyList(),
    /** Those that stay although it has the same episodes, unless a person wants them to be replaced as well. */
    val keptFiles: List<MediaLinkId> = emptyList(),
    /** Everything its name says, like `1080p WEB`, `French + English`, `HEVC` and `Atmos 5.1`. Empty for older servers. */
    val labels: List<String> = emptyList(),
    val group: String? = null,
    /** Null without a policy, like for profiles of older versions. */
    val score: ReleaseScore? = null,
) {
    val isAccepted: Boolean get() = refusals.isEmpty()

    /** Whether nothing speaks against it when a person picks it. */
    val isSuitable: Boolean get() = refusals.all { it.isNotice }

    companion object {
        const val MANY_LANGUAGES = "MULTI"
    }
}

/** A file of the library that a release could replace. */
@Poko
@Serializable
class PresentFileInfo(
    val id: MediaLinkId,
    /** Of the file, without its folder. */
    val name: String,
    /** Whether somebody has added it, and not the server. */
    val isOwn: Boolean = false,
    /** Null for older servers, which can't tell whether it has changed. */
    val sizeBytes: Long? = null,
    /** In milliseconds since 1970. */
    val modifiedAt: Long? = null,
)

/** The state of a search, its results come in one after the other. */
@Poko
@Serializable
class ReleaseSearchInfo(
    val id: ReleaseSearchId,
    val target: AcquisitionTarget? = null,
    val text: String? = null,
    val isRunning: Boolean,
    val startedAt: Instant,
    /** Until then its results can be downloaded. */
    val expiresAt: Instant,
    val providers: List<SearchedProvider> = emptyList(),
    /** The best one first. Without a title, the one with the most seeders or the newest. */
    val releases: List<FoundRelease> = emptyList(),
    /** Those that a person is asked about before a release replaces them. Null for older servers, which don't ask. */
    val files: List<PresentFileInfo>? = null,
    /** Of the policy that the order comes from. Null without a title, and when the policy is one of an older version. */
    val policyName: String? = null,
)

/** A release that isn't downloaded for a title without a person who knows what speaks against it. */
@Poko
@Serializable
class RefusedRelease(
    val release: FoundRelease,
    /** See [ReleaseSearchInfo.files]. */
    val files: List<PresentFileInfo> = emptyList(),
)

/** Downloads a result of a search. */
@Poko
@Serializable
class DownloadReleaseBody(
    /** See [FoundRelease.id]. */
    val releaseId: String,
    /**
     * What it's for. Null for the title of the search. A result of a search without a title is only downloaded then, and never
     * imported, renamed or removed.
     */
    val target: AcquisitionTarget? = null,
    /** Whether the person knows the reasons against it. Without that, only accepted releases are downloaded for a title. */
    val ignoresRefusals: Boolean = false,
    /** See [ReleaseEpisodeChoice.order]. It's used for all later releases of the show. */
    val episodeOrder: String? = null,
    /** Whether this torrent is seeded, see [DownloadClientSettings.seeds]. Null for what is set for the client. */
    val seeds: Boolean? = null,
    /** The requests that it's chosen for. Nothing is downloaded when somebody has decided against all of them. */
    val requestIds: Set<Int> = emptySet(),
    /**
     * The files that the person was shown and has agreed to replace, see [FoundRelease.filesToConfirm]. They only count as long as
     * nothing about them has changed. A release that would replace others that the server keeps is refused.
     */
    val replacedFiles: List<PresentFileInfo> = emptyList(),
    /** Of the [ReleaseFileOption] that was chosen, after the server has answered with a [ReleaseFileChoice]. */
    val fileId: String? = null,
)

/** A site that can be chosen for a search, without its settings. */
@Poko
@Serializable
class SearchableProvider(
    val id: ReleaseProviderId,
    val name: String,
    @Serializable(DownloadProtocolSerializer::class)
    val protocol: DownloadProtocol?,
    /** Of [SearchCategory], as text because newer servers can have others. */
    val categories: List<String> = emptyList(),
    /** Whether it can be searched for a text, and not only for titles. */
    val hasTextSearch: Boolean = true,
    val pausedUntil: Instant? = null,
)

@Poko
@Serializable
class SearchableProvidersResponse(
    val providers: List<SearchableProvider> = emptyList(),
)
