/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

@Serializable
data class AddTorrentBody(
    val magnetUrl: String,
)

enum class TorrentProblem {
    /** The server has no address of a qBittorrent. */
    NOT_CONFIGURED,
    UNREACHABLE,

    /** The name or password is wrong, or qBittorrent blocks the server after too many failed logins. */
    LOGIN_REFUSED,

    /** Something else has that address, or the version isn't supported. */
    UNEXPECTED_ANSWER,
    INVALID_MAGNET_LINK,
    ALREADY_ADDED,
    NOT_FOUND,
}

/** The answer of all requests for torrents that failed. */
@Serializable
data class TorrentError(
    val problem: TorrentProblem,
)
