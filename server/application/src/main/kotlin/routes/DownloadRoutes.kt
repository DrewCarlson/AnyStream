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

import anystream.data.NextDownloadQueries
import anystream.data.UserSession
import anystream.db.DownloadConversionOrder
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.jobs.DownloadConversions
import anystream.jobs.PreviewStore
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.SessionId
import anystream.models.SubtitleTrack
import anystream.models.api.DownloadChecksRequest
import anystream.models.api.DownloadInfo
import anystream.models.api.DownloadInfoRequest
import anystream.models.api.DownloadTracksRequest
import anystream.models.api.KEPT_EPISODES
import anystream.models.api.MAX_DOWNLOAD_ITEMS
import anystream.service.acquisition.SentFiles
import anystream.service.stream.DownloadProvider
import anystream.service.stream.DownloadableFile
import anystream.service.stream.OriginalFile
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
import io.ktor.http.HttpStatusCode.Companion.TooManyRequests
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
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.sessions.sessionId
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.withAnyPermission
import kotlin.time.Duration.Companion.seconds

/** How often a download that is running checks whether its session still exists. */
internal val ACCESS_CHECK_INTERVAL = 10.seconds

private const val CONVERTED_VERSION = "converted-"
private const val MAX_ORDER_ID_LENGTH = 100

/** Of the extras when there are pictures for seeking. */
private const val PREVIEWS_REVISION = "-previews"

