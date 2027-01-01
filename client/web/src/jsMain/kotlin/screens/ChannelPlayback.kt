/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.api.ChannelStep
import anystream.client.api.LiveTvApiClient
import anystream.client.api.MAX_SLOW_START
import anystream.client.api.isBehindLive
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.api.TvChannel
import anystream.models.api.TvPlayback
import anystream.playerMediaLinkId
import anystream.playerStartOver
import anystream.presentation.livetv.networkLogo
import anystream.presentation.livetv.tvTime
import anystream.presentation.player.STILL_WATCHING
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Text
import kotlin.math.abs
import kotlin.math.sign
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal const val KEEP_WATCHING = "Keep watching"

/** More presses can follow. */
private val SWITCH_DELAY = 400.milliseconds

/** Most programs end a moment before their time is over, which needs no explanation. */
private val MIN_EXPLAINED_WAIT = 3.seconds

/** How many channels to leave out when nothing is on there after all. */
private const val MAX_LEFT_OUT = 3

/**
 * Goes on with the channel when [playback] is over, and to other channels. Everything ends with [scope].
 *
 * @param startPosition differs from the one of [playback] when another attempt goes on with it.
 * @param onTune plays something else, `isAutomatic` when the user hasn't asked for it.
 * @param onClosed when the channel can't be watched anymore.
 */
@Stable
internal class ChannelPlayback(
    private val api: LiveTvApiClient,
    private val scope: CoroutineScope,
    private val playback: TvPlayback,
    startPosition: Duration,
    private val onTune: (TvPlayback, isAutomatic: Boolean) -> Unit,
    private val onMessage: (String) -> Unit,
    private val onClosed: () -> Unit,
) {
    private enum class Goal { NEXT_PROGRAM, LIVE }

    /** What the player waits for, shown on the picture. */
    var notice: String? by mutableStateOf(null)
        private set

    /** Whether nothing goes on until the user wants it, see [goLive]. */
    var isAsking: Boolean by mutableStateOf(false)
        private set
    private var question: String? = null

    /** What [job] waits for, or what it goes on with after another channel couldn't be found. */
    private var goal: Goal? = null
    private var job: Job? = null

    /** All presses since the last answer. */
    private var steps = 0

    /** Whether the user has chosen to be behind what is live, for example with a pause. A slow start doesn't count. */
    private var isBehind = playback.isBehindLive() || playback.isBehindLive(startPosition, api.now(), MAX_SLOW_START)

    /** Can be called more than once. */
    fun onEnded(
        isUnsure: Boolean,
        isAsleep: Boolean,
    ) {
        when {
            isAsking || goal != null -> Unit

            isAsleep -> ask(null)

            isUnsure -> ask(STILL_WATCHING)

            // The user is about to leave.
            steps != 0 -> goal = Goal.NEXT_PROGRAM

            else -> start(Goal.NEXT_PROGRAM)
        }
    }

    /** The next program may work. Whoever is behind what is live has to see what is wrong and decides. */
    fun onFailed(
        isUnsure: Boolean,
        isAsleep: Boolean,
    ) {
        if (!isBehind || playback.airing.end > api.now()) onEnded(isUnsure, isAsleep)
    }

    fun onAsleep() {
        if (goal != null) ask(null)
    }

    fun onPaused() {
        isBehind = true
    }

    /** The user has gone to another position of this program. */
    fun onSeek(position: Duration) {
        cancel()
        isBehind = playback.isBehindLive(position, api.now())
    }

    /** What is on goes on, and nothing else starts until its end. */
    fun cancel() {
        job?.cancel()
        goal = null
        steps = 0
        isAsking = false
        question = null
        notice = null
    }

    fun goLive() {
        cancel()
        start(Goal.LIVE)
    }

    /** Presses that follow each other quickly add up. */
    fun switch(direction: Int) {
        job?.cancel()
        steps += direction
        if (steps == 0) return resume()
        notice = "CH ${if (steps > 0) "+" else "−"}${abs(steps)}"
        job = scope.launch {
            delay(SWITCH_DELAY)
            val message = try {
                val id = playback.channel.id
                var distance = steps
                var next = api.adjacent(id, distance)
                while (next != null && next.file == null && abs(distance - steps) < MAX_LEFT_OUT) {
                    distance += steps.sign
                    next = api.adjacent(id, distance)
                }
                // After all others it is this channel again.
                if (next?.file != null && (distance == steps || next.channel.id != id)) {
                    onTune(next, false)
                    return@launch
                }
                "There are no other channels"
            } catch (_: Throwable) {
                currentCoroutineContext().ensureActive()
                "Couldn't change the channel"
            }
            steps = 0
            onMessage(message)
            resume()
        }
    }

    private fun ask(text: String?) {
        cancel()
        isAsking = true
        question = text
        notice = text
    }

    private fun resume() {
        notice = question
        goal?.let(::start)
    }

    private fun start(next: Goal) {
        job?.cancel()
        goal = next
        job = scope.launch {
            // Only then the end of the first wait is known to be the start of a program.
            var isProgramOn = next == Goal.NEXT_PROGRAM && playback.airing.end > api.now()
            val channel = when (next) {
                Goal.NEXT_PROGRAM -> api.follow(playback, isBehind)
                Goal.LIVE -> api.live(playback.channel.id)
            }
            channel.collect { step ->
                when (step) {
                    is ChannelStep.Wait -> notice = step.text(isProgramOn)
                    ChannelStep.Reconnect -> notice = "Reconnecting…"
                    is ChannelStep.Play -> onTune(step.playback, next == Goal.NEXT_PROGRAM)
                    ChannelStep.Closed -> onClosed()
                }
                isProgramOn = false
            }
        }
    }

    private fun ChannelStep.Wait.text(isProgramOn: Boolean): String? {
        val program = this.next
        return when {
            remaining < MIN_EXPLAINED_WAIT -> null
            program != null -> "Next program at ${tvTime(program.start)} · ${program.title}"
            isProgramOn -> "Next program at ${tvTime(api.now() + remaining.inWholeMilliseconds)}"
            else -> "Off air"
        }
    }
}

