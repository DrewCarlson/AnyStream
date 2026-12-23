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
package anystream.ui.video

import anystream.models.MediaLinkId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO

internal class HandoverPosition(
    val mediaLinkId: MediaLinkId,
    val position: Duration,
    val isPlaying: Boolean,
)

/** Lets another player continue at the same place, when playback moves to or from a TV. */
internal class PlayerHandover {
    private var last: HandoverPosition? = null

    fun leave(player: PlayerHandle) {
        // Before the duration is known, the player hasn't been told where to start.
        val canContinue = player.durationFlow.value > ZERO && player.stateFlow.value != PlayerHandle.State.ENDED
        last = player.mediaLinkIdFlow.value
            ?.takeIf { canContinue }
            ?.let { HandoverPosition(it, player.progressFlow.value, player.playWhenReadyFlow.value) }
    }

    fun take(mediaLinkId: MediaLinkId): HandoverPosition? = last?.takeIf { it.mediaLinkId == mediaLinkId }.also { last = null }
}
