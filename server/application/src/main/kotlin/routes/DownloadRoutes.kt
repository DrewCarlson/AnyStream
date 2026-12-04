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
package anystream.routes

import anystream.data.UserSession
import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.SessionId
import anystream.models.api.DownloadChecksRequest
import anystream.models.api.DownloadInfo
import anystream.models.api.DownloadInfoRequest
import anystream.models.api.DownloadTracksRequest
import anystream.models.api.MAX_DOWNLOAD_ITEMS
import anystream.service.stream.DownloadProvider
import anystream.service.stream.DownloadableFile
import anystream.util.DEVICE_ONLY
import anystream.util.SqlSessionStorage
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.Accepted
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.sessions.sessionId
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.drewcarlson.ktor.permissions.withAnyPermission
import kotlin.time.Duration.Companion.seconds

private val ACCESS_CHECK_INTERVAL = 10.seconds

/**
 * Original files for devices that play them without a connection. A download can take days, so every request is
 * authorized by the session of the user instead of a token.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class DownloadRoutes(
    private val downloads: DownloadProvider,
    private val sessionStorage: SqlSessionStorage,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/downloads") {
            // A file is only sent as long as the session of the device exists, which keys don't have.
            authenticate(DEVICE_ONLY) {
                withAnyPermission(Permission.ViewCollection) {
                    post("/check") { checkDownloads() }
                    route("/{mediaLinkId}") {
                        post { getInfo() }
                        get("/file") { getFile() }
                        put("/tracks") { rememberTracks() }
                        get("/subtitles/{trackId}") { getSubtitles() }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.checkDownloads() {
        val session = checkNotNull(call.principal<UserSession>())
        val request = runCatching { call.receive<DownloadChecksRequest>() }
            .getOrNull()
            ?.takeIf { it.mediaLinkIds.size <= MAX_DOWNLOAD_ITEMS }
            ?: return call.respond(UnprocessableEntity)
        if (request.userId != session.userId) return call.respond(Conflict)
        call.respond(downloads.check(session.userId, session.permissions, request.mediaLinkIds))
    }

    private suspend fun RoutingContext.getInfo() {
        val session = checkNotNull(call.principal<UserSession>())
        val request = runCatching { call.receive<DownloadInfoRequest>() }.getOrNull()
            ?: return call.respond(UnprocessableEntity)
        if (request.userId != session.userId) return call.respond(Conflict)
        val download = downloads.describe(mediaLinkId(), session.userId, session.permissions, request.capabilities)
            ?: return call.respond(NotFound)
        // Nothing converts it later.
        if (!download.isPlayable) return call.respond(UnprocessableEntity)
        call.respond(download.toInfo(mediaLinkId()))
    }

    private fun DownloadableFile.toInfo(mediaLinkId: MediaLinkId): DownloadInfo {
        val url = "/api/downloads/$mediaLinkId"
        return DownloadInfo(
            version = file.version,
            size = size,
            runtime = info.runtime,
            source = PlaybackSource(
                url = "$url/file?version=${file.version.encodeURLParameter()}",
                mimeType = file.contentType.toString(),
                method = PlaybackMethod.DIRECT,
                hasVideo = info.video != null,
                frameRate = info.video?.frameRate,
                hasAudio = info.audio != null,
                audioTrack = info.audio?.position,
                audioTracks = info.audioTracks,
                subtitleTracks = subtitles.map { track ->
                    if (track.isImage) track else track.copy(url = "$url/subtitles/${track.id.encodeURLPathPart()}")
                },
                subtitleTrack = subtitle,
                markers = markers,
            ),
        )
    }

    private suspend fun RoutingContext.getFile() {
        val session = checkNotNull(call.principal<UserSession>())
        val sessionId = SessionId(checkNotNull(call.sessionId<UserSession>()))
        val file = downloads.findFile(mediaLinkId(), session.userId, session.permissions)
            ?: return call.respond(NotFound)
        // Parts of different files must not be mixed.
        if (call.parameters["version"].let { it != null && it != file.version }) return call.respond(Conflict)
        call.response.header(HttpHeaders.CacheControl, "private, no-store")
        coroutineScope {
            val watch = launch {
                do {
                    delay(ACCESS_CHECK_INTERVAL)
                } while (sessionStorage.find(sessionId) != null && downloads.isAllowed(mediaLinkId(), session.userId, session.permissions))
                this@coroutineScope.coroutineContext.job.cancel()
            }
            call.respond(OriginalFileContent(file, ContentType.Application.OctetStream, coroutineContext.job))
            watch.cancelAndJoin()
        }
    }

    private suspend fun RoutingContext.rememberTracks() {
        val session = checkNotNull(call.principal<UserSession>())
        val request = runCatching { call.receive<DownloadTracksRequest>() }.getOrNull()
            ?: return call.respond(UnprocessableEntity)
        if (request.userId != session.userId) return call.respond(Conflict)
        val isKnown =
            downloads.rememberTracks(mediaLinkId(), session.userId, session.permissions, request.version, request.tracks)
        call.respond(if (isKnown) NoContent else NotFound)
    }

    private suspend fun RoutingContext.getSubtitles() {
        val session = checkNotNull(call.principal<UserSession>())
        when (val subtitles = downloads.findSubtitles(mediaLinkId(), session.userId, session.permissions, call.parameters["trackId"]!!)) {
            is DownloadProvider.Subtitles.Ready -> call.respond(subtitles.cues)
            DownloadProvider.Subtitles.Loading -> call.respond(Accepted)
            null -> call.respond(NotFound)
        }
    }

    private fun RoutingContext.mediaLinkId() = MediaLinkId(call.parameters["mediaLinkId"]!!)
}
