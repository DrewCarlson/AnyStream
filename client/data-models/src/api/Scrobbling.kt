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

import kotlinx.serialization.Serializable

/** Keeps what users watch or listen to in their account there. */
@Serializable
enum class ScrobbleService(
    val label: String,
    /** Otherwise it is for movies and episodes. */
    val isForMusic: Boolean,
    /** Whether users enter a token from there. Otherwise they allow the connection on a page of the service. */
    val needsToken: Boolean = false,
) {
    TRAKT("Trakt", isForMusic = false),
    LASTFM("Last.fm", isForMusic = true),
    LISTENBRAINZ("ListenBrainz", isForMusic = true, needsToken = true),
}

/** A service that the current user can connect, or has connected. */
@Serializable
data class ScrobbleConnection(
    val service: ScrobbleService,
    /** What the service calls the user, null when it isn't connected. */
    val accountName: String? = null,
    /** How many titles still have to be sent. */
    val waiting: Int = 0,
    /** Why the last attempt to send something has failed. */
    val problem: String? = null,
    /** Nothing is sent until the user connects the account again. */
    val isRejected: Boolean = false,
)

@Serializable
class ScrobbleTokenBody(
    val token: String,
)

/** The user allows the connection at [url], and enters [code] there unless it is null. */
@Serializable
data class ScrobbleLogin(
    val id: String,
    val url: String,
    val code: String? = null,
    /** How long to wait before asking for the [ScrobbleLoginState] again. */
    val intervalSeconds: Int,
)

@Serializable
enum class ScrobbleLoginState {
    WAITING,
    CONNECTED,

    /** It took too long, or the user has refused it. */
    ENDED,
}

@Serializable
class ScrobbleLoginResult(
    val state: ScrobbleLoginState,
)
