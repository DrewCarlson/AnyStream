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
package anystream.routes

import anystream.data.UserSession
import anystream.di.ServerScope
import anystream.jobs.PreviewStore
import anystream.json
import anystream.models.*
import anystream.models.api.MAX_DOWNLOAD_ITEMS
import anystream.models.api.PlaybackProgressRequest
import anystream.service.podcast.PodcastPlayback
import anystream.service.stream.AUDIO_REPRESENTATION
import anystream.service.stream.OriginalFile
import anystream.service.stream.PlayerSession
import anystream.service.stream.StreamService
import anystream.service.stream.StreamStartException
import anystream.service.stream.fileVersion
import anystream.service.stream.getPlaybackSessions
import anystream.util.HomeNetwork
import anystream.util.clientDevice
import anystream.util.withUserSession
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.*
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.Unauthorized
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.content.*
import io.ktor.server.auth.*
import io.ktor.server.http.content.*
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import io.ktor.websocket.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.drewcarlson.ktor.permissions.withPermission
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val HLS_CONTENT_TYPE = ContentType("application", "vnd.apple.mpegURL")
private val DASH_CONTENT_TYPE = ContentType.parse(DASH_MIME_TYPE)
private val WEB_VTT_CONTENT_TYPE = ContentType("text", "vtt")

/** All of them are video and audio types, which are never compressed. */
private val ORIGINAL_CONTENT_TYPES = mapOf(
    "mp4" to ContentType.Video.MP4,
    "mov" to ContentType.Video.QuickTime,
    "mkv" to ContentType("video", "x-matroska"),
    "webm" to ContentType("video", "webm"),
    "avi" to ContentType("video", "x-msvideo"),
    "ts" to ContentType("video", "mp2t"),
    "mp3" to ContentType.Audio.MPEG,
    "flac" to ContentType("audio", "flac"),
    "ogg" to ContentType.Audio.OGG,
    "wav" to ContentType("audio", "wav"),
    "aac" to ContentType("audio", "aac"),
    "aiff" to ContentType("audio", "aiff"),
)

internal val OriginalFile.contentType: ContentType get() = ORIGINAL_CONTENT_TYPES.getValue(container)

private const val FILE_BUFFER_SIZE = 64 * 1024

/** What the control frame of a socket has room for. */
private const val MAX_CLOSE_REASON_BYTES = 123

/** Reading the file fails once [job] ends, also in the middle of a response. */
internal class OriginalFileContent(
    path: Path,
    /** See [OriginalFile.version]. */
    version: String,
    override val contentType: ContentType,
    job: Job,
    private val onSent: (bytes: Long) -> Unit = {},
) : OutgoingContent.ReadChannelContent() {
    constructor(original: OriginalFile, contentType: ContentType, job: Job, onSent: (bytes: Long) -> Unit = {}) :
        this(original.path, original.version, contentType, job, onSent)

    private val file = path.toFile()
    private val context = Dispatchers.IO + job

    init {
        versions += EntityTagVersion(version)
    }

    override val contentLength = file.length()

    override fun readFrom() = readFrom(0..<contentLength)

    /** The reader of Ktor only ends with its job while it waits, which it never does for a fast player. */
    override fun readFrom(range: LongRange) =
        CoroutineScope(context)
            .writer {
                RandomAccessFile(file, "r").use { input ->
                    input.seek(range.first)
                    val buffer = ByteArray(FILE_BUFFER_SIZE)
                    var left = range.last - range.first + 1
                    while (left > 0) {
                        ensureActive()
                        val count = input.read(buffer, 0, minOf(left, FILE_BUFFER_SIZE.toLong()).toInt())
                        if (count < 0) break
                        channel.writeFully(buffer, 0, count)
                        channel.flush()
                        left -= count
                        onSent(count.toLong())
                    }
                }
            }.channel
}

