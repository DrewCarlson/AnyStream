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

import anystream.models.api.PlayerCommand
import anystream.models.api.WatchGroup
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Smaller differences than this aren't heard in the same room, larger ones are corrected by the speed. */
private val START_CORRECTION = 0.2.seconds
private val STOP_CORRECTION = 0.06.seconds

/** Only then the picture jumps. */
private val SEEK_DISTANCE = 2.5.seconds

/** After somebody has chosen a position. */
private val ALIGN_DISTANCE = 0.3.seconds

/** A paused group has nothing to catch up with later. */
private val PAUSED_SEEK_DISTANCE = 1.seconds

/** In this time a difference is made up for. */
private val CORRECTION_TIME = 10.seconds
private const val MIN_SPEED_CHANGE = 0.02
private const val MAX_SPEED_CHANGE = 0.08

/** The median of them is used, because players don't report their position exactly. */
private const val DRIFT_SAMPLES = 5
private const val MIN_DRIFT_SAMPLES = 3

/** Shorter interruptions are made up for by the speed, without stopping the others. */
private const val MAX_STALL_MS = 700L
private const val MIN_SEEK_MS = 300L
private const val MAX_SEEK_MS = 10_000L
private const val SEEK_PAUSE_MS = 3_000L
private const val MAX_SEEK_LEAD_MS = 8_000.0

/** A player can tell late what it was told to do. */
private const val OWN_CHANGE_MS = 700L

private const val REPEAT_MS = 2_000L

/** Then the group didn't follow the user. */
private const val MAX_ANSWER_MS = 2_000L
private const val REPORT_AGAIN_MS = 3_000L

/** What a player does at one moment. */
data class PlayerReading(
    val position: Duration,
    /** Zero while it is unknown. */
    val duration: Duration,
    /** Whether it plays, or will as soon as it can. */
    val isPlaying: Boolean,
    /** Whether it could play now, not while it loads. */
    val isReady: Boolean,
    val hasEnded: Boolean = false,
)

internal sealed interface SyncAction {
    data object Play : SyncAction

    data object Pause : SyncAction

    data class Seek(
        val position: Duration,
    ) : SyncAction

    /** @param factor 1 for the normal speed. */
    data class AdjustSpeed(
        val factor: Float,
    ) : SyncAction

    data class Report(
        val revision: Int,
        val isReady: Boolean,
    ) : SyncAction
}

/**
 * Decides what a player has to do to show the same as its group, and what its user did for all.
 * It has no clock, all times are milliseconds. A new one is needed for every group and everything that is opened.
 */
internal class GroupSync {
    private var revision: Int? = null

    /** The position was chosen for everybody, so it has to be exact. */
    private var isAligning = false

    /** Whether the player has played this title at all, before it does things by itself. */
    private var hasStarted = false

    private var expectsPlaying: Boolean? = null
    private var lastOwnChange = Long.MIN_VALUE / 2

    private class PendingSeek(
        val startedAt: Long,
        val position: Duration,
    )

    private var pendingSeek: PendingSeek? = null
    private var lastSeek = Long.MIN_VALUE / 2

    /** How long the player takes to go on somewhere else. */
    private var seekLead = 0.0

    private val drifts = ArrayDeque<Double>()

    /** In steps of [MIN_SPEED_CHANGE], 0 for the normal speed. */
    private var speedStep = 0

    private var stalledSince: Long? = null
    private var lastReport: SyncAction.Report? = null
    private var lastReportAt = Long.MIN_VALUE / 2

    private class UserChange(
        val at: Long,
        val isDone: (WatchGroup) -> Boolean,
    )

    /** Until the group has changed too, the player must not go back. */
    private var userChange: UserChange? = null

    /** The player has changed this by itself, for the user or the system. Returns what the group has to do then. */
    fun onPlayingChanged(
        now: Long,
        isPlaying: Boolean,
        group: WatchGroup,
    ): PlayerCommand? {
        if (!hasStarted || isPlaying == expectsPlaying) return null
        // It is corrected with the next update.
        if (now - lastOwnChange < OWN_CHANGE_MS) return null
        expectsPlaying = isPlaying
        return if (isPlaying) {
            userChange = UserChange(now) { it.isMoving }
            PlayerCommand.Play
        } else {
            userChange = UserChange(now) { !it.isPlaying }
            // While it waits, everybody is paused already.
            PlayerCommand.Pause.takeIf { group.isPlaying }
        }
    }

    /** The user has chosen another position, where the player already goes to. */
    fun onUserSeek(
        now: Long,
        position: Duration,
        group: WatchGroup,
    ): PlayerCommand? {
        if (!hasStarted) return null
        val before = group.revision
        userChange = UserChange(now) { it.revision != before }
        return PlayerCommand.Seek(position)
    }

    /** The player goes on by itself at the normal speed. */
    fun onDisconnected() {
        speedStep = 0
        drifts.clear()
    }

