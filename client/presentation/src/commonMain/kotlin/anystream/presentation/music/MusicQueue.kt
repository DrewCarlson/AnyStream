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
package anystream.presentation.music

import anystream.models.api.MusicTrack
import kotlin.random.Random

enum class RepeatMode {
    OFF,
    ALL,
    ONE,
    ;

    fun next(): RepeatMode = entries[(ordinal + 1) % entries.size]
}

/** What is played, and what comes before and after it. */
data class MusicQueue(
    /** In the order they were chosen in, never empty. */
    val tracks: List<MusicTrack>,
    /** Indexes of [tracks] in the order they are played in. */
    private val order: List<Int>,
    /** An index of [order]. */
    private val position: Int,
    val isShuffled: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
) {
    init {
        require(position in order.indices && order.size == tracks.size)
    }

    val current: MusicTrack get() = tracks[order[position]]

    /** What the user asks for, which leaves a track that is repeated. */
    val next: MusicQueue?
        get() = when {
            position < order.lastIndex -> copy(position = position + 1)
            repeat == RepeatMode.OFF -> null
            else -> copy(position = 0)
        }

    val previous: MusicQueue?
        get() = when {
            position > 0 -> copy(position = position - 1)
            repeat == RepeatMode.OFF -> null
            else -> copy(position = order.lastIndex)
        }

    /** What plays once the current track is over, null at the end. */
    val following: MusicQueue? get() = if (repeat == RepeatMode.ONE) this else next

    fun restarted(): MusicQueue = copy(position = 0)

    /** The current track goes on, and every other one is played once after it. */
    fun withShuffle(
        isShuffled: Boolean,
        random: Random = Random,
    ): MusicQueue {
        val index = order[position]
        return if (isShuffled) {
            copy(order = listOf(index) + (tracks.indices - index).shuffled(random), position = 0, isShuffled = true)
        } else {
            copy(order = tracks.indices.toList(), position = index, isShuffled = false)
        }
    }

    companion object {
        fun of(
            tracks: List<MusicTrack>,
            startIndex: Int = 0,
        ) = MusicQueue(tracks, order = tracks.indices.toList(), position = startIndex)

        /** Any track can be the first one. */
        fun shuffled(
            tracks: List<MusicTrack>,
            random: Random = Random,
        ): MusicQueue = of(tracks, random.nextInt(tracks.size)).withShuffle(true, random)
    }
}
