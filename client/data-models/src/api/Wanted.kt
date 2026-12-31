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

import anystream.models.AcquisitionId
import anystream.models.AvailabilityBasis
import anystream.models.AvailabilityBasisSerializer
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.QualityProfileId
import anystream.models.RefusalReason
import anystream.models.RefusalReasonSerializer
import anystream.models.ReleaseNumbering
import anystream.models.ReleaseSearchId
import anystream.models.StartObstacle
import anystream.models.StartObstacleSerializer
import anystream.models.SuggestReason
import anystream.models.SuggestReasonSerializer
import anystream.models.TitleAvailability
import anystream.models.TolerantEnumSerializer
import anystream.models.WantedState
import anystream.models.WantedStateSerializer
import anystream.models.WantedVersionId
import dev.drewhamilton.poko.Poko
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.time.Instant

const val WANTED_VERSION_LABEL_LENGTH_MAX = 32
const val WANTED_SEARCH_COUNT_MAX = 100
const val WANTED_EPISODES_PAGE = 500

internal object TitleAvailabilitySerializer : TolerantEnumSerializer<TitleAvailability>(TitleAvailability.entries)

internal object MonitoringRuleSerializer : TolerantEnumSerializer<MonitoringRule>(MonitoringRule.entries)

internal object ReleaseNumberingSerializer : TolerantEnumSerializer<ReleaseNumbering>(ReleaseNumbering.entries)

/** A movie or show of the metadata provider. */
@Poko
@Serializable
class WantedLookupResult(
    /** For [AddWantedBody], also for titles that the server doesn't have. */
    val remoteId: String,
    val mediaKind: MediaKind,
    val title: String,
    val originalTitle: String? = null,
    val year: Int? = null,
    val overview: String? = null,
    /** The complete address of the picture at the provider. */
    val posterUrl: String? = null,
    /** Set when the server has it, maybe without files. */
    val metadataId: MetadataId? = null,
    val hasFiles: Boolean = false,
    /** Null when it isn't wanted, or not in a library of the user. */
    val wanted: WantedTitleInfo? = null,
)

@Poko
@Serializable
class WantedLookupResponse(
    val results: List<WantedLookupResult> = emptyList(),
)

/** Where a title goes, and in which quality. */
@Poko
@Serializable
class WantedVersion(
    /** Null for a new one. */
    val id: WantedVersionId? = null,
    val libraryId: LibraryId,
    /** Null for the folder that new titles of the library go to. */
    val directoryId: DirectoryId? = null,
    /** The folder of the title in it, null until something was imported. */
    val folder: String? = null,
    /** Null for the one that titles of this kind usually get. */
    val qualityProfileId: QualityProfileId? = null,
    /** Tells several versions apart, only shown when there are some. */
    val label: String? = null,
    /** Whether the server looks for it by itself. */
    val isMonitored: Boolean = false,
    /** The name of the program that still takes care of it, so the server doesn't. Ignored in requests, like [status]. */
    val managedBy: String? = null,
    val status: WantedStatus? = null,
    /**
     * Only in requests, whether a person has picked the [qualityProfileId]. Without that, the default one means the same as null for a
     * new title, as older apps always send it.
     */
    val isProfileChosen: Boolean = false,
)

/** How far the server is with a wanted version. */
@Poko
@Serializable
class WantedStatus(
    @Serializable(WantedStateSerializer::class)
    val state: WantedState?,
    /** From when on it's searched. Null when no date is known. */
    val availableAt: Instant? = null,
    @Serializable(AvailabilityBasisSerializer::class)
    val basis: AvailabilityBasis? = null,
    val nextSearchAt: Instant? = null,
    val lastSearchAt: Instant? = null,
    /** How many releases the last search has found. */
    val seenCount: Int = 0,
    /** The most common one against them. */
    @Serializable(RefusalReasonSerializer::class)
    val topReason: RefusalReason? = null,
    /** Whether somebody has asked for a search that hasn't ended yet. */
    val isSearching: Boolean = false,
    /** Whether no site has answered the last search, which is repeated then. */
    val isUnanswered: Boolean = false,
    /** When a release appeared before it's available. */
    val earlyReleaseAt: Instant? = null,
    @Serializable(SuggestReasonSerializer::class)
    val suggestsBecause: SuggestReason? = null,
    /** The best release that is stored, a person can download it. */
    val suggestion: WantedSuggestion? = null,
    /** When the [suggestion] is downloaded unless a better one appears. Null when it waits for something else, like space. */
    val waitsUntil: Instant? = null,
    /** The download that is running or needs attention. */
    val acquisitionId: AcquisitionId? = null,
    /** Why nothing starts by itself. */
    @Serializable(StartObstacleSerializer::class)
    val obstacle: StartObstacle? = null,
    /** Whether a person restored or chose the present file, so it isn't replaced. */
    val keepsFile: Boolean = false,
    /** Whether nobody knows how good the present file is, so it isn't replaced. */
    val isSourceUnknown: Boolean = false,
    /** Like `720p WEB-DL`, of the present file when a better one is possible. */
    val presentQuality: String? = null,
    /** From which quality on a file isn't replaced anymore. */
    val targetQuality: String? = null,
    /** Whether the server looks for it because somebody has requested it. */
    val isRequested: Boolean = false,
    /** Whether the sites were asked for it at least once. Null for older servers. */
    val wasSearched: Boolean? = null,
    /** Whether nothing else is looked for until somebody takes care of the download with the [acquisitionId]. */
    val isSearchPaused: Boolean = false,
)

