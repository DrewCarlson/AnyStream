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

import anystream.client.StoredMusicQueue
import anystream.models.api.MusicTrack
import kotlin.random.Random

/** So many are kept for the next start of the app. */
private const val STORED_TRACKS = 500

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
    /** The place of the current track in the order of playing. Every index below is such a place. */
    val position: Int,
    val isShuffled: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
) {
    init {
        require(position in order.indices && order.size == tracks.size)
    }

    val current: MusicTrack get() = tracks[order[position]]

    /** Everything in the order it is played in, [position] is an index of it. */
    val playOrder: List<MusicTrack> get() = order.map(tracks::get)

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

    /** What is still played after the current track, with its index. */
    val upcoming: List<IndexedValue<MusicTrack>>
        get() = (position + 1..order.lastIndex).map { IndexedValue(it, tracks[order[it]]) }

    /** What happens after [upcoming], null when the music just ends. */
    val endNote: String?
        get() = when (repeat) {
            RepeatMode.OFF -> "Nothing comes after this track".takeIf { position == order.lastIndex }
            RepeatMode.ALL -> "Then everything is played again"
            RepeatMode.ONE -> "This track is repeated until you skip it"
        }

    /** Null when there is no such index. */
    fun startingAt(index: Int): MusicQueue? = if (index in order.indices) copy(position = index) else null

    /** Without shuffle they also come after the current track in [tracks]. */
    fun playNext(newTracks: List<MusicTrack>): MusicQueue = withInserted(newTracks, trackIndex = order[position] + 1, index = position + 1)

    fun append(newTracks: List<MusicTrack>): MusicQueue = withInserted(newTracks, trackIndex = tracks.size, index = order.size)

    private fun withInserted(
        newTracks: List<MusicTrack>,
        trackIndex: Int,
        index: Int,
    ): MusicQueue {
        val shifted = order.map { if (it < trackIndex) it else it + newTracks.size }
        return copy(
            tracks = tracks.take(trackIndex) + newTracks + tracks.drop(trackIndex),
            order = shifted.take(index) + newTracks.indices.map { trackIndex + it } + shifted.drop(index),
        )
    }

    /** The current track always stays. */
    fun without(index: Int): MusicQueue {
        if (index == position || index !in order.indices) return this
        val trackIndex = order[index]
        return copy(
            tracks = tracks.withoutIndex(trackIndex),
            order = order.withoutIndex(index).map { if (it > trackIndex) it - 1 else it },
            position = if (index < position) position - 1 else position,
        )
    }

    /** The current track goes on, wherever it ends up. */
    fun moved(
        from: Int,
        to: Int,
    ): MusicQueue {
        if (from !in order.indices || to !in order.indices) return this
        val newPosition = when (position) {
            from -> to
            in from + 1..to -> position - 1
            in to..<from -> position + 1
            else -> position
        }
        // Turning shuffle off leads back to the order of the tracks, which stays the same.
        return if (isShuffled) {
            copy(order = order.withMoved(from, to), position = newPosition)
        } else {
            copy(tracks = tracks.withMoved(from, to), position = newPosition)
        }
    }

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

    /** At most [limit] tracks around the current one. */
    fun toStored(limit: Int = STORED_TRACKS): StoredMusicQueue {
        // What was played already matters less.
        val first = (position - limit / 5).coerceIn(0, maxOf(0, order.size - limit))
        val kept = order.drop(first).take(limit)
        val keptIndexes = kept.sorted()
        val newIndexes = keptIndexes.withIndex().associate { (newIndex, index) -> index to newIndex }
        return StoredMusicQueue(
            tracks = keptIndexes.map(tracks::get),
            order = kept.map(newIndexes::getValue),
            position = position - first,
            isShuffled = isShuffled,
            repeat = repeat.name,
        )
    }

    companion object {
        /** Null when something about it is wrong. */
        fun of(stored: StoredMusicQueue): MusicQueue? {
            val isValid = stored.position in stored.order.indices && stored.order.sorted() == stored.tracks.indices.toList()
            val repeat = RepeatMode.entries.find { it.name == stored.repeat } ?: RepeatMode.OFF
            return if (isValid) MusicQueue(stored.tracks, stored.order, stored.position, stored.isShuffled, repeat) else null
        }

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

private fun <T> List<T>.withoutIndex(index: Int): List<T> = take(index) + drop(index + 1)

private fun <T> List<T>.withMoved(
    from: Int,
    to: Int,
): List<T> = toMutableList().apply { add(to, removeAt(from)) }
