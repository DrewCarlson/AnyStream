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
package anystream.service.dlna

import anystream.di.ServerScope
import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.MediaLinkId
import anystream.models.PlayableFormat
import anystream.models.PlaybackRequest
import anystream.models.UserId
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import anystream.service.stream.PlayerSession
import anystream.service.stream.StreamService
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val VIDEO_CODECS = listOf(
    "h264",
    "hevc",
    "mpeg4",
    "mpeg2video",
    "mpeg1video",
    "vc1",
    "wmv1",
    "wmv2",
    "wmv3",
    "msmpeg4v1",
    "msmpeg4v2",
    "msmpeg4v3",
    "h263",
    "mjpeg",
    "theora",
    "vp8",
    "vp9",
    "av1",
)
private val AUDIO_CODECS = listOf(
    "aac",
    "ac3",
    "eac3",
    "eac3_joc",
    "mp2",
    "mp3",
    "dts",
    "truehd",
    "flac",
    "alac",
    "opus",
    "vorbis",
    "pcm",
    "wmav1",
    "wmav2",
    "wmapro",
    "mlp",
    "adpcm_ms",
    "adpcm_ima_wav",
)

/** Nobody knows what a TV can play, so it gets every original that it asks for. */
private val PLAYS_ORIGINAL = PlaybackRequest(
    capabilities = ClientCapabilities(
        direct = listOf(
            PlayableFormat(
                containers = setOf("mp4", "mov", "mkv", "webm", "avi", "ts"),
                video = VIDEO_CODECS.map { VideoFormat(it, dynamicRanges = DynamicRange.entries.toSet()) },
                audio = AUDIO_CODECS.map { AudioFormat(it) },
            ),
        ),
        selectsAudioTrack = true,
    ),
)

/** What TVs with a tuner can play in MPEG-TS. */
private val PLAYS_CONVERTED = PlaybackRequest(
    capabilities = ClientCapabilities(
        hls = listOf(
            PlayableFormat(
                containers = setOf("ts"),
                video = listOf(VideoFormat("h264", maxLevel = 41, maxBitDepth = 8, limits = listOf(VideoLimit(1920, 1080, 60)))),
                audio = listOf(AudioFormat("aac", maxChannels = 2), AudioFormat("ac3")),
            ),
        ),
    ),
)

private data class StreamKey(
    /** The address of the TV. */
    val client: String,
    val userId: UserId,
    val mediaLinkId: MediaLinkId,
    val isConverted: Boolean,
)

private class SharedStream {
    /** Guards the start, so that several requests start one session. */
    val mutex = Mutex()

    @Volatile
    var session: PlayerSession? = null

    /** How many requests need it, guarded by the map of all streams like [idleJob]. */
    var users = 0
    var idleJob: Job? = null
}

/**
 * TVs neither tell when they start nor when they stop. All requests of one for the same file share a session, that ends
 * some time after the last one, or as soon as the TV plays something else.
 */
@SingleIn(ServerScope::class)
class DlnaStreams(
    private val streamService: StreamService,
    private val scope: CoroutineScope,
    private val idleTime: Duration,
) {
    @Inject
    constructor(streamService: StreamService, scope: CoroutineScope) : this(streamService, scope, 30.seconds)

    private val streams = mutableMapOf<StreamKey, SharedStream>()

    /**
     * Run [block] with the session of the TV at [client], which doesn't end meanwhile.
     *
     * @param startAt where to start converting, when that has to be started.
     * @throws anystream.service.stream.StreamStartException when the stream can't be started or exceeds the limits of the user.
     */
    suspend fun <T> use(
        client: String,
        viewer: DlnaViewer,
        mediaLinkId: MediaLinkId,
        isConverted: Boolean,
        startAt: Duration = ZERO,
        block: suspend (PlayerSession) -> T,
    ): T {
        val key = StreamKey(client, viewer.id, mediaLinkId, isConverted)
        val stream = synchronized(streams) {
            streams.getOrPut(key, ::SharedStream).also {
                it.users++
                it.idleJob?.cancel()
            }
        }
        try {
            val session = stream.mutex.withLock {
                stream.session?.takeIf { isUsable(it) } ?: start(key, stream, viewer, startAt)
            }
            return block(session)
        } finally {
            synchronized(streams) {
                stream.users--
                if (stream.users == 0) {
                    // The next one can be waiting for the end of this one when the user can't have more.
                    val isReplaced = streams.any { (other, next) -> other.client == client && other != key && next.users > 0 }
                    stream.idleJob = scope.launch {
                        if (!isReplaced && !stream.isUseless(key)) delay(idleTime)
                        closeIfIdle(key, stream)
                    }
                }
            }
        }
    }

    /** When the file can't be sent as it is, a conversion was started that nobody asked for. */
    private fun SharedStream.isUseless(key: StreamKey): Boolean = !key.isConverted && session?.original == null

    private suspend fun isUsable(session: PlayerSession): Boolean =
        if (session.original == null) {
            streamService.isSessionActive(session) && streamService.getSessionFailure(session) == null
        } else {
            // Another file can have replaced it.
            streamService.getOriginalSession(session.state.mediaLinkId, session.token) != null
        }

    private suspend fun start(
        key: StreamKey,
        stream: SharedStream,
        viewer: DlnaViewer,
        startAt: Duration,
    ): PlayerSession {
        stream.session?.let { streamService.closeSession(it) }
        // It would count as a second stream of the user.
        val previous = synchronized(streams) { streams.filterKeys { it.client == key.client && it != key }.toList() }
        previous.forEach { (previousKey, previousStream) -> closeIfIdle(previousKey, previousStream) }
        return streamService
            .startPlayback(
                mediaLinkId = key.mediaLinkId,
                userId = viewer.id,
                permissions = viewer.permissions,
                request = if (key.isConverted) PLAYS_CONVERTED else PLAYS_ORIGINAL,
                isAtHome = true,
                startAt = startAt,
            ).also {
                it.client = "DLNA"
                stream.session = it
            }
    }

    private suspend fun closeIfIdle(
        key: StreamKey,
        stream: SharedStream,
    ) {
        synchronized(streams) {
            if (stream.users > 0) return
            streams.remove(key, stream)
        }
        stream.session?.let { streamService.closeSession(it) }
    }

    /** Ends everything that isn't for [userId], also while a TV plays it. */
    suspend fun closeOthers(userId: UserId?) {
        val others = synchronized(streams) { streams.filterKeys { it.userId != userId }.values.toList() }
        others.forEach { stream -> stream.session?.let { streamService.closeSession(it) } }
    }
}
