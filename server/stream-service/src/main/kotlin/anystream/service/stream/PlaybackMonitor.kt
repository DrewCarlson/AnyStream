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
package anystream.service.stream

import anystream.models.PlaybackSessionId
import anystream.models.PlaybackState
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Players that don't tell when they are paused send a position every 5 seconds while they play. */
private val SILENCE_WHEN_PAUSED = 15.seconds

/** Another session of the same player follows within this time, for example when its quality was changed. */
private val MAX_GAP = 5.seconds

/** What can be seen of a player, also after its session ended. */
interface ObservedPlayer {
    val id: PlaybackSessionId
    val state: PlaybackState

    /** Null when the player doesn't tell. */
    val isPaused: Boolean?

    /** Whether the title was marked as watched when the session ended. */
    val isWatched: Boolean
}

enum class PlaybackChange {
    STARTED,
    PAUSED,
    RESUMED,
    STOPPED,
    WATCHED,
}

/** What happened to something that is played, whose [id] stays the same when a player needs several sessions for it. */
data class PlaybackActivity(
    val change: PlaybackChange,
    val id: PlaybackSessionId,
    val state: PlaybackState,
)

/**
 * Finds out what users do by looking at their players from time to time, so that playing never waits for it.
 * What was only open between two calls isn't noticed.
 */
class PlaybackMonitor {
    private class Playback(
        val id: PlaybackSessionId,
        var player: ObservedPlayer,
        now: ComparableTimeMark,
    ) {
        var isPaused = false
        var position: Duration = player.state.position
        var movedAt = now

        /** Null while the player is open. */
        var closedAt: ComparableTimeMark? = null

        fun plays(other: ObservedPlayer) = player.state.userId == other.state.userId && player.state.mediaLinkId == other.state.mediaLinkId
    }

    private val playbacks = mutableListOf<Playback>()

    /** Players of the last call that are not in [playbacks] yet, as a failed start or a replaced session is gone quickly. */
    private var newPlayers = emptySet<PlaybackSessionId>()

    /** @param open all players at this moment. */
    fun update(
        open: List<ObservedPlayer>,
        now: ComparableTimeMark,
    ): List<PlaybackActivity> =
        buildList {
            val openIds = open.mapTo(mutableSetOf()) { it.id }
            playbacks.forEach { if (it.player.id !in openIds && it.closedAt == null) it.closedAt = now }

            val known = playbacks.mapTo(mutableSetOf()) { it.player.id }
            val (seenBefore, new) = open.filter { it.id !in known }.partition { it.id in newPlayers }
            newPlayers = new.mapTo(mutableSetOf()) { it.id }
            seenBefore.forEach { player ->
                val previous = playbacks.firstOrNull { it.closedAt != null && it.plays(player) }
                if (previous == null) {
                    playbacks += Playback(player.id, player, now)
                    add(PlaybackActivity(PlaybackChange.STARTED, player.id, player.state))
                } else {
                    previous.player = player
                    previous.closedAt = null
                    previous.movedAt = now
                }
            }

            val ended = playbacks.filter { playback -> playback.closedAt.let { it != null && now - it >= MAX_GAP } }
            playbacks -= ended.toSet()
            ended.forEach { playback ->
                add(PlaybackActivity(PlaybackChange.STOPPED, playback.id, playback.player.state))
                if (playback.player.isWatched) add(PlaybackActivity(PlaybackChange.WATCHED, playback.id, playback.player.state))
            }
            playbacks.filter { it.closedAt == null }.forEach { playback -> findPause(playback, now)?.let(::add) }
        }

    private fun findPause(
        playback: Playback,
        now: ComparableTimeMark,
    ): PlaybackActivity? {
        val state = playback.player.state
        val hasMoved = state.position != playback.position
        if (hasMoved) {
            playback.position = state.position
            playback.movedAt = now
        }
        val isPaused = playback.player.isPaused ?: when {
            hasMoved -> false
            now - playback.movedAt >= SILENCE_WHEN_PAUSED -> true
            else -> playback.isPaused
        }
        if (isPaused == playback.isPaused) return null
        playback.isPaused = isPaused
        return PlaybackActivity(if (isPaused) PlaybackChange.PAUSED else PlaybackChange.RESUMED, playback.id, state)
    }
}
