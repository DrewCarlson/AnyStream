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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.models.api.SessionGraph
import anystream.presentation.account.count
import anystream.util.formatted
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** What the web client and the apps say about streams. */
object PlayingText {
    const val TITLE = "Now playing"
    const val NOTHING = "Nothing is playing"
    const val FAILED = "Couldn't load what's playing."
    const val ENDED = "This stream has ended"
    const val BACK = OverviewText.TITLE
    const val PAUSE = "Pause"
    const val RESUME = "Resume"
    const val MESSAGE = "Send message"
    const val STOP = "Stop"
    const val NOT_CONTROLLED = "This device can't be controlled from here."
    const val CHANGE_LIMIT = "Change the limit"
    const val MESSAGE_HINT = "It appears over the video for a few seconds."
    const val STOP_MESSAGE = "Message (optional)"
    const val BANDWIDTH = "Bandwidth"
    const val SPEED = "Transcoding speed"
    const val REAL_TIME = "Real time 1×"
    const val TOO_SLOW = "Slower than real time"
    const val DETAILS = "Technical details"
    const val UNCHANGED = "Unchanged"
    const val CONNECTION = "Connection"
    const val TOGETHER = "Watching together"
    val SUGGESTIONS = listOf("Dinner is ready", "The server restarts in 10 minutes", "Please use a lower quality")

    const val SHOW_FEWER = "Show fewer"

    fun showAll(count: Int) = "Show all $count"
}

/** One for each stream, except that a group on the same title shares the one of who started it. */
fun List<PlayingSession>.toCards(): List<PlayingSession> =
    groupBy { it.sharedKey ?: it.id }
        .values
        .map { shared -> shared.minWith(compareBy<PlayingSession, Instant?>(nullsLast()) { it.startedAt }) }
        .sortedByDescending { it.startedAt }

/** The streams of the others who watch the same together. */
internal fun List<PlayingSession>.togetherWith(session: PlayingSession): List<PlayingSession> {
    val key = session.sharedKey ?: return emptyList()
    return filter { it.id != session.id && it.sharedKey == key }
}

private val PlayingSession.sharedKey: Any?
    get() = if (group.isEmpty()) null else group.map { it.id }.toSet() to metadataId

/** Like "3 streams · 1 transcoding · 32 Mbps", null when nothing is playing. */
fun playingSummary(sessions: List<PlayingSession>): String? {
    if (sessions.isEmpty()) return null
    val converted = sessions.count { it.isConverted }
    val bandwidth = sessions.sumOf { it.bandwidth ?: 0L }
    return listOfNotNull(
        count(sessions.size.toLong(), "stream"),
        "$converted transcoding".takeIf { converted > 0 },
        mbpsLabel(bandwidth).takeIf { bandwidth > 0 },
    ).joinToString(" · ")
}

val PlayingSession.userName: String get() = user?.displayName ?: "Unknown user"

/** Like "Alex with Mia". */
val PlayingSession.people: String
    get() = if (group.size < 2) userName else "$userName with ${group.drop(1).joinToString { it.displayName }}"

/** Like "Alex and Mia, watching together". */
val PlayingSession.peopleTogether: String
    get() {
        if (group.size < 2) return userName
        val names = group.map { it.displayName }
        return "${names.dropLast(1).joinToString()} and ${names.last()}, watching together"
    }

/** Like "Transcoding · Bandwidth limit", null when only a newer version knows it. */
val PlayingSession.methodLine: String? get() = method?.let { listOfNotNull(it, quality).joinToString(" · ") }

/** Why the original isn't sent, like "Transcoding: Bandwidth limit". Null when it is. */
val PlayingSession.reasonHeading: String? get() = reasonTitle?.let { listOfNotNull(method, it).joinToString(": ") }

val PlayingSession.stateName: String
    get() = when {
        isPaused -> "Paused"
        isBuffering -> "Buffering"
        else -> "Playing"
    }

val PlayingSession.networkName: String?
    get() = when (isRemote) {
        true -> "Outside the home network"
        false -> "Home network"
        null -> null
    }

/** From 0 to 1, null when the length isn't known. */
fun PlayingSession.progress(position: Duration): Float? = runtime?.let { (position / it).coerceIn(0.0, 1.0).toFloat() }

