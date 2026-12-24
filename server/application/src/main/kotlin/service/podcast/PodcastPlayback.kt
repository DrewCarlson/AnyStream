/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.service.podcast

import anystream.data.UserSession
import anystream.db.PodcastDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackRequest
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.util.ObjectId
import anystream.util.PublicHttp
import anystream.util.findAccess
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentLength
import io.ktor.http.headersOf
import io.ktor.http.isSuccess
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.RoutingContext
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock

private const val BUFFER_SIZE = 32 * 1024

/** Some players only recognize the format by the file name. */
private val EXTENSIONS = mapOf(
    "audio/mpeg" to "mp3",
    "audio/mp4" to "m4a",
    "audio/aac" to "aac",
    "audio/ogg" to "ogg",
    "video/mp4" to "mp4",
)

/** Plays episodes through the server, so that players need no access to their address and tell where they are. */
@SingleIn(ServerScope::class)
@Inject
class PodcastPlayback(
    private val dao: PodcastDao,
    private val userAccessDao: UserAccessDao,
    private val http: PublicHttp,
) {
    private class Audio(
        val episodeId: MetadataId,
        val url: String,
        val mimeType: String,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** By the secret in the address, as long as the player is connected. */
    private val audios = ConcurrentHashMap<String, Audio>()

    /** Serves the player until it leaves. Returns false when it asks for something else than an episode. */
    suspend fun play(
        socket: DefaultWebSocketServerSession,
        userSession: UserSession,
        mediaLinkId: MediaLinkId,
        request: PlaybackRequest,
    ): Boolean {
        val userId = userSession.userId
        val episodeId = MetadataId(mediaLinkId.value)
        val audio = dao.findAudio(userId, episodeId, userAccessDao.findAccess(userSession)) ?: return false
        if (request.failedMethod != null) {
            socket.close(CloseReason(CloseReason.Codes.INTERNAL_ERROR, "This episode can't be played"))
            return true
        }
        val token = ObjectId.next() + ObjectId.next()
        val now = Clock.System.now()
        val state = PlaybackState(
            id = PlaybackStateId(token),
            mediaLinkId = mediaLinkId,
            position = audio.position,
            userId = userId,
            metadataId = episodeId,
            runtime = audio.duration,
            createdAt = now,
            updatedAt = now,
        )
        val source = PlaybackSource(
            url = "/api/podcasts/episodes/$episodeId/audio.${EXTENSIONS[audio.mimeType] ?: "bin"}?token=$token",
            mimeType = audio.mimeType,
            method = PlaybackMethod.DIRECT,
            hasVideo = false,
        )
        audios[token] = Audio(episodeId, audio.url, audio.mimeType)
        try {
            val message = json.encodeToJsonElement(state).jsonObject + ("source" to json.encodeToJsonElement(source))
            socket.send(Frame.Text(JsonObject(message).toString()))
            for (frame in socket.incoming) {
                if (frame !is Frame.Text) continue
                val position = json.decodeFromString<PlaybackState>(frame.readText()).position
                dao.savePosition(userId, episodeId, position, audio.duration)
            }
        } finally {
            audios.remove(token)
        }
        return true
    }

    /** Sends the part of the audio that the player asks for. */
    suspend fun RoutingContext.respondAudio(
        episodeId: MetadataId,
        token: String,
    ) {
        val audio = audios[token]?.takeIf { it.episodeId == episodeId } ?: return call.respond(HttpStatusCode.NotFound)
        var hasStarted = false
        try {
            http.get(
                audio.url,
                { call.request.header(HttpHeaders.Range)?.let { header(HttpHeaders.Range, it) } },
            ) { response ->
                if (response.status.isSuccess()) {
                    hasStarted = true
                    call.respond(ProxiedAudio(response, audio.mimeType) { audios.containsKey(token) })
                } else {
                    logger.info("An episode can't be loaded, the answer was {}", response.status.value)
                    val isRangeWrong = response.status == HttpStatusCode.RequestedRangeNotSatisfiable
                    call.respond(if (isRangeWrong) response.status else HttpStatusCode.BadGateway)
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (!hasStarted) {
                logger.info("An episode can't be loaded: {}", e.toString())
                return call.respond(HttpStatusCode.BadGateway)
            }
            call.disconnect()
            // Ends the call without an error in the log.
            throw IOException("The audio ended early", e)
        }
    }

    /** Ktor leaves the connection open, on which the player would wait for the rest. */
    private fun RoutingCall.disconnect() {
        (pipelineCall.engineCall as? NettyApplicationCall)?.context?.close()
    }
}

private class ProxiedAudio(
    private val response: HttpResponse,
    mimeType: String,
    private val isWanted: () -> Boolean,
) : OutgoingContent.WriteChannelContent() {
    override val status = response.status
    override val contentType = ContentType.parse(mimeType)
    override val contentLength = response.contentLength()
    override val headers = headersOf(
        *listOf(HttpHeaders.AcceptRanges, HttpHeaders.ContentRange)
            .mapNotNull { name -> response.headers[name]?.let { name to listOf(it) } }
            .toTypedArray(),
        HttpHeaders.CacheControl to listOf("private, no-store"),
        "X-Content-Type-Options" to listOf("nosniff"),
    )

    override suspend fun writeTo(channel: ByteWriteChannel) {
        val source = response.bodyAsChannel()
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val count = source.readAvailable(buffer)
            if (count < 0) break
            if (!isWanted()) throw IOException("The session ended")
            channel.writeFully(buffer, 0, count)
            channel.flush()
        }
    }
}