    /** @param serverTime now. */
    fun update(
        now: Long,
        serverTime: Long,
        group: WatchGroup,
        player: PlayerReading,
    ): List<SyncAction> =
        buildList {
            if (group.revision != revision) {
                revision = group.revision
                isAligning = true
                pendingSeek = null
                stalledSince = null
                drifts.clear()
            }
            userChange?.let { change ->
                if (change.isDone(group) || now - change.at > MAX_ANSWER_MS) userChange = null
            }

            val end = player.duration.takeIf { it > ZERO }
            val target = group.positionAt(serverTime).let { if (end == null) it else it.coerceAtMost(end) }
            val difference = target - player.position
            // Players tell their end in different ways and moments, nothing has to move there.
            val isAtEnd = player.hasEnded && end != null && end - target < SEEK_DISTANCE

            if (userChange == null) follow(now, group, player, target, difference, isAtEnd)
            report(now, group, player, isAtEnd)
        }

    private fun MutableList<SyncAction>.follow(
        now: Long,
        group: WatchGroup,
        player: PlayerReading,
        target: Duration,
        difference: Duration,
        isAtEnd: Boolean,
    ) {
        if (isAtEnd) {
            isAligning = false
            pendingSeek = null
            return adjustSpeed(0)
        }
        if (!hasStarted && !player.isReady) return
        hasStarted = true
        // Browsers can refuse to play before the user has done something.
        if (player.isPlaying != group.isMoving && (group.isMoving != expectsPlaying || now - lastOwnChange >= REPEAT_MS)) {
            add(if (group.isMoving) SyncAction.Play else SyncAction.Pause)
            lastOwnChange = now
        }
        expectsPlaying = group.isMoving
        if (!group.isMoving || !player.isPlaying) {
            drifts.clear()
            adjustSpeed(0)
        }

        val pending = pendingSeek
        if (pending != null) {
            val time = now - pending.startedAt
            val isDone = player.isReady && time >= MIN_SEEK_MS && (player.position - pending.position).absoluteValue < SEEK_DISTANCE
            if (!isDone && time < MAX_SEEK_MS) return
            pendingSeek = null
            lastSeek = now
            if (isDone && group.isMoving) {
                // What is missing now would have been missing without the last lead, too.
                val missed = difference.toDouble(SECONDS) * 1000
                seekLead = (seekLead + missed / 2).coerceIn(0.0, MAX_SEEK_LEAD_MS)
            }
            drifts.clear()
        }
        // It ignores positions while it loads.
        if (!player.isReady) return

        val distance = difference.absoluteValue
        val isFar = when {
            isAligning -> distance > ALIGN_DISTANCE
            now - lastSeek < SEEK_PAUSE_MS -> false
            group.isMoving -> distance > SEEK_DISTANCE
            else -> distance > PAUSED_SEEK_DISTANCE
        }
        // The rest is corrected by the speed, otherwise a slow player would never stop to seek.
        isAligning = false
        if (isFar) {
            val lead = if (group.isMoving) seekLead.milliseconds else ZERO
            val position = (target + lead).let { if (player.duration > ZERO) it.coerceAtMost(player.duration) else it }
            pendingSeek = PendingSeek(now, position)
            add(SyncAction.Seek(position))
            drifts.clear()
            return adjustSpeed(0)
        }
        if (group.isMoving && player.isPlaying) correct(difference)
    }

    private fun MutableList<SyncAction>.correct(difference: Duration) {
        if (drifts.size == DRIFT_SAMPLES) drifts.removeFirst()
        drifts.addLast(difference.toDouble(SECONDS))
        if (drifts.size < MIN_DRIFT_SAMPLES) return
        val drift = drifts.sorted()[drifts.size / 2]
        val isCorrecting = speedStep != 0
        val limit = if (isCorrecting) STOP_CORRECTION else START_CORRECTION
        val isDone = abs(drift) < limit.toDouble(SECONDS) || (isCorrecting && (drift > 0) != (speedStep > 0))
        if (isDone) return adjustSpeed(0)
        val change = (drift / CORRECTION_TIME.toDouble(SECONDS)).coerceIn(-MAX_SPEED_CHANGE, MAX_SPEED_CHANGE)
        val step = (change / MIN_SPEED_CHANGE).roundToInt()
        adjustSpeed(
            if (step != 0) {
                step
            } else if (drift > 0) {
                1
            } else {
                -1
            },
        )
    }

    private fun MutableList<SyncAction>.adjustSpeed(step: Int) {
        if (step == speedStep) return
        speedStep = step
        add(SyncAction.AdjustSpeed((1 + step * MIN_SPEED_CHANGE).toFloat()))
    }

    private fun MutableList<SyncAction>.report(
        now: Long,
        group: WatchGroup,
        player: PlayerReading,
        isAtEnd: Boolean,
    ) {
        val isReady = isAtEnd || (player.isReady && hasStarted && !isAligning && pendingSeek == null && userChange == null)
        if (isReady) stalledSince = null
        val stalled = stalledSince ?: now.also { if (!isReady) stalledSince = now }
        val report = SyncAction.Report(group.revision, isReady)
        // The group starts with this for everything new.
        val previous = lastReport?.takeIf { it.revision == group.revision } ?: SyncAction.Report(group.revision, isReady = false)
        val isKnown = group.members.find { it.isYou }?.isReady == isReady
        val isNews = if (report != previous) isReady || now - stalled > MAX_STALL_MS else !isKnown && now - lastReportAt > REPORT_AGAIN_MS
        if (!isNews || (!isReady && now - stalled <= MAX_STALL_MS)) return
        lastReport = report
        lastReportAt = now
        add(report)
    }
}
