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

import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.PlaybackSource
import anystream.models.SubtitleCue
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** While the server reads the file it only knows the cues around the position. */
private val RELOAD_INTERVAL = 30.seconds
private val CHECK_INTERVAL = 3.seconds
private const val MAX_LOAD_FAILURES = 3

/** Players report their position at least this often. */
private val POSITION_INTERVAL = 500.milliseconds

/**
 * The audio and subtitle tracks of what is playing. It is kept for all sessions of a file,
 * and has to be called by one thread at a time.
 */
class PlayerTracks(
    private val server: PlaybackOrigin,
    private val scope: CoroutineScope,
    private val delays: MediaDelays,
) {
    data class State(
        /** Empty for older servers. */
        val audio: List<AudioTrack> = emptyList(),
        /** The [AudioTrack.index] that is played. */
        val audioTrack: Int? = null,
        val subtitles: List<SubtitleTrack> = emptyList(),
        /** The [SubtitleTrack.id] that is shown. */
        val subtitleTrack: String? = null,
        val subtitleStatus: SubtitleStatus = SubtitleStatus.READY,
        val canBurnSubtitles: Boolean = false,
        /** Whether the account is why image subtitles can't be shown. */
        val isEncodingForbidden: Boolean = false,
        /** Whether the user may add subtitles from an online provider. */
        val canFindSubtitles: Boolean = false,
        /** How much later than in the file they are shown, negative when it is earlier. Images are never moved. */
        val subtitleDelay: Duration = ZERO,
    ) {
        val hasChoice: Boolean get() = audio.size > 1 || subtitles.isNotEmpty()

        val shownSubtitles: SubtitleTrack? get() = subtitles.find { it.id == subtitleTrack }

        fun canShow(track: SubtitleTrack): Boolean = !track.isImage || canBurnSubtitles

        /** Why [canShow] is false. */
        val missingSubtitlesNote: String
            get() = if (isEncodingForbidden) {
                "Image-based subtitles aren't available for your account"
            } else {
                "Image-based subtitles aren't supported yet"
            }
    }

    enum class SubtitleStatus { LOADING, READY, FAILED }

    private class Session(
        val mediaLinkId: MediaLinkId,
        val token: String,
        val origin: PlaybackOrigin,
        val position: () -> Duration,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Null until the user chooses something, every new session has to request it. */
    var choice: TrackChoice? = null
        private set

    /** Of the current session, null while there is none. */
    val token: String? get() = session?.token

    private val cues = MutableStateFlow(emptyList<SubtitleCue>())
    private var hasAllCues = false
    private var session: Session? = null
    private var mediaLinkId: MediaLinkId? = null
    private var loadJob: Job? = null

    /** Another file will be played. */
    fun reset() {
        end()
        mediaLinkId = null
        choice = null
        cues.value = emptyList()
        hasAllCues = false
        _state.value = State()
    }

    /** A session has started. */
    fun begin(
        mediaLinkId: MediaLinkId,
        token: String?,
        source: PlaybackSource,
        origin: PlaybackOrigin = server,
        position: () -> Duration,
    ) {
        session = token?.let { Session(mediaLinkId, it, origin, position) }
        this.mediaLinkId = mediaLinkId
        val previousTrack = _state.value.subtitleTrack
        val images = source.subtitleTracks.filter(SubtitleTrack::isImage).map(SubtitleTrack::id)
        // Without the picture there is nothing to show, so an image that wasn't drawn isn't active.
        val missingImages = images - setOfNotNull(source.burnedSubtitle)
        val showable = source.subtitleTracks.map(SubtitleTrack::id) - missingImages + listOf(null, TrackChoice.NO_SUBTITLES)
        // The file of chosen subtitles can be gone, and the server has selected others then.
        if (choice?.subtitleTrack !in showable) choice = choice?.copy(subtitleTrack = null)
        val sourceTrack = source.subtitleTrack.takeUnless { it in missingImages }
        // The user can have chosen another one after the request was sent.
        val chosenTrack = choice?.subtitleTrack
        val subtitleTrack = when (chosenTrack) {
            null -> sourceTrack
            TrackChoice.NO_SUBTITLES -> null
            else -> chosenTrack
        }
        _state.update {
            it.copy(
                audio = source.audioTracks,
                audioTrack = source.audioTrack,
                subtitles = source.subtitleTracks,
                subtitleTrack = subtitleTrack,
                canBurnSubtitles = source.canBurnSubtitles,
                isEncodingForbidden = source.limits?.allowsEncoding == false,
                canFindSubtitles = source.canFindSubtitles,
                subtitleDelay = delays[mediaLinkId],
            )
        }
        if (subtitleTrack != sourceTrack) remember()
        if (subtitleTrack != previousTrack || !hasAllCues) loadCues(keepsCues = subtitleTrack == previousTrack)
    }

    /** The session has ended, another one can follow. */
    fun end() {
        session = null
        loadJob?.cancel()
    }

    /** Playback has ended with an error, which drawing the subtitles can have caused. */
    fun fail() {
        end()
        if (_state.value.run { isImage(subtitleTrack) }) setStatus(SubtitleStatus.FAILED)
    }

    /** @return whether a new session has to be started. */
    fun chooseAudio(index: Int): Boolean {
        if (index == _state.value.audioTrack) return false
        choice = (choice ?: TrackChoice()).copy(audioTrack = index)
        _state.update { it.copy(audioTrack = index) }
        return true
    }

    /**
     * Show the subtitles with this [id], or none.
     *
     * @return whether a new session has to be started, because images are part of the picture.
     */
    fun chooseSubtitles(id: String?): Boolean {
        val current = _state.value
        if (id == current.subtitleTrack && current.subtitleStatus != SubtitleStatus.FAILED) return false
        if (current.subtitles.any { it.id == id && !current.canShow(it) }) return false
        choice = (choice ?: TrackChoice()).copy(subtitleTrack = id ?: TrackChoice.NO_SUBTITLES)
        _state.update { it.copy(subtitleTrack = id) }
        // A session that is still starting could draw what was wanted before.
        if (session == null || current.isImage(id) || current.isImage(current.subtitleTrack)) {
            loadJob?.cancel()
            hasAllCues = false
            cues.value = emptyList()
            setStatus(if (id == null) SubtitleStatus.READY else SubtitleStatus.LOADING)
            return true
        }
        remember()
        loadCues(keepsCues = false)
        return false
    }

    /** Show text subtitles later or earlier, which is kept for this file. */
    fun delaySubtitles(delay: Duration) {
        val mediaLinkId = mediaLinkId ?: return
        val newDelay = delay.coerceIn(-MAX_DELAY, MAX_DELAY)
        delays[mediaLinkId] = newDelay
        _state.update { it.copy(subtitleDelay = newDelay) }
    }

    /**
     * Show subtitles that the server has just stored for this file.
     *
     * @param sessionToken of the session that the url of the [track] belongs to.
     * @return whether a new session has to be started, because it was replaced meanwhile or an image is drawn.
     */
    fun addSubtitles(
        track: SubtitleTrack,
        sessionToken: String?,
    ): Boolean {
        if (_state.value.subtitles.none { it.id == track.id }) {
            _state.update { it.copy(subtitles = it.subtitles + track) }
            if (sessionToken != token) session = null
        }
        return chooseSubtitles(track.id)
    }

    /**
     * What to show, also between the reported [positions] while [isAdvancing].
     *
     * @param speeds how much faster than normal the positions advance.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun visibleCues(
        positions: Flow<Duration>,
        isAdvancing: Flow<Boolean>,
        speeds: Flow<Float>,
    ): Flow<List<SubtitleCue>> {
        // Zero while nothing advances.
        val currentSpeed = combine(isAdvancing, speeds) { advances, speed -> if (advances) speed.toDouble() else 0.0 }
        val subtitleDelay = state.map { it.subtitleDelay }.distinctUntilChanged()
        // Like the times in the file.
        val filePositions = combine(positions, subtitleDelay, Duration::minus)
        return combine(cues, filePositions, currentSpeed.distinctUntilChanged(), ::Triple)
            .transformLatest { (cues, position, speed) ->
                emit(cues.filter { position in it.start..<it.end })
                if (speed <= 0) return@transformLatest
                val end = position + POSITION_INTERVAL * speed
                val changes = cues
                    .flatMap { listOf(it.start, it.end) }
                    .filter { it > position && it < end }
                    .distinct()
                    .sorted()
                var current = position
                changes.forEach { change ->
                    delay((change - current) / speed)
                    current = change
                    emit(cues.filter { change in it.start..<it.end })
                }
            }.distinctUntilChanged()
    }

    private fun remember() {
        val session = session ?: return
        val choice = choice ?: return
        scope.launch {
            try {
                session.origin.rememberTracks(session.mediaLinkId, session.token, choice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                println("[player] failed to remember the tracks: $e")
            }
        }
    }

    private fun loadCues(keepsCues: Boolean) {
        loadJob?.cancel()
        hasAllCues = false
        if (!keepsCues) cues.value = emptyList()
        val state = _state.value
        val track = state.subtitles.find { it.id == state.subtitleTrack && it.url != null }
        if (track == null) {
            cues.value = emptyList()
            return setStatus(SubtitleStatus.READY)
        }
        val session = session ?: return
        setStatus(SubtitleStatus.LOADING)
        loadJob = scope.launch {
            var failures = 0
            while (!hasAllCues && failures < MAX_LOAD_FAILURES) {
                val position = session.filePosition()
                try {
                    val subtitles = session.origin.getSubtitles(track, position)
                    cues.value = if (subtitles.isComplete) {
                        subtitles.cues
                    } else {
                        (cues.value + subtitles.cues).distinct().sortedBy(SubtitleCue::start)
                    }
                    hasAllCues = subtitles.isComplete
                    failures = 0
                    setStatus(SubtitleStatus.READY)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    println("[player] failed to load subtitles: $e")
                    failures += 1
                }
                when {
                    failures > 0 -> delay(CHECK_INTERVAL)
                    !hasAllCues -> awaitReload(session, position)
                }
            }
            if (!hasAllCues) setStatus(SubtitleStatus.FAILED)
        }
    }

    /** Every request makes the server read a part of the file, so it is only repeated early after seeking. */
    private suspend fun awaitReload(
        session: Session,
        loadedPosition: Duration,
    ) {
        repeat((RELOAD_INTERVAL / CHECK_INTERVAL).toInt()) {
            delay(CHECK_INTERVAL)
            if (session.filePosition() - loadedPosition !in -CHECK_INTERVAL..RELOAD_INTERVAL * 2) return
        }
    }

    private fun Session.filePosition(): Duration = (position() - _state.value.subtitleDelay).coerceAtLeast(ZERO)

    private fun State.isImage(id: String?): Boolean = subtitles.any { it.id == id && it.isImage }

    private fun setStatus(status: SubtitleStatus) = _state.update { it.copy(subtitleStatus = status) }
}
