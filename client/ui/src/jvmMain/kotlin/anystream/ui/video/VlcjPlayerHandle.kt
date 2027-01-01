/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import anystream.client.AnyStreamClient
import anystream.client.MAX_DELAY
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.media.MediaRef
import uk.co.caprica.vlcj.media.TrackType
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventListener
import kotlin.math.cbrt
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

// Same as MediaPlayerComponentDefaults.EMBEDDED_MEDIA_PLAYER_ARGS
private val PLAYER_ARGS = listOf(
    "--video-title=vlcj video output",
    "--no-snapshot-preview",
    "--quiet",
    "--intf=dummy",
    // They are drawn over the picture, like those of HLS streams.
    "--no-spu",
)

// Also the id of the "Disable" entry VLC lists before the tracks.
private const val NO_TRACK = -1

private val TRACKS_INTERVAL = 250.milliseconds
private val MAX_TIME_STEP = 5.seconds
private val MAX_MISSING_END = 30.seconds

class VlcjPlayerHandle(
    private val client: AnyStreamClient,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) : BasePlayerHandle(client, dispatcher) {
    private val mediaPlayerFactory = MediaPlayerFactory(PLAYER_ARGS)
    val mediaPlayer = mediaPlayerFactory
        .mediaPlayers()
        .newEmbeddedMediaPlayer()

    override val playsWhileHidden get() = true

    private var tracksJob: Job? = null

    @Volatile
    private var openSource: PlaybackSource? = null

    /** Where to continue once VLC has finished the file. */
    @Volatile
    private var replayPosition = ZERO

    @Volatile
    private var hasEnded = false

    // A track chosen by its id is the current one even when VLC has no decoder for it,
    // it is reported as selected only when there is one.
    @Volatile
    private var isAudioSelected = false

    init {
        mediaPlayer.events().addMediaPlayerEventListener(VlcjEventHandler())
    }

    override fun play() {
        emitPlayWhenReady(true)
        if (hasEnded) replay() else mediaPlayer.controls().play()
    }

    override fun pause() {
        emitPlayWhenReady(false)
        mediaPlayer.controls().pause()
    }

    override fun seekTo(position: Duration) {
        if (hasEnded) {
            replayPosition = position
            replay()
        } else {
            mediaPlayer.controls().setTime(position.inWholeMilliseconds)
        }
        emitProgress(position)
    }

    override fun skipTime(time: Duration) {
        if (hasEnded) return seekTo((progressFlow.value + time).coerceIn(ZERO, durationFlow.value))
        mediaPlayer.controls().skipTime(time.inWholeMilliseconds)
        emitProgress(mediaPlayer.status().time().milliseconds)
    }

    /** VLC neither plays nor seeks a finished file, it has to be opened again. */
    private fun replay() {
        val source = openSource
        scope.launch {
            if (source == null || source !== openSource || !hasEnded) return@launch
            val position = replayPosition
            stopMedia()
            emitProgress(position)
            openMedia(source, position)
        }
    }

    /** Unknown until something is heard. */
    override val volume: Float?
        get() = mediaPlayer
            .audio()
            .volume()
            .takeIf { it >= 0 }
            ?.let { (it / 100f).coerceAtMost(1f) }

    override fun changeVolume(volume: Float) {
        mediaPlayer.audio().setVolume((volume * 100).roundToInt())
    }

    /** Only music has one, and VLC keeps the volume of everything else. */
    @Volatile
    private var hasLoudness = false

    override fun applyLoudness(loudness: Float) {
        hasLoudness = true
        // The volume of VLC follows the hearing, not the samples.
        mediaPlayer.audio().setVolume((cbrt(loudness) * 100).roundToInt())
    }

    override fun applySpeed(speed: Float) {
        mediaPlayer.controls().setRate(speed)
    }

    override val audioDelayFlow = MutableStateFlow<Duration?>(ZERO)

    override fun delayAudio(delay: Duration) {
        // Until it is open, the delay of the previous file is shown.
        val mediaLinkId = mediaLinkIdFlow.value?.takeIf { openSource != null } ?: return
        val newDelay = delay.coerceIn(-MAX_DELAY, MAX_DELAY)
        client.playbackPreferences.audioDelays[mediaLinkId] = newDelay
        audioDelayFlow.value = newDelay
        applyAudioDelay()
    }

    /** VLC forgets it with every media, and only knows it while something plays. */
    private fun applyAudioDelay() {
        scope.launch { mediaPlayer.audio().setDelay((audioDelayFlow.value ?: ZERO).inWholeMicroseconds) }
    }

    override suspend fun capabilities() = vlcjCapabilities()

    override suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    ) {
        openSource = source
        audioDelayFlow.value = mediaLinkIdFlow.value?.let(client.playbackPreferences.audioDelays::get) ?: ZERO
        replayPosition = ZERO
        hasEnded = false
        isAudioSelected = false
        val audioTrack = source.audioTrack?.takeIf { source.method == PlaybackMethod.DIRECT }
        val options = listOfNotNull(
            startPosition.takeIf { it > ZERO }?.let { ":start-time=${it.toDouble(SECONDS)}" },
            audioTrack?.let { ":audio-track=$it" },
        )
        check(mediaPlayer.media().prepare(source.url, *options.toTypedArray()))
        applySpeed(appliedSpeed)
        tracksJob = scope.launch { awaitTracks(source, audioTrack) }
        if (playWhenReadyFlow.value) {
            mediaPlayer.controls().play()
        } else {
            emitState(PlayerHandle.State.READY)
        }
    }

    /** Reports whether the tracks of [source] play as soon as it is known. */
    private suspend fun awaitTracks(
        source: PlaybackSource,
        audioTrack: Int?,
    ) {
        var played = ZERO
        var lastTime = mediaPlayer.status().time()
        var playAsExpected: Boolean? = null
        while (playAsExpected == null) {
            delay(TRACKS_INTERVAL)
            val time = mediaPlayer.status().time()
            // Larger steps are seeks.
            (time - lastTime).milliseconds.takeIf { it in ZERO..MAX_TIME_STEP }?.let { played += it }
            lastTime = time
            if (audioTrack != null && mediaPlayer.audio().track() == NO_TRACK) {
                // The option is ignored for tracks that aren't enabled, as most in mp4 files.
                val trackIds = mediaPlayer.audio().trackDescriptions().map { it.id() } - NO_TRACK
                trackIds.getOrNull(audioTrack)?.let(mediaPlayer.audio()::setTrack)
            }
            val statistics = mediaPlayer.media().info()?.statistics() ?: continue
            val tracks = VlcjTracks(
                hasLength = mediaPlayer.status().length() > 0,
                isVideoSelected = mediaPlayer.video().track() != NO_TRACK,
                isAudioSelected = isAudioSelected,
                displayedPictures = statistics.picturesDisplayed(),
                decodedAudio = statistics.decodedAudio(),
            )
            playAsExpected = tracks.playAsExpected(source, played)
        }
        if (playAsExpected) confirmPlayback() else fail(isUnplayable = true)
    }

    override fun stopMedia() {
        openSource = null
        tracksJob?.cancel()
        mediaPlayer.controls().stop()
    }

    override fun dispose() {
        super.dispose()
        // Runs after any player call that is still in progress.
        CoroutineScope(dispatcher).launch {
            mediaPlayer.release()
            mediaPlayerFactory.release()
        }
    }

    private inner class VlcjEventHandler : MediaPlayerEventListener {
        override fun playing(mediaPlayer: MediaPlayer?) {
            emitState(PlayerHandle.State.READY)
            emitPlayWhenReady(true)
            if (audioDelayFlow.value != ZERO) applyAudioDelay()
            // It can't be changed before.
            if (hasLoudness) scope.launch { applyLoudness(loudness) }
        }

        override fun paused(mediaPlayer: MediaPlayer?) {
            emitState(PlayerHandle.State.READY)
            emitPlayWhenReady(false)
        }

        override fun buffering(
            mediaPlayer: MediaPlayer,
            newCache: Float,
        ) {
            if (newCache >= 100f) {
                emitState(PlayerHandle.State.READY)
            } else {
                emitState(PlayerHandle.State.BUFFERING)
            }
        }

        override fun finished(mediaPlayer: MediaPlayer?) {
            // Files VLC can't read any further just end, too.
            val isOriginalFile = openSource?.method == PlaybackMethod.DIRECT
            if (isOriginalFile && durationFlow.value - progressFlow.value > MAX_MISSING_END) {
                fail(isUnplayable = true)
            } else {
                hasEnded = true
                emitState(PlayerHandle.State.ENDED)
            }
        }

        override fun timeChanged(
            mediaPlayer: MediaPlayer,
            newTime: Long,
        ) {
            // Zero is reported before the start position is applied.
            if (newTime > 0) emitProgress(newTime.milliseconds)
        }

        override fun lengthChanged(
            mediaPlayer: MediaPlayer?,
            newLength: Long,
        ) {
            if (newLength > 0) emitDuration(newLength.milliseconds)
        }

        override fun mediaChanged(
            mediaPlayer: MediaPlayer?,
            media: MediaRef?,
        ) {
        }

        override fun opening(mediaPlayer: MediaPlayer?) {
        }

        override fun stopped(mediaPlayer: MediaPlayer?) {
        }

        override fun forward(mediaPlayer: MediaPlayer?) {
        }

        override fun backward(mediaPlayer: MediaPlayer?) {
        }

        override fun positionChanged(
            mediaPlayer: MediaPlayer?,
            newPosition: Float,
        ) {
        }

        override fun seekableChanged(
            mediaPlayer: MediaPlayer?,
            newSeekable: Int,
        ) {
        }

        override fun pausableChanged(
            mediaPlayer: MediaPlayer?,
            newPausable: Int,
        ) {
        }

        override fun titleChanged(
            mediaPlayer: MediaPlayer?,
            newTitle: Int,
        ) {
        }

        override fun snapshotTaken(
            mediaPlayer: MediaPlayer?,
            filename: String?,
        ) {
        }

        override fun videoOutput(
            mediaPlayer: MediaPlayer?,
            newCount: Int,
        ) {
        }

        override fun scrambledChanged(
            mediaPlayer: MediaPlayer?,
            newScrambled: Int,
        ) {
        }

        override fun elementaryStreamAdded(
            mediaPlayer: MediaPlayer?,
            type: TrackType?,
            id: Int,
        ) {
        }

        override fun elementaryStreamDeleted(
            mediaPlayer: MediaPlayer?,
            type: TrackType?,
            id: Int,
        ) {
        }

        override fun elementaryStreamSelected(
            mediaPlayer: MediaPlayer?,
            type: TrackType?,
            id: Int,
        ) {
            if (type == TrackType.AUDIO) isAudioSelected = id != NO_TRACK
        }

        override fun corked(
            mediaPlayer: MediaPlayer?,
            corked: Boolean,
        ) {
        }

        override fun muted(
            mediaPlayer: MediaPlayer?,
            muted: Boolean,
        ) {
        }

        override fun volumeChanged(
            mediaPlayer: MediaPlayer?,
            volume: Float,
        ) {
        }

        override fun audioDeviceChanged(
            mediaPlayer: MediaPlayer?,
            audioDevice: String?,
        ) {
        }

        override fun chapterChanged(
            mediaPlayer: MediaPlayer?,
            newChapter: Int,
        ) {
        }

        override fun error(mediaPlayer: MediaPlayer?) {
            fail(isUnplayable = true)
        }

        override fun mediaPlayerReady(mediaPlayer: MediaPlayer?) {
        }
    }
}
