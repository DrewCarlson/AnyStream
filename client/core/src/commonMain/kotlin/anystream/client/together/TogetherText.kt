/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.client.together

import anystream.models.api.GroupMember
import anystream.models.api.RemoteDevice
import anystream.models.api.RemotePlayer
import anystream.models.api.WatchGroup
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO

/** Null while nobody has to wait. */
val WatchGroup.waitingText: String?
    get() {
        val names = waitingFor.map { if (it.isYou) "you" else it.name }.distinct()
        return when (names.size) {
            0 -> null
            1 -> "Waiting for ${names.single()}"
            else -> "Waiting for ${names.dropLast(1).joinToString()} and ${names.last()}"
        }
    }

val GroupMember.label: String get() = if (isYou) "$name (you)" else listOfNotNull(name, device).joinToString(" · ")

val GroupMember.status: String
    get() = when {
        !isConnected -> "Connection lost"
        isReady -> "Watching"
        else -> "Loading"
    }

val RemotePlayer.fullTitle: String get() = listOfNotNull(title.ifEmpty { "Something" }, subtitle).joinToString(" · ")

/** What it does, for the list of devices. */
val RemoteDevice.status: String
    get() {
        val player = player ?: return client ?: "Nothing is playing"
        return (if (player.isPlaying) "Playing " else "Paused ") + player.fullTitle
    }

/** @param elapsed since it was received. */
fun RemotePlayer.positionAfter(elapsed: Duration): Duration {
    val moved = position + if (isPlaying && !isBuffering) elapsed else ZERO
    return if (duration > ZERO) moved.coerceAtMost(duration) else moved
}