fun PlayingSession.timeLeft(position: Duration): Duration? = runtime?.let { (it - position).coerceAtLeast(Duration.ZERO) }

/** The end of the last line of a card, like "−31:00". */
fun PlayingSession.stateLabel(position: Duration): String? =
    if (isPaused || isBuffering) stateName else timeLeft(position)?.let { "−${it.formatted()}" }

/** Like "Playing · 21:00 of 52:00". */
fun PlayingSession.positionLabel(position: Duration): String =
    listOfNotNull(position.formatted(), runtime?.formatted()).joinToString(" of ").let { "$stateName · $it" }

/** The whole card in sentences. It only changes every minute. */
fun PlayingSession.spokenText(position: Duration): String =
    listOfNotNull(
        spokenTitle,
        people + device?.let { " on $it" }.orEmpty() + (if (isRemote == true) ", outside the home network" else ""),
        stateName.takeIf { isPaused || isBuffering },
        method?.let { listOfNotNull(it, if (isConverted) quality?.replaceFirstChar(Char::lowercase) else quality).joinToString() },
        timeLeft(position)?.let(::spokenTimeLeft),
    ).joinToString(". ")

private fun spokenTimeLeft(left: Duration): String {
    if (left < 1.minutes) return "Less than a minute left"
    val minutes = left.inWholeMinutes % 60
    val parts = listOfNotNull(
        count(left.inWholeHours, "hour").takeIf { left >= 60.minutes },
        count(minutes, "minute").takeIf { minutes > 0 },
    )
    return parts.joinToString(" ") + " left"
}

/** Like "20 min ago". */
fun startedAgo(
    startedAt: Instant,
    now: Instant,
): String {
    val age = now - startedAt
    val minutes = age.inWholeMinutes % 60
    return when {
        age < 1.minutes -> "just now"
        age < 60.minutes -> "$minutes min ago"
        else -> listOfNotNull("${age.inWholeHours} hr", "$minutes min".takeIf { minutes > 0 }).joinToString(" ") + " ago"
    }
}

/** Players only tell it every few seconds. */
private val POSITION_STEP = 1.seconds

/** A smaller step back is a player that was slower than expected, a larger one is somebody who went back. */
private val SMALLEST_STEP_BACK = 5.seconds

internal class PlayingClock(
    start: Duration,
) {
    private var expected = start
    var shown by mutableStateOf(start)
        private set

    fun report(position: Duration) = expect(position)

    fun tick() = expect(expected + POSITION_STEP)

    private fun expect(position: Duration) {
        expected = position
        if (position >= shown || shown - position >= SMALLEST_STEP_BACK) shown = position
    }
}

/** Goes on by itself between two updates of the server. */
@Composable
fun rememberPosition(session: PlayingSession): Duration {
    val clock = remember(session.id) { PlayingClock(session.position) }
    val isMoving = !session.isPaused && !session.isBuffering
    LaunchedEffect(clock, session.position) { clock.report(session.position) }
    LaunchedEffect(clock, isMoving) {
        while (isMoving) {
            delay(POSITION_STEP)
            clock.tick()
        }
    }
    val end = session.runtime ?: return clock.shown
    return minOf(clock.shown, end)
}

/** The time, again after each [interval]. For texts like "10 minutes ago". */
@Composable
fun rememberNow(interval: Duration = 1.minutes): Instant {
    var now by remember { mutableStateOf(Clock.System.now()) }
    LaunchedEffect(interval) {
        while (true) {
            delay(interval)
            now = Clock.System.now()
        }
    }
    return now
}

private val GRAPH_LENGTH = 10.minutes

/** Half of each is a round number too. */
private val ROUND_STEPS = listOf(1.0, 2.0, 4.0, 6.0, 10.0)

/** @property x from the start to the end, and [y] from the bottom to the top, both from 0 to 1. */
data class GraphPoint(
    val x: Float,
    val y: Float,
)

