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

import anystream.client.AnyStreamClient
import anystream.client.json
import anystream.models.MediaExtras
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.RequestIssue
import anystream.models.RequestNews
import anystream.models.RequestProgress
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.MediaRequest
import anystream.models.api.MovieResponse
import anystream.models.api.RequestToReview
import anystream.models.api.RequestsResponse
import anystream.models.api.RequestsToReviewResponse
import anystream.presentation.FakeServer
import anystream.presentation.episode
import anystream.presentation.link
import io.ktor.http.HttpMethod
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

internal const val REQUESTS = "/api/requests"
internal val start = Instant.parse("2026-06-10T10:00:00Z")
internal val anna = UserPublic(UserId("anna"), "anna", "Anna")
internal val ben = UserPublic(UserId("ben"), "ben", "Ben")

internal fun request(
    id: Int = 1,
    remoteId: String = "wire:movie:$id",
    metadataId: String? = null,
    kind: MediaKind = MediaKind.MOVIE,
    title: String = "Dune",
    season: Int? = null,
    progress: RequestProgress? = RequestProgress.WAITING_FOR_APPROVAL,
    fraction: Float? = null,
    secondsLeft: Long? = null,
    due: Int = 0,
    here: Int = 0,
    upcoming: Int = 0,
    availableAt: Instant? = null,
    isPromised: Boolean = false,
    canPlay: Boolean = false,
    answer: String? = null,
    createdAt: Instant = start + id.minutes,
    news: RequestNews? = null,
    newsAt: Instant? = null,
    isActive: Boolean = progress != RequestProgress.DENIED && progress != RequestProgress.ENDED,
    canWithdraw: Boolean = false,
) = MediaRequest(
    id = id,
    remoteId = remoteId,
    metadataId = metadataId?.let(::MetadataId),
    mediaKind = kind,
    title = title,
    season = season,
    progress = progress,
    fraction = fraction,
    secondsLeft = secondsLeft,
    dueCount = due,
    hereCount = here,
    upcomingCount = upcoming,
    availableAt = availableAt,
    isPromised = isPromised,
    canPlay = canPlay,
    answer = answer,
    createdAt = createdAt,
    news = news,
    newsAt = newsAt,
    isUnseen = news != null,
    isActive = isActive,
    canWithdraw = canWithdraw,
)

internal fun toReview(
    request: MediaRequest,
    state: RequestState = RequestState.OPEN,
    issue: RequestIssue? = null,
    requesters: List<UserPublic> = listOf(anna),
    isGranted: Boolean = false,
    ids: Set<Int> = setOf(request.id),
    canDeny: Boolean = false,
    canStop: Boolean = false,
    libraryName: String? = null,
) = RequestToReview(
    ids = ids,
    request = request,
    state = state,
    issue = issue,
    requesters = requesters,
    isGranted = isGranted,
    canDeny = canDeny,
    canStop = canStop,
    libraryName = libraryName,
)

internal fun movie(
    id: String,
    files: List<MediaLink> = emptyList(),
    genres: List<String> = emptyList(),
) = MovieResponse(
    Movie(
        id = MetadataId(id),
        title = "Dune",
        overview = "",
        tmdbId = 1,
        imdbId = null,
        runtime = 90.minutes,
        releaseDate = null,
        createdAt = start,
        contentRating = null,
    ),
    mediaLinks = files,
    extras = MediaExtras(genreNames = genres),
)

internal val movieFile = link(episode(1, 1), id = "file")

/** Its answers, which a test changes while a page is open. */
internal class FakeRequests(
    val server: FakeServer = FakeServer(),
) {
    @Volatile
    var own: List<MediaRequest> = emptyList()

    /** What a new request is answered with. */
    @Volatile
    var created: MediaRequest = request()

    @Volatile
    var rows: Map<String, List<RequestToReview>> = emptyMap()

    init {
        server.bodies[REQUESTS] = {
            if (server.requests.last { it.url.encodedPath == REQUESTS }.method == HttpMethod.Post) {
                json.encodeToString(created)
            } else {
                json.encodeToString(RequestsResponse(own, canRequest = true))
            }
        }
        server.bodies["$REQUESTS/all"] = {
            val state = server.requests
                .last { it.url.encodedPath == "$REQUESTS/all" }
                .url.parameters["state"]
            json.encodeToString(RequestsToReviewResponse(rows[state].orEmpty()))
        }
        server.bodies["$REQUESTS/seen"] = { "" }
    }

    fun client(vararg permissions: Permission): AnyStreamClient =
        server.client().also { server.session.writePermissions(permissions.toSet() + Permission.ViewCollection) }
}
