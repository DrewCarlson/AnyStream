/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.client

import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.StreamFormat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

/** After the original file, HLS with copied and with encoded tracks. */
private const val MAX_FALLBACKS = 2

private val DIRECT_START_TIMEOUT = 20.seconds

/**
 * Decides how to continue when a player can't play a stream. Create a new one
 * when another item is loaded or the user retries.
 */
class PlaybackAttempts private constructor(
    failedMethod: PlaybackMethod?,
    /** What failed in the original quality and sound, without a subtitle in the video. */
    private var failedOriginal: PlaybackMethod?,
    streamFormat: StreamFormat?,
) {
    constructor() : this(null, null, null)

    /** The server may only choose methods after this one. */
    var failedMethod: PlaybackMethod? = failedMethod
        private set

    /** What the server has to use for streams, null while it may choose. */
    var streamFormat: StreamFormat? = streamFormat
        private set

    /** Null while there is nothing to play. */
    var source: PlaybackSource? = null
        private set

    /** Only useful while the server still delivers [source]. */
    val hasNext: Boolean
        get() {
            // Older servers don't send a method, they can't choose another one.
            val method = source?.method ?: return false
            return isDash || (method != PlaybackMethod.HLS_FULL && (canRepeat || fallbacks < MAX_FALLBACKS))
        }

    val isConfirmed: Boolean get() = confirmed.value

    private val isDash: Boolean get() = source?.isDash == true
    private val canRepeat: Boolean get() = isConfirmed && !hasRepeated

    @Volatile
    private var startPosition = ZERO
    private var fallbacks = 0
    private var hasRepeated = false
    private val confirmed = MutableStateFlow(false)

    /** For another audio track, what can't be played doesn't depend on it alone. */
    fun forNewAudio() = PlaybackAttempts(failedMethod, failedOriginal, streamFormat)

    /**
     * For another quality, subtitle or night mode. What failed in a lower quality, with a subtitle in the video
     * or with changed sound says nothing about the original, which may never have been tried.
     */
    fun forNewVideo() = PlaybackAttempts(failedOriginal, failedOriginal, streamFormat)

    /**
     * Has to be called before [source] is opened.
     *
     * @return false when it was tried already, so playback has to end with an error.
     */
    fun begin(
        source: PlaybackSource,
        startPosition: Duration,
    ): Boolean {
        this.source = source
        this.startPosition = startPosition
        confirmed.value = false
        if (isDash && streamFormat == StreamFormat.HLS) return false
        val failedMethod = failedMethod ?: return true
        return source.method?.let { it > failedMethod } == true
    }

    /** The player shows a picture and plays sound, as far as the source has them. */
    fun confirm() {
        confirmed.value = true
    }

    /**
     * Has to be called once the picture can be seen, if [confirm] was called without it. The player has to confirm
     * it again, and otherwise the next attempt continues at [position].
     */
    fun checkAgain(position: Duration) {
        if (!isConfirmed) return
        startPosition = position
        confirmed.value = false
    }

    /** The user chose [position], the next attempt continues there even if this one never plays. */
    fun seekTo(position: Duration) {
        startPosition = position
    }

    /**
     * Prepare another attempt after the player failed at [position]. What played
     * before is tried again once, everything else falls back to HLS and then to the next method.
     *
     * @return where to continue, or null when playback has to end with an error.
     */
    fun next(position: Duration): Duration? {
        if (!hasNext) return null
        if (canRepeat) {
            hasRepeated = true
        } else if (isDash) {
            // The same tracks can still be playable in the other format.
            streamFormat = StreamFormat.HLS
        } else {
            fallbacks += 1
            failedMethod = source?.method
            val wasOriginal = source?.run { quality == null && !adaptsQuality && burnedSubtitle == null && audioMode == null }
            if (wasOriginal == true) failedOriginal = failedMethod
        }
        source = null
        // A player that never worked may still have reported some progress.
        return if (isConfirmed) position else startPosition
    }

    /**
     * Returns when an original file should have been confirmed by now, as players
     * don't always report that they can't play it. Never returns for HLS.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun awaitStartTimeout(wantsToPlay: Flow<Boolean>) {
        if (source?.method != PlaybackMethod.DIRECT) awaitCancellation()
        combine(wantsToPlay, confirmed) { wants, isConfirmed -> wants && !isConfirmed }
            .distinctUntilChanged()
            .mapLatest { isWaiting ->
                if (isWaiting) delay(DIRECT_START_TIMEOUT)
                isWaiting
            }.first { it }
    }
}