/** A release that was found and not downloaded. */
@Poko
@Serializable
class WantedSuggestion(
    val searchId: ReleaseSearchId,
    val releaseTitle: String,
    /** Like `1080p WEB-DL`. */
    val quality: String? = null,
    val sizeBytes: Long? = null,
    val providerName: String? = null,
    val foundAt: Instant,
    /** How many others there are. */
    val otherCount: Int = 0,
    /** How many episodes it would bring, 0 for movies. */
    val episodeCount: Int = 0,
    /** Whether its site needs thanks for downloads, which have to be allowed in its settings before. */
    val needsThanks: Boolean = false,
)

/** Adds a movie or show, with everything that is known about it. Adding it again only adds another library. */
@Poko
@Serializable
class AddWantedBody(
    /** From [WantedLookupResult], or the id of a title of the server. */
    val remoteId: String,
    val version: WantedVersion,
    @Serializable(TitleAvailabilitySerializer::class)
    val availability: TitleAvailability? = null,
    @Serializable(MonitoringRuleSerializer::class)
    val rule: MonitoringRule? = null,
    @Serializable(ReleaseNumberingSerializer::class)
    val numbering: ReleaseNumbering? = null,
    /** The only monitored seasons of a show, null when the [rule] decides. */
    val seasons: Set<Int>? = null,
    /** Whether episodes that have aired already are downloaded too. Otherwise they're only suggested. */
    val includesMissing: Boolean = false,
    /** What a person has seen before. When something else would be searched by now, nothing changes and the answer is a new preview. */
    val expected: MonitoringPreview? = null,
)

@Poko
@Serializable
class WantedTitleInfo(
    val metadataId: MetadataId,
    @Serializable(TitleAvailabilitySerializer::class)
    val availability: TitleAvailability? = null,
    @Serializable(MonitoringRuleSerializer::class)
    val rule: MonitoringRule? = null,
    @Serializable(ReleaseNumberingSerializer::class)
    val numbering: ReleaseNumbering? = null,
    /** Usually one. */
    val versions: List<WantedVersion> = emptyList(),
    /** Seasons that differ from the [rule], and whether they're monitored. */
    val chosenSeasons: Map<Int, Boolean> = emptyMap(),
    /** How many episodes differ from the [rule] and their season. */
    val chosenEpisodeCount: Int = 0,
    /** Whether seasons were chosen in another order of the show, so that they have to be chosen again. */
    val hasOtherOrder: Boolean = false,
    /** Whether sites have another show of the same name, and nobody has said yet which releases are right. */
    val hasNamesake: Boolean = false,
)

/** Replaces everything that is set for a wanted title. */
@Poko
@Serializable
class UpdateWantedBody(
    @Serializable(TitleAvailabilitySerializer::class)
    val availability: TitleAvailability? = null,
    @Serializable(MonitoringRuleSerializer::class)
    val rule: MonitoringRule? = null,
    @Serializable(ReleaseNumberingSerializer::class)
    val numbering: ReleaseNumbering? = null,
    /** Limited users only get, and only change, those in their libraries. */
    val versions: List<WantedVersion>,
    /** For what this turns on, see [AddWantedBody.includesMissing]. */
    val includesMissing: Boolean = false,
    /** Whether seasons and episodes that were chosen separately stay so. */
    val keepsChoices: Boolean = true,
    /** What a person has seen before. When something else would be searched by now, nothing changes and the answer is a new preview. */
    val expected: MonitoringPreview? = null,
)

/** A movie or episode in one version. */
@Poko
@Serializable
class WantedKey(
    val versionId: WantedVersionId,
    /** The movie or episode. Searches also accept a season or show. */
    val metadataId: MetadataId,
)

@Poko
@Serializable
class WantedListItem(
    val metadataId: MetadataId,
    val title: String,
    val year: Int? = null,
    val libraryName: String,
    /** Its [WantedVersion.status] is always set for movies. */
    val version: WantedVersion,
    val kind: MediaKind = MediaKind.MOVIE,
    /** Of the episodes of a show, without the states that have none. */
    val counts: List<WantedCount> = emptyList(),
    /** Of the next episode of a show. */
    val nextAirDate: LocalDate? = null,
)

@Poko
@Serializable
class WantedEpisodeItem(
    val id: MetadataId,
    val season: Int,
    val number: Int,
    val title: String? = null,
    val isMonitored: Boolean = false,
    val status: WantedStatus,
)

/** Episodes of one version of a show, at most [WANTED_EPISODES_PAGE]. */
@Poko
@Serializable
class WantedEpisodesResponse(
    val items: List<WantedEpisodeItem> = emptyList(),
    val nextCursor: String? = null,
)