/**
 * Files for devices that play them without a connection. A download can take days, so every request is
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
    private val conversions: DownloadConversions,
    private val nextDownloads: NextDownloadQueries,
    private val accessDao: UserAccessDao,
    private val sessionStorage: SqlSessionStorage,
    private val previewStore: PreviewStore,
    private val sentFiles: SentFiles,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/downloads") {
            // A file is only sent as long as the session of the device exists, which keys don't have.
            authenticate(DEVICE_ONLY) {
                withAnyPermission(Permission.ViewCollection) {
                    post("/check") { checkDownloads() }
                    get("/shows/{showId}") { getNextDownloads() }
                    route("/{mediaLinkId}") {
                        post { getInfo() }
                        get("/file") { getFile() }
                        get("/extras") { getExtras() }
                        put("/tracks") { rememberTracks() }
                        get("/subtitles/{trackId}") { getSubtitles() }
                        route("/orders/{orderId}") {
                            get { getOrder() }
                            delete { deleteOrder() }
                        }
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
        val checks = downloads.check(session.userId, session.permissions, request.mediaLinkIds)
        val answer = withContext(IO) {
            checks.map { check ->
                val hasPreviews = check.version?.let { previewStore.hasPreviews(check.mediaLinkId, it) } == true
                if (hasPreviews) check.copy(extras = "${check.extras}$PREVIEWS_REVISION") else check
            }
        }
        call.respond(answer)
    }

    /** What the server has found or created since the file was downloaded. */
    private suspend fun RoutingContext.getExtras() {
        val session = checkNotNull(call.principal<UserSession>())
        val extras = downloads
            .findExtras(mediaLinkId(), session.userId, session.permissions)
            ?.run { copy(subtitleTracks = subtitleTracks.withUrls(mediaLinkId())) }
            ?: return call.respond(NotFound)
        val previewsUrl = findPreviewsUrl(mediaLinkId(), extras.version) ?: return call.respond(extras)
        call.respond(extras.copy(revision = "${extras.revision}$PREVIEWS_REVISION", previewsUrl = previewsUrl))
    }

    private suspend fun findPreviewsUrl(
        mediaLinkId: MediaLinkId,
        version: String,
    ): String? = withContext(IO) { "/api/image/previews/$mediaLinkId".takeIf { previewStore.hasPreviews(mediaLinkId, version) } }

    private suspend fun RoutingContext.getInfo() {
        val session = checkNotNull(call.principal<UserSession>())
        val request = runCatching { call.receive<DownloadInfoRequest>() }.getOrNull()
            ?: return call.respond(UnprocessableEntity)
        if (request.userId != session.userId) return call.respond(Conflict)
        val orderId = request.order
        // Only apps that don't know orders leave it out, others would get a larger file than they asked for.
        if (orderId != null && orderId.length > MAX_ORDER_ID_LENGTH) return call.respond(UnprocessableEntity)
        val download =
            downloads.describe(mediaLinkId(), session.userId, session.permissions, request.capabilities, request.quality)
                ?: return call.respond(NotFound)
        val conversion = download.conversion
        if (conversion == null || orderId == null) {
            if (!download.isPlayable) return call.respond(UnprocessableEntity)
            return call.respond(download.toInfo(mediaLinkId()))
        }
        val order = conversions.order(session.userId, orderId, mediaLinkId(), download.file.version, conversion.quality)
            ?: return call.respond(TooManyRequests)
        call.respond(download.toConvertedInfo(mediaLinkId(), order, conversion.estimatedSize))
    }

    /** All that differs from the original is what was converted, the times and the order of the tracks are the same. */
    private suspend fun DownloadableFile.toConvertedInfo(
        mediaLinkId: MediaLinkId,
        order: DownloadConversionOrder,
        estimatedSize: Long,
    ): DownloadInfo {
        val original = toInfo(mediaLinkId)
        val version = "$CONVERTED_VERSION${order.id}"
        return original.copy(
            version = version,
            size = order.sizeBytes ?: estimatedSize,
            source = original.source.copy(
                url = "/api/downloads/$mediaLinkId/file?version=$version",
                mimeType = ContentType.Video.MP4.toString(),
                audioTracks = original.source.audioTracks.map { it.copy(codec = "aac") },
                subtitleTracks = original.source.subtitleTracks.filterNot(SubtitleTrack::isImage),
            ),
            convertedFrom = original.version,
            conversion = conversions.describe(order),
        )
    }

    private suspend fun DownloadableFile.toInfo(mediaLinkId: MediaLinkId): DownloadInfo {
        val url = "/api/downloads/$mediaLinkId"
        val previewsUrl = findPreviewsUrl(mediaLinkId, file.version)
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
                subtitleTracks = subtitles.withUrls(mediaLinkId),
                subtitleTrack = subtitle,
                previewsUrl = previewsUrl,
                markers = markers,
            ),
            extras = if (previewsUrl == null) extras else "$extras$PREVIEWS_REVISION",
        )
    }

    /** The cues are loaded from here, as those of a stream need its token. */
    private fun List<SubtitleTrack>.withUrls(mediaLinkId: MediaLinkId) =
        map { track ->
            if (track.isImage) track else track.copy(url = "/api/downloads/$mediaLinkId/subtitles/${track.id.encodeURLPathPart()}")
        }

    private suspend fun RoutingContext.getFile() {
        val session = checkNotNull(call.principal<UserSession>())
        val sessionId = SessionId(checkNotNull(call.sessionId<UserSession>()))
        val version = call.parameters["version"]
        val file = findFile(session, version) ?: return
        call.response.header(HttpHeaders.CacheControl, "private, no-store")
        val isOriginal = version?.startsWith(CONVERTED_VERSION) != true
        if (isOriginal) sentFiles.during(mediaLinkId()) { sendFile(file, session, sessionId) } else sendFile(file, session, sessionId)
    }

    private suspend fun RoutingContext.sendFile(
        file: OriginalFile,
        session: UserSession,
        sessionId: SessionId,
    ) {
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

    /** Null when the call was answered instead. */
    private suspend fun RoutingContext.findFile(
        session: UserSession,
        version: String?,
    ): OriginalFile? {
        val conversionId = version?.takeIf { it.startsWith(CONVERTED_VERSION) }?.removePrefix(CONVERTED_VERSION)?.toIntOrNull()
        val original = downloads.findFile(mediaLinkId(), session.userId, session.permissions)
        val file = if (conversionId == null) original else conversions.findFile(conversionId, session.userId, mediaLinkId())
        return when {
            original == null -> null.also { call.respond(NotFound) }

            // Parts of different files must not be mixed.
            file == null || (conversionId == null && version != null && version != file.version) -> null.also { call.respond(Conflict) }

            else -> file
        }
    }

    private suspend fun RoutingContext.getOrder() {
        val session = checkNotNull(call.principal<UserSession>())
        val order = findOrder(session) ?: return call.respond(NotFound)
        call.respond(conversions.describe(order))
    }

    /** Only when it is one of this file. */
    private suspend fun RoutingContext.findOrder(session: UserSession): DownloadConversionOrder? =
        conversions.find(session.userId, orderId())?.takeIf { it.mediaLinkId == mediaLinkId() }

    private suspend fun RoutingContext.deleteOrder() {
        val session = checkNotNull(call.principal<UserSession>())
        val isDeleted = findOrder(session) != null && conversions.delete(session.userId, orderId())
        call.respond(if (isDeleted) NoContent else NotFound)
    }

    private suspend fun RoutingContext.getNextDownloads() {
        val session = checkNotNull(call.principal<UserSession>())
        // The device removes files by the answer.
        if (call.parameters["user"] != session.userId.value) return call.respond(Conflict)
        val count = call.parameters["count"]?.toIntOrNull()?.takeIf { it in 1..KEPT_EPISODES.last() }
            ?: return call.respond(UnprocessableEntity)
        val access = accessDao.findAccess(session.userId, session.permissions)
        val next = nextDownloads.find(MetadataId(call.parameters["showId"]!!), session.userId, access, count)
            ?: return call.respond(NotFound)
        call.respond(next)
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

    private fun RoutingContext.orderId() = call.parameters["orderId"]!!

    private fun RoutingContext.mediaLinkId() = MediaLinkId(call.parameters["mediaLinkId"]!!)
}
