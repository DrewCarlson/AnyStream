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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Duration

/** The longest text of a [SessionCommand.Message], also when a stream is stopped. */
const val MAX_SESSION_MESSAGE = 200

/** What a stream needed over the last ten minutes, the oldest value is first. Both lists have the same length. */
@Serializable
data class SessionGraph(
    /** Between two values. */
    val interval: Duration,
    /** In bits per second. */
    val bandwidth: List<Long> = emptyList(),
    /** How fast it is converted, 1 is as fast as it is played. Null while nothing had to be converted. */
    val speed: List<Float?> = emptyList(),
)

/** What an administrator can do with a stream, if [canControl][anystream.models.PlaybackSession.canControl] is true. */
@Serializable
sealed interface SessionCommand {
    /** For everyone who watches together. */
    @Serializable
    @SerialName("pause")
    data object Pause : SessionCommand

    @Serializable
    @SerialName("resume")
    data object Resume : SessionCommand

    /** @param text shown over the video for some seconds, up to [MAX_SESSION_MESSAGE] characters. */
    @Serializable
    @SerialName("message")
    data class Message(
        val text: String,
    ) : SessionCommand
}
