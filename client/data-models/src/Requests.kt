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
package anystream.models

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

/** Who decides about requests. */
enum class RequestMode {
    /** Whoever manages downloads. */
    APPROVE,

    /** The server starts a download as soon as somebody requests a title. */
    AUTOMATIC,
}

/** How far the decision about a request is. What people see of its downloads is a [RequestProgress]. */
enum class RequestState {
    /** Somebody has to decide. */
    OPEN,

    /** Somebody said yes, and no download has started yet. */
    STARTING,

    /** A download has started. */
    APPROVED,

    /** Everything that was released is here, or somebody has stopped the rest. */
    AVAILABLE,
    DENIED,

    /** By the user who asked for it. */
    WITHDRAWN,

    /** Somebody has removed the title from the server before anything of it was here. */
    ENDED,
    ;

    /** Whether it doesn't change anymore. */
    val isFinal: Boolean get() = this == DENIED || this == WITHDRAWN || this == ENDED
}

internal object RequestStateSerializer : TolerantEnumSerializer<RequestState>(RequestState.entries)

/** What users can choose of a show. */
enum class RequestScope {
    LATEST_SEASON,

    /** Also those that are added later, but no specials. */
    ALL_EPISODES,
}

internal object RequestScopeSerializer : TolerantEnumSerializer<RequestScope>(RequestScope.entries)

/** What a user is told about a request. */
enum class RequestNews {
    APPROVED,
    DENIED,

    /** The first part of it can be played. */
    READY,
    ENDED,
}

internal object RequestNewsSerializer : TolerantEnumSerializer<RequestNews>(RequestNews.entries)

/** What users see of their requests. The server works it out from the request, the files and the downloads. */
enum class RequestProgress {
    WAITING_FOR_APPROVAL,
    SEARCHING,

    /** The server keeps looking. */
    NOT_FOUND_YET,
    NOT_RELEASED,

    /** All downloads of the server are. */
    PAUSED,
    STARTING,
    DOWNLOADING,
    IMPORTING,

    /** Something is here, and nobody looks for the rest. */
    INCOMPLETE,

    /** Somebody who manages downloads has to do something. */
    PROBLEM,
    READY,
    DENIED,
    ENDED,
}

internal object RequestProgressSerializer : TolerantEnumSerializer<RequestProgress>(RequestProgress.entries)

/** What keeps a request from going on, only for those who manage downloads. */
enum class RequestIssue(
    /** Whether it only goes on when somebody does something about it. */
    val needsPerson: Boolean,
) {
    NOT_RELEASED(needsPerson = false),
    NOTHING_FOUND(needsPerson = false),
    NOTHING_SUITABLE(needsPerson = false),

    /** No site has answered. */
    NO_ANSWER(needsPerson = false),

    /** The sites have had as many searches as they get for now. */
    SITES_LIMITED(needsPerson = false),

    /** Enough others are loading. */
    NO_PLACE(needsPerson = false),
    DOWNLOADS_PAUSED(needsPerson = false),

    /** After too many failures. */
    DOWNLOADS_STOPPED(needsPerson = false),
    CLOCK_WRONG(needsPerson = false),
    PROVIDER_UNREACHABLE(needsPerson = false),
    LIBRARY_DISCONNECTED(needsPerson = false),

    /** The user can't use any library for it. */
    NO_LIBRARY(needsPerson = true),
    LIBRARY_NOT_SET_UP(needsPerson = true),
    NO_CLIENT(needsPerson = true),
    NO_SITES(needsPerson = true),
    NO_SPACE(needsPerson = true),
    SPACE_UNKNOWN(needsPerson = true),
    TITLE_NOT_FOUND(needsPerson = true),

    /** The user isn't old enough for it by now. */
    NOT_ALLOWED(needsPerson = true),

    /** The user can't sign in and watch anymore. */
    NO_ACCESS(needsPerson = true),

    /** Somebody has deleted a file of it, so that the server doesn't bring it back by itself. */
    WAS_DELETED(needsPerson = true),

    /** Another program still takes care of it. */
    MANAGED_ELSEWHERE(needsPerson = true),

    /** The server isn't sure about it. */
    NEEDS_CHOICE(needsPerson = true),
    DOWNLOAD_FAILED(needsPerson = true),
    DOWNLOAD_CANCELLED(needsPerson = true),

    /** Something is missing, and nobody looks for it. */
    INCOMPLETE(needsPerson = true),

    /** Its download does. That one is counted with the downloads already. */
    NEEDS_ATTENTION(needsPerson = false),
}

internal object RequestIssueSerializer : TolerantEnumSerializer<RequestIssue>(RequestIssue.entries)

/** Why something isn't possible with a request. */
enum class RequestProblem {
    REQUEST_NOT_FOUND,

    /** Also for titles that the user isn't old enough for. */
    TITLE_NOT_FOUND,
    ALREADY_HERE,

    /** The server can't download anything for the user, or the show has no regular season. */
    NOT_REQUESTABLE,

    /** The user has requested enough for a day. */
    TOO_MANY,
    ALREADY_DECIDED,

    /** Also when something of it is here already. */
    DOWNLOAD_STARTED,

    /** The user who asked can't use the library. */
    NO_LIBRARY,

    /** The user who asked isn't old enough for it. */
    NOT_ALLOWED,

    /** The user who asked can't sign in and watch anymore. */
    NO_ACCESS,
    PROVIDER_UNREACHABLE,
}

internal object RequestProblemSerializer : TolerantEnumSerializer<RequestProblem>(RequestProblem.entries)

/** Which requests the list of those who manage downloads has. */
enum class RequestFilter {
    /** Those that somebody has to decide about, the oldest first. */
    OPEN,

    /** Those that are on their way, or need somebody. */
    ACTIVE,

    /** All others, the newest first. */
    DONE,
}

/** What a request has changed about a movie or episode, so that it can be undone. */
@Poko
@Serializable
class GrantedItemChange(
    val metadataId: MetadataId,
    /** Whether its file was deleted, so that the server didn't look for it. */
    val wasGone: Boolean = false,
    /** Whether that file was chosen by a person. */
    val keptFile: Boolean = false,
    /** Why its releases were only suggested. */
    @Serializable(SuggestReasonSerializer::class)
    val suggestedBecause: SuggestReason? = null,
)

/** What a person has turned off of a show after a request was granted. It stays off for the request, whatever is chosen for the show later. */
@Poko
@Serializable
class RefusedEpisodes(
    val seasons: Set<Int> = emptySet(),
    /** The order that the [seasons] belong to, empty for the usual one. */
    val episodeOrder: String = "",
    val episodeIds: Set<MetadataId> = emptySet(),
)