/** Null when [live] is, which must stay the same as long as this is composed. */
@Composable
internal fun rememberChannelPlayback(
    live: TvPlayback?,
    startPosition: Duration?,
    onTune: (TvPlayback, isAutomatic: Boolean) -> Unit,
): ChannelPlayback? {
    val api = LocalAnyStreamClient.current.liveTv
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val currentOnTune by rememberUpdatedState(onTune)
    return remember {
        live?.let {
            ChannelPlayback(
                api = api,
                scope = scope,
                playback = live,
                startPosition = startPosition ?: live.position.milliseconds,
                onTune = { playback, isAutomatic -> currentOnTune(playback, isAutomatic) },
                onMessage = { toaster.show(it) },
                onClosed = {
                    if (playerStartOver.value?.airing === live) {
                        playerMediaLinkId.value = null
                        toaster.show("${live.channel.name} is unavailable", ToastLevel.Warning)
                    }
                },
            )
        }
    }
}

/** @param now otherwise it would count as a program that is too old to start. */
internal fun TvPlayback.fromStart(now: Long) = copy(position = 0, now = now)

internal fun ChannelPlayback.pills(
    onKeepWatching: () -> Unit,
    onStartOver: () -> Unit,
): List<PlayerPill> =
    if (isAsking) {
        listOf(PlayerPill(KEEP_WATCHING, "bi-play-fill", onKeepWatching))
    } else {
        listOf(
            PlayerPill("CH−", "bi-chevron-down") { switch(-1) },
            PlayerPill("CH+", "bi-chevron-up") { switch(1) },
            PlayerPill("Start over", "bi-arrow-counterclockwise", onStartOver),
            PlayerPill("Go live", "bi-broadcast", ::goLive),
        )
    }

/** In the corner of the picture. */
@Composable
internal fun ChannelLogo(channel: TvChannel) {
    val url = networkLogo(channel.logoPath)
    var isMissing by remember(url) { mutableStateOf(false) }
    Div({
        classes("as-player-logo")
        attr("aria-hidden", "true")
    }) {
        if (url == null || isMissing) {
            Text(channel.logo)
        } else {
            Img(src = url, alt = "") {
                attr("referrerpolicy", "no-referrer")
                addEventListener("error") { isMissing = true }
            }
        }
    }
}