/** Chooses seasons and episodes that differ from the rule of their show. */
@Poko
@Serializable
class UpdateEpisodesBody(
    val seasons: Set<Int> = emptySet(),
    val episodeIds: Set<MetadataId> = emptySet(),
    /** Null to follow the rule again. */
    val isMonitored: Boolean?,
    /** For what this turns on, see [AddWantedBody.includesMissing]. */
    val includesMissing: Boolean = false,
    /** What a person has seen before. When something else would be searched by now, nothing changes and the answer is a new preview. */
    val expected: MonitoringPreview? = null,
)

/** Whether releases need more than the name of a show, because another one is called the same. */
@Poko
@Serializable
class UpdateNamesakeBody(
    val hasNamesake: Boolean,
)

/** How the episodes of a season are wanted. */
@Poko
@Serializable
class SeasonWanted(
    /** By their ids. Of several versions, the one that needs the most attention. */
    val episodes: Map<MetadataId, WantedStatus> = emptyMap(),
    /** Null when it's different for its episodes. */
    val isMonitored: Boolean? = null,
    /** How many files were deleted, so that their episodes aren't downloaded again. */
    val goneCount: Int = 0,
)

/** How the episodes of a show are wanted. */
@Poko
@Serializable
class ShowWanted(
    /** Without the states that have none. */
    val counts: List<WantedCount> = emptyList(),
    val nextAirDate: LocalDate? = null,
)

@Poko
@Serializable
class WantedCount(
    @Serializable(WantedStateSerializer::class)
    val state: WantedState?,
    val count: Int,
)

@Poko
@Serializable
class WantedListResponse(
    val items: List<WantedListItem> = emptyList(),
    /** Of all titles that the user can see, without the states that have none. */
    val counts: List<WantedCount> = emptyList(),
    val nextCursor: String? = null,
)

/** Changes many titles at once. What is null stays. */
@Poko
@Serializable
class UpdateMonitoringBody(
    val metadataIds: List<MetadataId>,
    val isMonitored: Boolean? = null,
    val qualityProfileId: QualityProfileId? = null,
    @Serializable(TitleAvailabilitySerializer::class)
    val availability: TitleAvailability? = null,
    /** Only for titles without a file, others stay in the library that has it. Null for the usual one. */
    val libraryId: LibraryId? = null,
    /** Only for shows. */
    @Serializable(MonitoringRuleSerializer::class)
    val rule: MonitoringRule? = null,
    /** The only monitored seasons of a single show, null when the [rule] decides. All that was chosen separately before ends then. */
    val seasons: Set<Int>? = null,
    /** Whether seasons and episodes that were chosen separately stay so. */
    val keepsChoices: Boolean = true,
    /** For episodes that this turns on, see [AddWantedBody.includesMissing]. */
    val includesMissing: Boolean = false,
    /** What a person has seen before. When something else would be searched by now, nothing changes and the answer is a new preview. */
    val expected: MonitoringPreview? = null,
)

/** What a request would turn on. The bodies that have an `expected` one can be sent as a preview first. */
@Poko
@Serializable
class MonitoringPreview(
    /** How many are available and have no file. */
    val missingCount: Int = 0,
    /** How many have a file that could be replaced by a better one. */
    val upgradeCount: Int = 0,
    /** Of what is missing, estimated by the quality profile. */
    val missingBytes: Long = 0,
    /** How many files were deleted, so that they stay away. */
    val goneCount: Int = 0,
    /** On the disks that the files would go to, null when it isn't known. */
    val freeBytes: Long? = null,
)

@Poko
@Serializable
class SearchWantedBody(
    /** At most [WANTED_SEARCH_COUNT_MAX]. */
    val items: List<WantedKey>,
    /** Whether titles are searched that aren't available yet. */
    val ignoresDate: Boolean = false,
    /** Whether a deleted file should come back, even as the release that it was before. */
    val downloadsAgain: Boolean = false,
    /** Whether they are what is left to search of a season or show, so that deleted and chosen files stay, also with a single item. */
    val isGroup: Boolean = false,
)

@Poko
@Serializable
class SearchNowResponse(
    /** What isn't searched. */
    val leftOut: List<LeftOutItem> = emptyList(),
)

@Poko
@Serializable
class LeftOutItem(
    val item: WantedKey,
    val title: String,
    /** Like [RefusalReason.NOT_AVAILABLE_YET]. */
    @Serializable(RefusalReasonSerializer::class)
    val reason: RefusalReason?,
    val availableAt: Instant? = null,
    /** How sure the date is. */
    @Serializable(AvailabilityBasisSerializer::class)
    val basis: AvailabilityBasis? = null,
)

/** Which of several files belongs to a version. The server doesn't replace it by itself anymore. */
@Poko
@Serializable
class ChooseFileBody(
    val versionId: WantedVersionId,
    val mediaLinkId: MediaLinkId,
    /** The episode, required for shows. */
    val itemId: MetadataId? = null,
)

/** Why a file can't belong to a version of a show: it would take files away from these episodes. */
@Poko
@Serializable
class ChooseFileConflict(
    val episodes: List<AcquisitionEpisode>,
)
