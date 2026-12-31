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
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RequestIssue
import anystream.models.RequestIssueSerializer
import anystream.models.RequestNews
import anystream.models.RequestNewsSerializer
import anystream.models.RequestProblem
import anystream.models.RequestProblemSerializer
import anystream.models.RequestProgress
import anystream.models.RequestProgressSerializer
import anystream.models.RequestScope
import anystream.models.RequestScopeSerializer
import anystream.models.RequestState
import anystream.models.RequestStateSerializer
import anystream.models.UserPublic
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

const val REQUEST_ANSWER_LENGTH_MAX = 500

/** What a user would like to have, for that user. */
@Poko
@Serializable
class MediaRequest(
    val id: Int,
    /** Of the movie or show at the metadata provider. */
    val remoteId: String,
    /** Null as long as the server doesn't have the title, or the user can't see it. */
    val metadataId: MetadataId? = null,
    val mediaKind: MediaKind,
    val title: String,
    val year: Int? = null,
    /** The complete address of the picture at the provider. */
    val posterUrl: String? = null,
    /** Null for all episodes of a show, and for movies. */
    val season: Int? = null,
    @Serializable(RequestProgressSerializer::class)
    val progress: RequestProgress? = null,
    /** How much is downloaded, from 0 to 1. Null when it isn't known. */
    val fraction: Float? = null,
    val secondsLeft: Long? = null,
    /** Which episodes are loading at the moment. Empty for movies and older servers. */
    val loading: List<LoadingEpisodes> = emptyList(),
    /** How many episodes were released. 0 for movies and as long as they aren't known, like the others. */
    val dueCount: Int = 0,
    /** How many of them can be played. */
    val hereCount: Int = 0,
    /** How many are released later. */
    val upcomingCount: Int = 0,
    /** When the next one is released. */
    val availableAt: Instant? = null,
    /** Whether the server downloads what isn't released yet. */
    val isPromised: Boolean = false,
    /** Whether something of it can be played. */
    val canPlay: Boolean = false,
    /** Why it was denied. */
    val answer: String? = null,
    val createdAt: Instant,
    @Serializable(RequestNewsSerializer::class)
    val news: RequestNews? = null,
    val newsAt: Instant? = null,
    /** Whether the user hasn't seen the [news]. */
    val isUnseen: Boolean = false,
    /** Whether something can still change. */
    val isActive: Boolean = false,
    val canWithdraw: Boolean = false,
)

/** A movie or show that can be requested. */
@Poko
@Serializable
class RequestTitle(
    val remoteId: String,
    val mediaKind: MediaKind,
    val title: String,
    val year: Int? = null,
    val overview: String? = null,
    /** The complete address of the picture at the provider. */
    val posterUrl: String? = null,
    /** Set when the server has it and the user can see it. */
    val metadataId: MetadataId? = null,
    val hasFiles: Boolean = false,
    /** The last one of the user for it. */
    val request: MediaRequest? = null,
)

/** What a user can request of a title. */
@Poko
@Serializable
class RequestOptions(
    val canRequest: Boolean = false,
    /** Whether somebody has to approve it. */
    val needsApproval: Boolean = true,
    /** Null for movies, and for shows without a regular season. */
    val latestSeason: SeasonOffer? = null,
    val allEpisodes: EpisodesOffer? = null,
    /** The last one of the user for the title. */
    val request: MediaRequest? = null,
    /** How many movies or episodes come back that somebody has deleted. Only for those who manage downloads. */
    val deletedCount: Int = 0,
)

@Poko
@Serializable
class SeasonOffer(
    val number: Int,
    val episodeCount: Int = 0,
    /** How many of them haven't aired yet. */
    val upcomingCount: Int = 0,
    /** Whether nothing of it is missing. */
    val isHere: Boolean = false,
    /** What the user has requested of it already. */
    val request: MediaRequest? = null,
    /** See [RequestOptions.deletedCount]. */
    val deletedCount: Int = 0,
)

@Poko
@Serializable
class EpisodesOffer(
    val seasonCount: Int = 0,
    val episodeCount: Int = 0,
    val isHere: Boolean = false,
    val request: MediaRequest? = null,
    /** See [RequestOptions.deletedCount]. */
    val deletedCount: Int = 0,
)

@Poko
@Serializable
class CreateRequestBody(
    /** From [RequestTitle], or the id of a title of the server. */
    val remoteId: String,
    /** Null for movies. For shows it's the latest season then. */
    @Serializable(RequestScopeSerializer::class)
    val scope: RequestScope? = null,
)

/** The newest first. */
@Poko
@Serializable
class RequestsResponse(
    val requests: List<MediaRequest> = emptyList(),
    val nextCursor: String? = null,
    /** Whether the user can request anything, see [RequestOptions.canRequest]. */
    val canRequest: Boolean = false,
)

