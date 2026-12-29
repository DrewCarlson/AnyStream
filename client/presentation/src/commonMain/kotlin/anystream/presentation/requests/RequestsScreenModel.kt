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

import anystream.models.api.MediaRequest
import anystream.presentation.core.ScreenModel
import anystream.presentation.server.ServerFeedback
import anystream.routing.Routes

/** What the user has requested, the newest first. */
data class RequestsScreenModel(
    /** Null until they are loaded. */
    val requests: List<RequestItem>? = null,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val failure: String? = null,
    val feedback: ServerFeedback = ServerFeedback(),
    val onLoadMore: () -> Unit = {},
    val onRetry: () -> Unit = {},
) : ScreenModel {
    companion object {
        const val EMPTY_TITLE = "No requests yet"
        const val EMPTY_TEXT = "Search for a movie or show that isn't in your library."
    }
}

data class RequestItem(
    val request: MediaRequest,
    /** Null for something that only newer servers know. */
    val status: RequestStatus? = null,
    /** Like "Requested yesterday". */
    val asked: String = request.askedText(),
    /** Whether the user hasn't seen the news of it before. */
    val isNew: Boolean = false,
    val isBusy: Boolean = false,
    /** Has to be confirmed with [MediaRequest.withdrawQuestion]. */
    val onWithdraw: (() -> Unit)? = null,
    /** For those that were denied. */
    val onRequestAgain: (() -> Unit)? = null,
) {
    val id: Int get() = request.id

    /** Like "Season 5", null for movies. */
    val scope: String? get() = request.scopeLabel

    /** The page of the title. */
    val route: Routes get() = request.route
}

/** The page of its title, which can be one that the server doesn't have. */
val MediaRequest.route: Routes get() = metadataId?.let(Routes::Details) ?: Routes.NewTitle(remoteId)
