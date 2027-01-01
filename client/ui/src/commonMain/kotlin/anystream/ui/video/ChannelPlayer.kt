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

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.api.ChannelStep
import anystream.client.api.LiveTvApiClient
import anystream.client.api.MAX_SLOW_START
import anystream.client.api.isBehindLive
import anystream.models.MediaLinkId
import anystream.models.api.TvAiring
import anystream.models.api.TvPlayback
import anystream.presentation.player.StillWatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** More presses can follow. */
private val SWITCH_DELAY = 400.milliseconds

/** Most programs end a moment before their time is over, which needs no explanation. */
private val MIN_EXPLAINED_WAIT = 3.seconds

private val MESSAGE_TIME = 5.seconds

/** A position that was found earlier, for example before the app was closed, isn't what is live anymore. */
private val MAX_AGE = 1.minutes

/** How many channels to leave out when nothing is on there after all. */
private const val MAX_LEFT_OUT = 3

internal const val CHANNEL_CLOSED = "This channel is unavailable"
internal const val NO_OTHER_CHANNELS = "There are no other channels"
internal const val CHANNEL_CHANGE_FAILED = "Couldn't change the channel"

/** Where a [ChannelPlayer] learns what is on, see [LiveTvApiClient]. */
internal interface ChannelSource {
    fun now(): Long

    fun follow(
        current: TvPlayback,
        staysBehind: Boolean,
    ): Flow<ChannelStep>

    fun live(channelId: String): Flow<ChannelStep>

    suspend fun adjacent(
        channelId: String,
        steps: Int,
    ): TvPlayback?
}

internal fun LiveTvApiClient.asChannelSource(): ChannelSource {
    val client = this
    return object : ChannelSource {
        override fun now() = client.now()

        override fun follow(
            current: TvPlayback,
            staysBehind: Boolean,
        ) = client.follow(current, staysBehind)

        override fun live(channelId: String) = client.live(channelId)

        override suspend fun adjacent(
            channelId: String,
            steps: Int,
        ) = client.adjacent(channelId, steps)
    }
}

/** What is shown over the picture of a channel. */
internal sealed interface ChannelNotice {
    /** @property startsAt the time of the server, null when it isn't known when something is on again. */
    data class Waiting(
        val startsAt: Long?,
        val next: TvAiring?,
    ) : ChannelNotice

    data object Reconnecting : ChannelNotice

    /** @property steps how many channels further, negative for the other direction. */
    data class Switching(
        val steps: Int,
    ) : ChannelNotice

    data class Message(
        val text: String,
    ) : ChannelNotice
}

/**
 * Plays one program of a channel after the other with the same player, so that it also goes on in the background and in the
 * small window.
 *
 * @param sleep pauses because nobody seems to be there.
 * @param onLoad before the player gets another file.
 * @param onClose when the channel can't be watched anymore.
 */
