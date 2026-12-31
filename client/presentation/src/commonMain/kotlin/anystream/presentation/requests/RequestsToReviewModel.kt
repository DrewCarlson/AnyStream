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
package anystream.presentation.requests

import anystream.models.LibraryId
import anystream.models.QualityProfileId
import anystream.models.RequestFilter
import anystream.models.api.MediaRequest
import anystream.models.api.RequestToReview
import anystream.presentation.core.ScreenModel
import anystream.presentation.releases.ReleaseListModel
import anystream.presentation.releases.VersionChoice
import anystream.presentation.server.ServerFeedback
import anystream.presentation.settings.things.ThingQuestion
import anystream.routing.Routes

/** What all users have requested, for those who manage downloads. */
data class RequestsToReviewModel(
    val filter: RequestFilter = RequestFilter.OPEN,
    val onFilter: (RequestFilter) -> Unit = {},
    /** Null until they are loaded. */
    val requests: List<RequestRow>? = null,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val failure: String? = null,
    /** Whether the user doesn't manage downloads. */
    val isForbidden: Boolean = false,
    /** For the menu, null when nothing waits for an approval. */
    val approveAll: ApproveAllModel? = null,
    /** Above the list once the server approves new requests by itself, while older ones still wait. */
    val waiting: ApproveAllModel? = null,
    /** Shown while somebody looks at one of them. */
    val review: RequestReviewModel? = null,
    /** Shown while a release is chosen. */
    val releases: RequestReleasesModel? = null,
    /** Shown while somebody denies one. */
    val denial: DenialModel? = null,
    /** Shown before the server stops looking for a title. */
    val question: ThingQuestion? = null,
    val feedback: ServerFeedback = ServerFeedback(),
    val onLoadMore: () -> Unit = {},
    val onRetry: () -> Unit = {},
) : ScreenModel {
    /** In place of the list when it is empty. */
    val emptyTitle: String
        get() = when (filter) {
            RequestFilter.OPEN -> "No requests to approve"
            RequestFilter.ACTIVE -> "No requests in progress"
            RequestFilter.DONE -> "No requests yet"
        }

    companion object {
        /** Where there is no list of releases. */
        const val CHOOSE_ELSEWHERE = "Choose a release on your phone or in the browser."
    }
}

data class RequestRow(
    val item: RequestToReview,
    /** Like "Anna and 2 more · yesterday · Movies". */
    val asked: String = listOfNotNull(item.askedText(), item.libraryName).joinToString(" · "),
    /** How far it is, null when [issue] says it all. */
    val status: RequestStatus? = null,
    /** Why it doesn't go on. */
    val issue: String? = null,
    /** Whether the [issue] is nothing to worry about. */
    val isIssueExpected: Boolean = false,
    /** Like "Denied on March 3: Too long". */
    val earlier: String? = null,
    /** The first one is the main one. */
    val buttons: List<RequestAction> = emptyList(),
    val menu: List<RequestAction> = emptyList(),
    val isBusy: Boolean = false,
    val onAction: (RequestAction) -> Unit = {},
) {
    /** Stays the same while the request goes on. */
    val key: Int get() = item.request.id
    val request: MediaRequest get() = item.request

    /** Like "Season 5", null for movies. */
    val scope: String? get() = request.scopeLabel
    val route: Routes get() = request.route
}

enum class RequestAction(
    val label: String,
) {
    /** Finds a download by itself. */
    APPROVE("Approve"),
    CHOOSE_RELEASE("Choose a release"),
    DENY("Deny"),
    OPTIONS("Library and quality…"),
    TRY_AGAIN("Try again"),
    FIND_REST("Find the rest automatically"),

    /** Leads to the downloads of the server, the client opens it. */
    SHOW_DOWNLOAD("Show download"),
    STOP_LOOKING("Stop looking"),
}

data class ApproveAllModel(
    val count: Int,
    /** Like "3 of them were deleted earlier.", null when none was. */
    val note: String? = null,
    val onApprove: () -> Unit = {},
) {
    val question: String get() = "Approve ${requests(count)}?"

    /** For [RequestsToReviewModel.waiting]. */
    val text: String get() = "${requests(count)} ${if (count == 1) "is" else "are"} still waiting."

    companion object {
        const val LABEL = "Approve all"
    }
}

/** What an approval means, and where it goes. */
data class RequestReviewModel(
    val item: RequestToReview,
    val asked: String = item.askedText(),
    /** Like "10 episodes · about 32 GB · 410 GB free", null until it is known. */
    val summary: String? = null,
    /** Whether the disk is too small for it. */
    val hasLittleSpace: Boolean = false,
    /** When it is released, null when it was. */
    val release: String? = null,
    /** Null until they are known, and not shown when there is only one. */
    val library: VersionChoice<LibraryId>? = null,
    /** Null when it can't be chosen. */
    val quality: VersionChoice<QualityProfileId>? = null,
    /** What is special about it, one line each. */
    val notes: List<String> = emptyList(),
    /** "Find automatically", or "Download when available". */
    val confirmLabel: String = "Find automatically",
    val canApprove: Boolean = false,
    val isBusy: Boolean = false,
    val error: String? = null,
    /** Whether what the approval means is on its way. */
    val isLoading: Boolean = false,
    /** Set when it couldn't be loaded. */
    val onRetry: (() -> Unit)? = null,
    val onApprove: () -> Unit = {},
    val onChooseRelease: () -> Unit = {},
    val onClose: () -> Unit = {},
)

/** The releases to choose from for a request. */
data class RequestReleasesModel(
    /** Like "Releases for The Bear". */
    val heading: String,
    /** Null until it is known what to search for. */
    val releases: ReleaseListModel? = null,
    /** Those that were requested. Only shown when there are several. */
    val seasons: List<RequestedSeasonModel> = emptyList(),
    val onSelectSeason: (Int) -> Unit = {},
    /** Set when it couldn't be loaded what to search for. */
    val failure: String? = null,
    val onRetry: () -> Unit = {},
    /** Opens the settings of the file names, when they are missing and the user can set them up. */
    val onSetUpFileNames: (() -> Unit)? = null,
    val error: String? = null,
    val isBusy: Boolean = false,
    /** The server looks for what is still missing, null when nothing is. */
    val onFindRest: (() -> Unit)? = null,
    /** Whether something was added, so that the button says "Done" and not "Close". */
    val hasAdded: Boolean = false,
    val onClose: () -> Unit = {},
)

data class RequestedSeasonModel(
    val number: Int,
    /** Like "Season 2". */
    val label: String,
    /** Like "10 missing" or "added". */
    val text: String,
    val isSelected: Boolean = false,
)

data class DenialModel(
    /** Like "Deny "Dune"?". */
    val question: String,
    /** Like "Anna will see it.". */
    val note: String,
    val reason: String = "",
    val isBusy: Boolean = false,
    val error: String? = null,
    val onReasonChanged: (String) -> Unit = {},
    val onDeny: () -> Unit = {},
    val onClose: () -> Unit = {},
)
