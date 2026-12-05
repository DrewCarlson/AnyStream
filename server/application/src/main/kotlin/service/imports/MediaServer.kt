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
package anystream.service.imports

import anystream.models.api.ImportServer
import kotlin.time.Duration
import kotlin.time.Instant

/** The other server can't be used, for a reason that administrators can do something about. */
internal class ImportException(
    override val message: String,
    /** What the server answered with. */
    val status: Int? = null,
) : Exception(message)

/** Called with what is done, and with the total when it is known. */
internal typealias OnProgress = (done: Int, total: Int?) -> Unit

/** Reads what users did on a server of another kind. All functions throw an [ImportException] when that isn't possible. */
internal interface MediaServer {
    suspend fun connect(): ConnectedServer

    /** The movies and episodes that a user has watched or rated, or can continue. */
    suspend fun findStates(
        userId: String,
        onProgress: OnProgress,
    ): List<RemoteState>

    /** The movies and shows that a user marked, those marked last come last if the server knows that. */
    suspend fun findFavorites(userId: String): List<RemoteTitle>

    suspend fun findPlaylists(userId: String): List<RemotePlaylist>
}

internal class ConnectedServer(
    /** The server has given it to itself. */
    val id: String,
    val view: ImportServer,
)

internal class RemoteIds(
    val tmdb: Int? = null,
    val imdb: String? = null,
)

internal sealed interface RemoteTitle {
    /** On the other server. */
    val id: String
    val name: String
}

internal class RemoteMovie(
    override val id: String,
    override val name: String,
    val ids: RemoteIds,
    val path: String?,
) : RemoteTitle

internal class RemoteShow(
    override val id: String,
    override val name: String,
    val ids: RemoteIds,
) : RemoteTitle

internal class RemoteEpisode(
    override val id: String,
    override val name: String,
    val show: RemoteShow,
    val season: Int?,
    /** More than one for a file with several episodes, null when they are unknown. */
    val numbers: IntRange?,
    val path: String?,
) : RemoteTitle

internal class RemoteState(
    val title: RemoteTitle,
    val isWatched: Boolean,
    /** Of the last change, null when the server doesn't know. */
    val changedAt: Instant?,
    val position: Duration? = null,
    val runtime: Duration? = null,
    /** From 0 to 10. */
    val rating: Double? = null,
)

/** @param titles movies and episodes in their order. */
internal class RemotePlaylist(
    val id: String,
    val name: String,
    val titles: List<RemoteTitle>,
)