@Stable
internal class ChannelPlayer(
    private val scope: CoroutineScope,
    private val playerHandle: PlayerHandle,
    private val source: ChannelSource,
    private val stillWatching: StillWatching,
    private val sleep: () -> Unit,
    private val onLoad: (MediaLinkId) -> Unit,
    private val onClose: () -> Unit,
) {
    /** Null until something was chosen. */
    var playback: TvPlayback? by mutableStateOf(null)
        private set

    var notice: ChannelNotice? by mutableStateOf(null)
        private set

    /** Whether nothing goes on until the user wants it, see [goLive]. */
    var isAsking by mutableStateOf(false)
        private set

    /** Tells the navigation what is on. Returns false when the user has left the channel meanwhile. */
    var onTune: (TvPlayback) -> Boolean = { true }

    /** What the player was asked to load last. */
    private var loaded: TvPlayback? = null
    private var isStopped = false
    private var isVisible = true

    /** Whether the user has chosen to be behind what is live, for example with a pause. A slow start doesn't count. */
    private var isBehind = false

    /** Whether the channel goes on by itself once the user is back. */
    private var continuesWhenVisible = false

    /** Waits for the next program. */
    private var followJob: Job? = null

    /** Does what the user has asked for. */
    private var actionJob: Job? = null

    /** All presses since the last answer. */
    private var steps = 0

    /** Whether the player tells something about what was loaded last, and not about what was there before. */
    val isLoaded: Boolean get() = playerHandle.channelFlow.value == loaded

    /** Whether it waits for what comes next, or for the server. */
    val isWaiting: Boolean get() = notice is ChannelNotice.Waiting || notice == ChannelNotice.Reconnecting

    private val hasFailed: Boolean get() = playerHandle.stateFlow.value == PlayerHandle.State.ERROR

    private val isOver: Boolean
        get() = isLoaded && (loaded == null || hasFailed || playerHandle.stateFlow.value == PlayerHandle.State.ENDED)

    /** A player that is still opening the file would ignore another position. */
    private val canSeek: Boolean
        get() = loaded != null && isLoaded && (hasFailed || playerHandle.durationFlow.value > ZERO)

    /** Whoever is behind what is live has to see what is wrong and decides. */
    private val needsDecision: Boolean
        get() = hasFailed && isBehind && playback?.let { it.airing.end <= source.now() } == true

    /** Nothing may start while the user does something else. */
    private val canStart: Boolean
        get() = isVisible || playerHandle.playsWhileHidden ||
            playerHandle.isInBackground.value || playerHandle.isInPictureInPicture.value

    init {
        playerHandle.userSeeks
            .onEach { position ->
                if (notice is ChannelNotice.Waiting) cancel()
                if (isLoaded) loaded?.let { isBehind = it.isBehindLive(position, source.now()) }
            }.launchIn(scope)
        // A call is like a pause.
        playerHandle.isInterruptedFlow
            .onEach { if (it && !isOver) isBehind = true }
            .launchIn(scope)
    }

    fun now(): Long = source.now()

    /**
     * Plays [playback], unless it is on already.
     *
     * @param handover where another player has stopped.
     */
    fun watch(
        playback: TvPlayback,
        handover: HandoverPosition? = null,
    ) {
        if (!isStopped && this.playback?.isSameProgram(playback) == true) return
        isStopped = false
        cancel()
        when {
            handover != null -> {
                load(playback.copy(position = handover.position.inWholeMilliseconds))
                isBehind = playback.isBehindLive(handover.position, source.now(), MAX_SLOW_START)
                if (!handover.isPlaying) pauseOnceLoaded()
            }

            source.now() - playback.now > MAX_AGE.inWholeMilliseconds -> {
                this.playback = playback
                goLive()
            }

            else -> {
                load(playback)
            }
        }
    }

    private fun pauseOnceLoaded() {
        val expected = loaded
        scope.launch {
            playerHandle.channelFlow.first { it == expected }
            playerHandle.pause()
        }
    }

    private fun TvPlayback.isSameProgram(other: TvPlayback): Boolean =
        channel.id == other.channel.id && airing.id == other.airing.id && file == other.file

    private fun load(playback: TvPlayback) {
        val file = playback.file ?: return
        this.playback = playback
        loaded = playback
        notice = null
        isAsking = false
        continuesWhenVisible = false
        isBehind = playback.isBehindLive()
        onLoad(file)
        playerHandle.loadChannel(playback)
    }

    private fun play(playback: TvPlayback) {
        if (!onTune(playback)) return
        val isOn = this.playback?.isSameProgram(playback) == true
        if (isOn && canSeek) moveTo(playback.position) else load(playback)
    }

    /** In what is loaded. */
    private fun moveTo(position: Long) {
        notice = null
        playerHandle.seekByUser(position.milliseconds)
        if (hasFailed) playerHandle.retry() else playerHandle.play()
    }

    /** Has to be called whenever the player has changed its state. */
    fun update() {
        val playback = playback?.takeUnless { isStopped } ?: return
        when {
            !isOver -> {
                stopFollowing()
                isAsking = false
                val isPaused = playerHandle.stateFlow.value == PlayerHandle.State.READY && !playerHandle.playWhenReadyFlow.value
                if (isLoaded && isPaused) isBehind = true
            }

            !playerHandle.playWhenReadyFlow.value -> {
                // The system pauses when the user leaves the app.
                if (stopFollowing()) continuesWhenVisible = true
            }

            isAsking || actionJob?.isActive == true || followJob?.isActive == true -> {}

            !canStart -> {
                continuesWhenVisible = true
            }

            needsDecision || (hasFailed && stillWatching.isUnsure) -> {}

            stillWatching.isUnsure -> {
                isAsking = true
                // The question can't be seen there.
                if (playerHandle.isInBackground.value || playerHandle.isInPictureInPicture.value) sleep()
            }

            else -> {
                followJob = scope.launch {
                    val next = if (loaded == null) source.live(playback.channel.id) else source.follow(playback, isBehind)
                    collect(next, isProgramOn = loaded != null) {
                        stillWatching.onAutomaticStart()
                        play(it)
                    }
                }
            }
        }
    }

    /** @param isProgramOn then the end of the first wait is the start of a program, otherwise there is a break. */
    private suspend fun collect(
        channel: Flow<ChannelStep>,
        isProgramOn: Boolean = false,
        onPlay: suspend (TvPlayback) -> Unit,
    ) {
        var isStartKnown = isProgramOn
        channel.collect { step ->
            when (step) {
                is ChannelStep.Wait -> {
                    val end = source.now() + step.remaining.inWholeMilliseconds
                    notice = ChannelNotice
                        .Waiting(step.next?.start ?: end.takeIf { isStartKnown }, step.next)
                        .takeIf { step.remaining >= MIN_EXPLAINED_WAIT }
                }

                ChannelStep.Reconnect -> {
                    notice = ChannelNotice.Reconnecting
                }

                is ChannelStep.Play -> {
                    notice = null
                    when {
                        step.playback.file == null -> close()
                        canStart -> onPlay(step.playback)
                        else -> continuesWhenVisible = true
                    }
                }

                ChannelStep.Closed -> {
                    close()
                }
            }
            isStartKnown = false
        }
    }

    private suspend fun close() {
        notice = ChannelNotice.Message(CHANNEL_CLOSED)
        delay(MESSAGE_TIME)
        isStopped = true
        onClose()
    }

    /** @return whether it was waiting. */
    private fun stopFollowing(): Boolean {
        val job = followJob?.takeIf { it.isActive } ?: return false
        job.cancel()
        notice = null
        return true
    }

    /** What is on goes on, and nothing else starts until its end. */
    private fun cancel() {
        followJob?.cancel()
        actionJob?.cancel()
        steps = 0
        notice = null
        isAsking = false
        continuesWhenVisible = false
    }

    private fun act(action: suspend () -> Unit) {
        cancel()
        stillWatching.onInput()
        actionJob = scope.launch {
            action()
            actionJob = null
            // What is on can have ended meanwhile.
            update()
        }
    }

    fun goLive() {
        val id = playback?.channel?.id ?: return
        act { collect(source.live(id)) { play(it) } }
    }

    fun startOver() {
        val playback = playback ?: return
        cancel()
        stillWatching.onInput()
        if (canSeek) moveTo(0) else load(playback.copy(position = 0, now = source.now()))
    }

    /** Presses that follow each other quickly add up. */
    fun switch(direction: Int) {
        val playback = playback ?: return
        val total = steps + direction
        if (total == 0) {
            cancel()
            return update()
        }
        act {
            val message = change(playback.channel.id, total) ?: return@act
            steps = 0
            notice = ChannelNotice.Message(message)
            delay(MESSAGE_TIME)
            notice = null
        }
        steps = total
        notice = ChannelNotice.Switching(total)
    }

    /** @return why it isn't possible. */
    private suspend fun change(
        channelId: String,
        total: Int,
    ): String? {
        delay(SWITCH_DELAY)
        try {
            var distance = total
            var next = source.adjacent(channelId, distance)
            // Its program can have ended just now.
            while (next != null && next.file == null && abs(distance - total) < MAX_LEFT_OUT) {
                distance += total.sign
                next = source.adjacent(channelId, distance)
            }
            if (next?.file == null) return NO_OTHER_CHANNELS
            steps = 0
            notice = null
            play(next)
            return null
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            return CHANNEL_CHANGE_FAILED
        }
    }

    /** The device can have slept meanwhile, or the system has paused the player while it waited. */
    fun onVisible() {
        isVisible = true
        val id = playback?.channel?.id ?: return
        if (isStopped || isAsking || !isOver || needsDecision) return
        if (actionJob?.isActive == true && notice !is ChannelNotice.Waiting) return
        if (!playerHandle.playWhenReadyFlow.value && !continuesWhenVisible) return
        act {
            collect(source.live(id)) { live ->
                if (playback?.isSameProgram(live) == true && loaded != null) {
                    collect(source.follow(live, staysBehind = false), isProgramOn = true) { play(it) }
                } else {
                    play(live)
                }
            }
        }
    }

    fun onHidden() {
        isVisible = false
    }

    /** Nothing goes on after that until the user wants it. */
    fun onAsleep() {
        val wasAsking = isAsking
        cancel()
        isAsking = wasAsking
    }

    /** The user leaves the channel. */
    fun stop() {
        cancel()
        isStopped = true
    }
}