/** Sends [original] until its [session] ends. */
internal suspend fun RoutingContext.respondOriginal(
    original: OriginalFile,
    contentType: ContentType,
    session: PlayerSession,
) {
    val job = session.job
    val failure = try {
        call.respond(OriginalFileContent(original, contentType, job, session.activity::addSent))
        null
    } catch (e: Exception) {
        if (job.isActive) throw e
        e
    }
    if (!job.isActive) endConnection(failure)
}

/** Ends a response that isn't complete. Ktor leaves the connection open, on which the client would wait for the rest. */
internal fun RoutingContext.endConnection(cause: Exception?): Nothing {
    (call.pipelineCall.engineCall as? NettyApplicationCall)?.context?.close()
    // Ends the call without an error in the log.
    throw IOException("The session ended", cause)
}

internal fun PlayerSession.withUrl(track: SubtitleTrack): SubtitleTrack =
    if (track.isImage) track else track.copy(url = "/api/stream/${state.mediaLinkId}/subtitles/${track.id}?token=$token")

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class StreamRoutes(
    private val streamService: StreamService,
    private val previewStore: PreviewStore,
    private val homeNetwork: HomeNetwork,
    private val podcastPlayback: PodcastPlayback,
    private val liveTv: anystream.service.livetv.LiveDirectory,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            route("/stream") {
                authenticate {
                    withPermission(Permission.ConfigureSystem) {
                        get { getPlaybackSessions() }
                    }
                }

                route("/{mediaLinkId}") {
                    authenticate {
                        get("/state") { getPlaybackState() }
                        put("/tracks") { rememberTracks() }
                    }

                    route("/hls") {
                        get("/playlist.m3u8") { getHlsPlaylist() }
                        get("/master.m3u8") { getMasterPlaylist() }
                        route("/subtitles/{trackId}") {
                            get("/playlist.m3u8") { getSubtitlePlaylist() }
                            get("/{segmentFile}") { getSubtitleSegment() }
                        }
                        get("/{segmentFile}") { getHlsSegment() }
                    }
                    route("/dash") {
                        get("/manifest.mpd") { getDashManifest() }
                        get("/subtitles/{trackId}/{segmentFile}") { getSubtitleSegment() }
                        get("/{representation}/{segmentFile}") { getDashSegment() }
                    }
                    get("/subtitles/{trackId}") { getSubtitles() }
                    // Some players only recognize the format by the file name.
                    get("/direct/{name}") { getOriginalFile() }
                }

                authenticate {
                    post("/progress") { addOfflineProgress() }
                    delete("/stop/{id}") { stopSession() }
                }
            }
            webSocket("/ws/stream/{mediaLinkId}/state") { wsPlaybackState() }
        }
    }

    suspend fun RoutingContext.getPlaybackSessions() {
        call.respond(streamService.getPlaybackSessions(previewStore))
    }

    suspend fun RoutingContext.getPlaybackState() {
        val session = checkNotNull(call.principal<UserSession>())
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)
        val playbackState =
            streamService.getPlaybackState(mediaLinkId, session.userId, session.permissions)
        if (playbackState == null) {
            call.respond(NotFound)
        } else {
            call.respond(playbackState)
        }
    }

    suspend fun RoutingContext.addOfflineProgress() {
        val session = checkNotNull(call.principal<UserSession>())
        val request = runCatching { call.receive<PlaybackProgressRequest>() }
            .getOrNull()
            ?.takeIf { it.entries.size <= MAX_DOWNLOAD_ITEMS }
            ?: return call.respond(UnprocessableEntity)
        if (request.userId != session.userId) return call.respond(Conflict)
        streamService.addOfflineProgress(
            userId = session.userId,
            permissions = session.permissions,
            entries = request.entries,
            clockOffset = Clock.System.now() - request.sentAt,
        )
        call.respond(NoContent)
    }

    suspend fun RoutingContext.getHlsPlaylist() =
        respondStreamText(HLS_CONTENT_TYPE) { mediaLinkId, token ->
            streamService.getPlaylist(mediaLinkId, token, size = call.parameters["size"]?.toIntOrNull())
        }

    suspend fun RoutingContext.getMasterPlaylist() =
        respondStreamText(HLS_CONTENT_TYPE) { mediaLinkId, token ->
            streamService.getMasterPlaylist(mediaLinkId, token, withSubtitles = call.parameters["subtitles"] == "true")
        }

    suspend fun RoutingContext.getSubtitlePlaylist() =
        respondStreamText(HLS_CONTENT_TYPE) { mediaLinkId, token ->
            streamService.getSubtitlePlaylist(mediaLinkId, token, call.parameters["trackId"]!!)
        }

    suspend fun RoutingContext.getSubtitleSegment() =
        respondStreamText(WEB_VTT_CONTENT_TYPE) { mediaLinkId, token ->
            val index = call.parameters["segmentFile"]!!.removeSuffix(".vtt").toIntOrNull()
            index?.let { streamService.getSubtitleSegment(mediaLinkId, token, call.parameters["trackId"]!!, it) }
        }

    private suspend fun RoutingContext.respondStreamText(
        contentType: ContentType,
        find: suspend (MediaLinkId, token: String) -> String?,
    ) {
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)
        val token = call.parameters["token"]
            ?: return call.respond(Unauthorized)

        val text = find(mediaLinkId, token)
        if (text == null) {
            call.respond(NotFound)
        } else {
            call.respondText(text, contentType)
        }
    }

    suspend fun RoutingContext.getHlsSegment() {
        val segmentFilePath = call.parameters["segmentFile"]
            ?: return call.respond(NotFound)
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)
        val token = segmentFilePath.substringBefore('-')
        val segmentFile = segmentFilePath.substringAfter('-', "")

        val filePath = streamService.getFilePathForSegment(mediaLinkId, token, segmentFile)
        if (filePath == null) {
            call.respond(NotFound)
        } else {
            val contentType = if (segmentFile.endsWith(".mp4")) {
                ContentType.Video.MP4
            } else {
                ContentType.Video.MPEG
            }
            val bytes = withContext(Dispatchers.IO) { runCatching { filePath.fileSize() }.getOrDefault(0) }
            call.respond(LocalPathContent(filePath, contentType))
            streamService.addSent(token, bytes)
        }
    }

    suspend fun RoutingContext.getDashManifest() =
        respondStreamText(DASH_CONTENT_TYPE) { mediaLinkId, token ->
            streamService.getManifest(mediaLinkId, token, withSubtitles = call.parameters["subtitles"] == "true")
        }

    suspend fun RoutingContext.getDashSegment() {
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)
        val token = call.parameters["token"]
            ?: return call.respond(Unauthorized)
        val representation = call.parameters["representation"]!!
        val contentType = if (representation == AUDIO_REPRESENTATION) ContentType.Audio.MP4 else ContentType.Video.MP4
        val name = call.parameters["segmentFile"]!!.removeSuffix(".mp4")
        if (name == "init") {
            val header = streamService.getDashHeader(mediaLinkId, token, representation)
                ?: return call.respond(NotFound)
            return call.respondBytes(header, contentType)
        }
        val segment = name.toIntOrNull()?.let { streamService.getDashSegment(mediaLinkId, token, representation, it) }
            ?: return call.respond(NotFound)
        call.respondOutputStream(contentType, contentLength = segment.size) { segment.writeTo(this) }
        streamService.addSent(token, segment.size)
    }

    suspend fun RoutingContext.rememberTracks() {
        val userId = checkNotNull(call.principal<UserSession>()).userId
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)
        val choice = runCatching { call.receive<TrackChoice>() }.getOrNull()
            ?: return call.respond(UnprocessableEntity)
        val session = call.parameters["token"]?.let { streamService.getSession(mediaLinkId, it, userId) }
            ?: return call.respond(NotFound)
        streamService.rememberTracks(session, choice)
        call.respond(OK)
    }

    suspend fun RoutingContext.getSubtitles() {
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)
        val token = call.parameters["token"]
            ?: return call.respond(Unauthorized)
        if (call.parameters["format"] == "vtt") {
            return respondStreamText(WEB_VTT_CONTENT_TYPE) { id, _ -> streamService.getWebVtt(id, token, call.parameters["trackId"]!!) }
        }
        val position = call.parameters["position"]?.toLongOrNull()?.milliseconds ?: Duration.ZERO
        val subtitles = streamService.getSubtitles(mediaLinkId, token, call.parameters["trackId"]!!, position)
        call.respond(subtitles ?: NotFound)
    }

    suspend fun RoutingContext.getOriginalFile() {
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)
        val token = call.parameters["token"]
            ?: return call.respond(Unauthorized)

        val session = streamService.getOriginalSession(mediaLinkId, token)
        val original = session?.original
        if (original == null) {
            call.respond(NotFound)
        } else {
            call.response.header(HttpHeaders.CacheControl, "private, no-store")
            respondOriginal(original, original.contentType, session)
        }
    }

    suspend fun RoutingContext.stopSession() {
        val session = checkNotNull(call.principal<UserSession>())
        val delete = call.parameters["delete"]?.toBoolean() ?: true
        val canStopAny = Permission.check(Permission.ConfigureSystem, session.permissions)
        val message = call.parameters["message"]?.takeIf { canStopAny }
        if (message != null && !message.isSessionMessage) return call.respond(UnprocessableEntity)
        val stopped = streamService.stopSession(
            tokenOrId = call.parameters["id"]!!,
            userId = session.userId.takeUnless { canStopAny },
            deleteOutput = delete,
            message = message?.trim(),
        )
        call.respond(if (stopped) OK else NotFound)
    }

    private suspend fun PlayerSession.toSource(): PlaybackSource {
        val isDash = streamService.getPlan(this)?.format == StreamFormat.DASH
        val original = original
        val path = when {
            original != null -> "direct/video.${original.container}"
            isDash -> "dash/manifest.mpd"
            adaptsQuality -> "hls/master.m3u8"
            else -> "hls/playlist.m3u8"
        }
        return PlaybackSource(
            url = "/api/stream/${state.mediaLinkId}/$path?token=$token",
            masterUrl = streamService
                .getMasterPlaylist(state.mediaLinkId, token, withSubtitles = true)
                ?.let { "/api/stream/${state.mediaLinkId}/hls/master.m3u8?token=$token&subtitles=true" },
            mimeType = (original?.contentType ?: if (isDash) DASH_CONTENT_TYPE else HLS_CONTENT_TYPE).toString(),
            method = method,
            hasVideo = hasVideo,
            frameRate = frameRate,
            hasAudio = hasAudio,
            audioTrack = audioTrack,
            audioTracks = tracks.audio,
            subtitleTracks = tracks.subtitles.map(::withUrl),
            subtitleTrack = tracks.subtitle?.id,
            canFindSubtitles = canFindSubtitles,
            canBurnSubtitles = canBurnSubtitles,
            burnedSubtitle = tracks.subtitle?.takeIf { it.isImage }?.id,
            qualities = qualities.available,
            quality = qualities.current,
            originalQuality = qualities.original,
            limits = shownLimits,
            canAdaptQuality = canAdaptQuality,
            adaptsQuality = adaptsQuality,
            audioModes = if (hasAudio) AudioMode.entries.toSet() else emptySet(),
            audioMode = audioMode,
            previewsUrl = "/api/image/previews/${state.mediaLinkId}".takeIf { hasPreviews() },
            markers = markers,
        )
    }

    private suspend fun PlayerSession.hasPreviews(): Boolean =
        withContext(Dispatchers.IO) {
            runCatching { previewStore.hasPreviews(state.mediaLinkId, mediaPath.fileVersion()) }.getOrDefault(false)
        }

    suspend fun DefaultWebSocketServerSession.wsPlaybackState() = withUserSession { play(it) }

    private suspend fun DefaultWebSocketServerSession.play(userSession: UserSession) {
        check(Permission.check(Permission.ViewCollection, userSession.permissions))
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)

        val request = receiveDeserialized<PlaybackRequest>()
        if (podcastPlayback.play(this, userSession, mediaLinkId, request)) return

        var startedSession: PlayerSession? = null
        try {
            coroutineScope {
                val start = launch {
                    request.channelId?.let { channel ->
                        val airing = liveTv.tune(userSession, anystream.models.api.TvTune(channel, request.airingStart), remember = false)
                        if (airing?.file != mediaLinkId || airing.airing.start != request.airingStart) {
                            throw StreamStartException("This program is no longer available", isRefused = true)
                        }
                    }
                    startedSession = streamService.startPlayback(
                        mediaLinkId = mediaLinkId,
                        userId = userSession.userId,
                        permissions = userSession.permissions,
                        request = request,
                        isAtHome = homeNetwork.isAtHome(call),
                    )
                }
                // A player that is gone must not keep the encoder busy.
                val disconnect = launch {
                    closeReason.join()
                    start.cancel()
                }
                start.join()
                disconnect.cancel()
            }
            startedSession?.let { session ->
                val device = call.clientDevice()
                session.device = device?.name
                session.client = device?.client
                serveSession(session)
            }
        } catch (e: StreamStartException) {
            val code = if (e.isRefused) CloseReason.Codes.TRY_AGAIN_LATER else CloseReason.Codes.INTERNAL_ERROR
            close(closeReason(code, e.message.orEmpty()))
        } finally {
            // The user can be signed out at any moment, also between the start and the first message.
            startedSession?.let { withContext(NonCancellable) { streamService.closeSession(it) } }
        }
    }

    private suspend fun DefaultWebSocketServerSession.serveSession(session: PlayerSession) {
        // Older clients only read the state and build the playlist url from its id.
        val state = json.encodeToJsonElement(session.state.copy(id = PlaybackStateId(session.token)))
        val source = json.encodeToJsonElement(session.toSource())
        send(Frame.Text(JsonObject(state.jsonObject + ("source" to source)).toString()))

        launch {
            var sentMinutesLeft: Int? = null
            // todo: provide flow from stream service, remove polling
            while (true) {
                delay(2.seconds)
                val minutesLeft = session.viewingMinutesLeft
                if (minutesLeft != sentMinutesLeft) {
                    send(Frame.Text(JsonObject(mapOf(VIEWING_MINUTES_LEFT to JsonPrimitive(minutesLeft))).toString()))
                    sentMinutesLeft = minutesLeft
                }
                val failure = streamService.getSessionFailure(session)
                if (failure != null) {
                    return@launch close(closeReason(CloseReason.Codes.INTERNAL_ERROR, failure))
                }
                if (!streamService.isSessionActive(session)) {
                    val message = session.endMessage
                    if (message != null) send(Frame.Text(JsonObject(mapOf(END_MESSAGE to JsonPrimitive(message))).toString()))
                    return@launch close(closeReason(CloseReason.Codes.GOING_AWAY, message ?: "Session ended by server"))
                }
            }
        }

        for (frame in incoming) {
            if (frame is Frame.Text) {
                val message = json.parseToJsonElement(frame.readText()).jsonObject
                streamService.updatePosition(session, json.decodeFromJsonElement<PlaybackState>(message).position)
                // Older clients don't send it.
                message[IS_PAUSED]?.jsonPrimitive?.booleanOrNull?.let { session.isPaused = it }
            }
        }
    }
}

/** With as much of the [text] as a socket can close with. */
private fun closeReason(
    code: CloseReason.Codes,
    text: String,
): CloseReason {
    if (text.encodeToByteArray().size <= MAX_CLOSE_REASON_BYTES) return CloseReason(code, text)
    var end = 0
    var bytes = "…".encodeToByteArray().size
    while (end < text.length) {
        val next = text.offsetByCodePoints(end, 1)
        bytes += text.substring(end, next).encodeToByteArray().size
        if (bytes > MAX_CLOSE_REASON_BYTES) break
        end = next
    }
    return CloseReason(code, text.take(end).trimEnd() + "…")
}