/** The user knows the news of these requests. */
@Poko
@Serializable
class SeenRequestsBody(
    val ids: Set<Int>,
    /** The latest [MediaRequest.newsAt] that was shown. Later news stay unseen. */
    val until: Instant,
)

/** What several users would like to have, for those who manage downloads. */
@Poko
@Serializable
class RequestToReview(
    /** Of all requests for the same that are equally far. */
    val ids: Set<Int>,
    /** The oldest of them. */
    val request: MediaRequest,
    @Serializable(RequestStateSerializer::class)
    val state: RequestState? = null,
    @Serializable(RequestIssueSerializer::class)
    val issue: RequestIssue? = null,
    val requesters: List<UserPublic> = emptyList(),
    val needsApproval: Boolean = false,
    /** Whether the server looks for it by itself. */
    val isGranted: Boolean = false,
    /** What the server has found for it. */
    val status: WantedStatus? = null,
    /** Null when the server has decided, or the account is gone. */
    val decidedBy: UserPublic? = null,
    val decidedAt: Instant? = null,
    /** Its last download. */
    val acquisitionId: AcquisitionId? = null,
    /** Why it was denied the last time. */
    val earlierAnswer: String? = null,
    /** When it was denied the last time. */
    val deniedAt: Instant? = null,
    /** Whether it's possible for at least one of them now. */
    val canDeny: Boolean = false,
    /** Whether the server can stop looking for the rest, as something is here already. */
    val canStop: Boolean = false,
    /** Where its files go, null as long as that isn't decided. */
    val libraryName: String? = null,
)

@Poko
@Serializable
class RequestsToReviewResponse(
    val requests: List<RequestToReview> = emptyList(),
    val nextCursor: String? = null,
)

/** How many requests need somebody who manages downloads. */
@Poko
@Serializable
class RequestsCount(
    val waiting: Int = 0,
)

/** What an approval would mean. */
@Poko
@Serializable
class RequestReview(
    val request: RequestToReview,
    val libraries: List<RequestLibrary> = emptyList(),
    /** The one that is used when nobody chooses another. */
    val libraryId: LibraryId? = null,
    val qualityProfileId: QualityProfileId? = null,
    /** False when something was downloaded for it already, or somebody else wants it in its present quality. */
    val canChooseQuality: Boolean = false,
    /** How many were released and aren't here. */
    val missingCount: Int = 0,
    /** Of what is missing, estimated by the quality profile. */
    val missingBytes: Long = 0,
    /** How many files were deleted, so that approving brings them back. */
    val goneCount: Int = 0,
    val upcomingCount: Int = 0,
    /** On the disks that the files would go to, null when it isn't known. */
    val freeBytes: Long? = null,
)

@Poko
@Serializable
class RequestLibrary(
    val library: DownloadLibrary,
    /** Those who asked for it and can't use the library. */
    val withoutAccess: List<UserPublic> = emptyList(),
)

/** The server looks for releases of these requests from then on. */
@Poko
@Serializable
class ApproveRequestsBody(
    val ids: Set<Int>,
    /** Null for the usual one. */
    val libraryId: LibraryId? = null,
    /** Null for the default one, see [RequestReview.canChooseQuality]. */
    val qualityProfileId: QualityProfileId? = null,
)

@Poko
@Serializable
class DenyRequestsBody(
    val ids: Set<Int>,
    /** The users see it. At most [REQUEST_ANSWER_LENGTH_MAX] characters. */
    val reason: String? = null,
)

/** The server doesn't look for the rest anymore. */
@Poko
@Serializable
class StopRequestsBody(
    val ids: Set<Int>,
)

/** Which requests stay as they are, empty when all were changed. */
@Poko
@Serializable
class RequestsResult(
    val failures: Map<
        Int,
        @Serializable(RequestProblemSerializer::class)
        RequestProblem?,
    > = emptyMap(),
)

/** Asks for what releases have to be searched to choose one for requests. */
@Poko
@Serializable
class RequestTargetBody(
    val ids: Set<Int>,
    /** Of requests for all episodes. Null for the first one with something missing. */
    val season: Int? = null,
    val libraryId: LibraryId? = null,
    val qualityProfileId: QualityProfileId? = null,
)

@Poko
@Serializable
class RequestTarget(
    /** For [SearchReleasesBody.target]. */
    val target: AcquisitionTarget,
    /** Those that were asked for, empty for movies. */
    val seasons: List<RequestedSeason> = emptyList(),
)

@Poko
@Serializable
class RequestedSeason(
    val number: Int,
    val missingCount: Int = 0,
    val loadingCount: Int = 0,
    val hereCount: Int = 0,
    val upcomingCount: Int = 0,
)

/** The answer when something isn't possible with requests. */
@Poko
@Serializable
class RequestError(
    @Serializable(RequestProblemSerializer::class)
    val problem: RequestProblem?,
    /** What the server lacks for it, when that is the reason. Only for those who manage downloads. */
    @Serializable(RequestIssueSerializer::class)
    val serverIssue: RequestIssue? = null,
)