/** The last ten minutes of a stream. It has only numbers, the clients draw it. */
class PlayingGraph private constructor(
    /** In Mbps, or how many times faster than it is played. The newest is last, null when nothing was measured. */
    private val values: List<Double?>,
    private val interval: Duration,
    private val isSpeed: Boolean,
) {
    private val known = values.filterNotNull()
    private val most = maxOf(1, (GRAPH_LENGTH / interval).roundToInt() - 1)

    val size: Int get() = values.size

    /** The value at the upper end. Of the speed the line for real time always has room below. */
    val top: Double = roundTop(maxOf(known.maxOrNull() ?: 0.0, if (isSpeed) 2.0 else 1.0))

    val topLabel: String get() = axisLabel(top)
    val middleLabel: String get() = axisLabel(top / 2)

    /** Of real time, from the bottom. Null for the bandwidth. */
    val realTime: Float? get() = if (isSpeed) (1 / top).toFloat() else null

    /** The lines, which end where nothing was measured. */
    val lines: List<List<GraphPoint>> = buildList {
        var line = mutableListOf<GraphPoint>()
        values.indices.forEach { index ->
            val point = point(index)
            if (point != null) line += point
            if ((point == null || index == values.lastIndex) && line.isNotEmpty()) {
                add(line)
                line = mutableListOf()
            }
        }
    }

    fun x(index: Int): Float = 1f - (values.lastIndex - index) / most.toFloat()

    fun point(index: Int): GraphPoint? = values.getOrNull(index)?.let { GraphPoint(x(index), (it / top).toFloat()) }

    /** The closest one to [x], null without any. */
    fun indexAt(x: Float): Int? {
        if (values.isEmpty()) return null
        return (values.lastIndex - ((1 - x) * most).roundToInt()).coerceIn(values.indices)
    }

    fun valueLabel(index: Int): String = values.getOrNull(index)?.let(::label) ?: if (isSpeed) "Nothing to transcode" else "Unknown"

    fun timeLabel(index: Int): String {
        val age = interval * (values.lastIndex - index)
        return when {
            age <= Duration.ZERO -> "Now"
            age < 1.minutes -> "${age.inWholeSeconds} sec ago"
            else -> "${age.inWholeMinutes} min ago"
        }
    }

    /** What was measured last. */
    val latest: String? get() = known.lastOrNull()?.let(::label)

    /** Whether the player will have to wait. */
    val isTooSlow: Boolean get() = isSpeed && values.lastOrNull().let { it != null && it < 1 }

    /** For screen readers. */
    val summary: String
        get() {
            if (known.isEmpty()) return "Nothing was measured yet"
            val minutes = ceil((interval * values.size) / 1.minutes).toLong()
            return "Last ${label(known.last())}, between ${label(known.min())} and ${label(known.max())} " +
                "in the last ${if (minutes == 1L) "minute" else "$minutes minutes"}"
        }

    /** One row for each minute with its time and value, the newest is first. */
    val rows: List<Pair<String, String>>
        get() {
            val step = maxOf(1, (1.minutes / interval).roundToInt())
            return (values.lastIndex downTo 0 step step).map { timeLabel(it) to valueLabel(it) }
        }

    private fun label(value: Double): String =
        if (isSpeed) {
            val tenths = (value * 10).roundToInt()
            "${tenths / 10}.${tenths % 10}×"
        } else {
            mbpsLabel((value * 1e6).roundToLong())
        }

    companion object {
        /** Null when nothing was sent yet. */
        fun ofBandwidth(graph: SessionGraph): PlayingGraph? = of(graph.bandwidth.map { it / 1e6 }, graph.interval, isSpeed = false)

        /** Null when nothing had to be transcoded. */
        fun ofSpeed(graph: SessionGraph): PlayingGraph? = of(graph.speed.map { it?.toDouble() }, graph.interval, isSpeed = true)

        private fun of(
            values: List<Double?>,
            interval: Duration,
            isSpeed: Boolean,
        ): PlayingGraph? = if (values.all { it == null } || !interval.isPositive()) null else PlayingGraph(values, interval, isSpeed)
    }
}

private fun roundTop(value: Double): Double {
    val magnitude = 10.0.pow(floor(log10(value)))
    return ROUND_STEPS.first { it * magnitude >= value - 1e-9 } * magnitude
}

private fun axisLabel(value: Double): String {
    val hundredths = (value * 100).roundToInt()
    val rest = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
    return "${hundredths / 100}" + if (rest.isEmpty()) "" else ".$rest"
}
