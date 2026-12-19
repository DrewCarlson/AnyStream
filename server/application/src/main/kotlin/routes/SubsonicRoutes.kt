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

import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.di.ServerScope
import anystream.metadata.core.ImageScaler
import anystream.metadata.core.MetadataImageStore
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.api.MusicTrack
import anystream.models.filename
import anystream.service.stream.DownloadProvider
import anystream.service.stream.StreamServiceQueries
import anystream.service.stream.music.AudioConverter
import anystream.service.stream.music.ConvertedAudio
import anystream.service.subsonic.SubsonicError
import anystream.service.subsonic.SubsonicException
import anystream.service.subsonic.SubsonicLibrary
import anystream.service.subsonic.SubsonicLogin
import anystream.service.subsonic.SubsonicPlaylists
import anystream.service.subsonic.SubsonicRequest
import anystream.service.subsonic.audioSuffix
import anystream.service.subsonic.audioType
import anystream.service.subsonic.findBitrate
import anystream.service.subsonic.notFound
import anystream.service.subsonic.subsonicFailure
import anystream.service.subsonic.subsonicObject
import anystream.service.subsonic.subsonicResponse
import anystream.service.subsonic.toSubsonicJson
import anystream.service.subsonic.toSubsonicXml
import anystream.util.HomeNetwork
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.plus
import io.ktor.http.withCharset
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.serialization.json.JsonObject
import java.nio.file.FileSystem
import kotlin.io.path.extension
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val XML = ContentType.Application.Xml.withCharset(Charsets.UTF_8)

/** For apps that want another format without telling how good it should be. */
private const val DEFAULT_BITRATE = 192_000

private val CONVERTED_FORMATS = mapOf("mp3" to ConvertedAudio.MP3, "aac" to ConvertedAudio.AAC, "opus" to ConvertedAudio.OPUS)

/** What OpenSubsonic adds to the API, each in its first version. */
private val EXTENSIONS = listOf("apiKeyAuthentication", "formPost", "songLyrics", "transcodeOffset")

private const val PRIVATE = "private, no-store"

/**
 * The OpenSubsonic API, with which other music apps play from the music libraries. Unlike all other routes they are not
 * below `/api`, because the apps add `/rest` to the address of the server. Errors have the status 200 with their own code.
 */
@SingleIn(ServerScope::class)
@Inject
class SubsonicRoutes(
    private val login: SubsonicLogin,
    private val library: SubsonicLibrary,
    private val playlists: SubsonicPlaylists,
    private val musicDao: MusicDao,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val downloads: DownloadProvider,
    private val streamQueries: StreamServiceQueries,
    private val audioConverter: AudioConverter,
    private val imageStore: MetadataImageStore,
    private val imageScaler: ImageScaler,
    private val homeNetwork: HomeNetwork,
    private val fs: FileSystem,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/rest/{method}") {
            get { answer(call.request.queryParameters) }
            post {
                val isForm = call.request.contentType().match(ContentType.Application.FormUrlEncoded)
                answer(call.request.queryParameters + if (isForm) call.receiveParameters() else Parameters.Empty)
            }
        }
    }

    private suspend fun RoutingContext.answer(parameters: Parameters) {
        val method = call.pathParameters["method"]!!.removeSuffix(".view")
        try {
            // Apps ask for it to find out how to sign in.
            if (method == "getOpenSubsonicExtensions") return respond(parameters, subsonicResponse(getExtensions()))
            val request = login.authenticate(method, parameters)
            when (method) {
                "stream" -> stream(request)
                "download" -> download(request)
                "getCoverArt" -> getCoverArt(request)
                else -> respondContent(method, parameters, request)
            }
        } catch (e: SubsonicException) {
            respond(parameters, subsonicFailure(e))
        }
    }

    private suspend fun RoutingContext.respondContent(
        method: String,
        parameters: Parameters,
        request: SubsonicRequest,
    ) {
        val content = getAccount(method, request) ?: library.answer(method, request) ?: playlists.answer(method, request)
        if (content == null) {
            val failure = subsonicFailure(SubsonicException(SubsonicError.GENERIC, "'$method' is not supported"))
            respond(parameters, failure, HttpStatusCode.NotFound)
        } else {
            respond(parameters, subsonicResponse(content))
        }
    }

    private suspend fun RoutingContext.respond(
        parameters: Parameters,
        response: JsonObject,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) {
        call.response.header(HttpHeaders.CacheControl, PRIVATE)
        if (parameters["f"] == "json") {
            call.respondText(response.toSubsonicJson(), ContentType.Application.Json, status)
        } else {
            call.respondText(response.toSubsonicXml(), XML, status)
        }
    }

    private fun getExtensions(): JsonObject =
        subsonicObject("openSubsonicExtensions" to EXTENSIONS.map { subsonicObject("name" to it, "versions" to listOf(1)) })

    private fun getAccount(
        method: String,
        request: SubsonicRequest,
    ): JsonObject? =
        when (method) {
            "ping" -> subsonicObject()
            "getLicense" -> subsonicObject("license" to subsonicObject("valid" to true))
            "tokenInfo" -> subsonicObject("tokenInfo" to subsonicObject("username" to request.username))
            "getUser" -> subsonicObject("user" to describeUser(request))
            else -> null
        }

    private fun describeUser(request: SubsonicRequest): JsonObject {
        val roles = listOf("stream", "download", "playlist").map { "${it}Role" to true } +
            listOf("admin", "settings", "upload", "coverArt", "comment", "podcast", "jukebox", "share", "videoConversion")
                .map { "${it}Role" to false }
        return subsonicObject("username" to request.username, "scrobblingEnabled" to true, *roles.toTypedArray())
    }

    private suspend fun findTrack(request: SubsonicRequest): Pair<MusicTrack, MediaLink> {
        val track = musicDao.findTracksById(listOf(request.requireId()), request.access).singleOrNull() ?: notFound()
        return track to (mediaLinkDao.findById(track.mediaLinkId, request.access) ?: notFound())
    }

    private suspend fun RoutingContext.stream(request: SubsonicRequest) {
        val (track, file) = findTrack(request)
        val format = request.text("format")?.lowercase()
        val isOriginal = format == "raw"
        val limit = listOfNotNull(
            request.number("maxBitRate")?.takeIf { !isOriginal && it in 1..Int.MAX_VALUE / 1000 }?.times(1000),
            streamQueries.fetchLimits(request.userId, homeNetwork.isAtHome(call)).maxBitrate,
        ).minOrNull()
        val startAt = if (isOriginal) ZERO else (request.number("timeOffset") ?: 0).seconds
        val isTooLarge = limit != null && file.findBitrate(track.duration).let { it == null || it > limit }
        val wanted = CONVERTED_FORMATS[format]
        if (!isTooLarge && startAt == ZERO && (wanted == null || format == file.audioSuffix)) return sendOriginal(request, file)

        val path = file.filePath?.let(fs::getPath) ?: notFound()
        val target = wanted ?: ConvertedAudio.MP3
        call.response.header(HttpHeaders.CacheControl, PRIVATE)
        call.response.header(HttpHeaders.AcceptRanges, "none")
        call.respondOutputStream(ContentType.parse(target.mimeType)) {
            audioConverter.convert(path, target, limit ?: DEFAULT_BITRATE, this, startAt)
        }
    }

    private suspend fun RoutingContext.download(request: SubsonicRequest) {
        val (_, file) = findTrack(request)
        val disposition = ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, file.filename)
        call.response.header(HttpHeaders.ContentDisposition, disposition.toString())
        sendOriginal(request, file)
    }

    private suspend fun RoutingContext.sendOriginal(
        request: SubsonicRequest,
        file: MediaLink,
    ) {
        val original = downloads.findFile(file.id, request.userId, request.permissions) ?: notFound()
        call.response.header(HttpHeaders.CacheControl, PRIVATE)
        coroutineScope { call.respond(OriginalFileContent(original, file.audioType, coroutineContext.job)) }
    }

    /** Of an album, or of the album of a track. Playlists and artists have the id of an album as their picture. */
    private suspend fun RoutingContext.getCoverArt(request: SubsonicRequest) {
        val title = metadataDao.find(request.requireId(), request.access)?.takeIf { it.mediaKind == MediaKind.MUSIC } ?: notFound()
        val image = listOfNotNull(title.id, title.rootId).firstNotNullOfOrNull { imageStore.get(it, ImageType.POSTER) } ?: notFound()
        val file = imageScaler.scale(image.path, request.number("size") ?: 0)
        val type = when {
            file == image.path -> ContentType.parse(image.mimeType)
            file.extension == "png" -> ContentType.Image.PNG
            else -> ContentType.Image.JPEG
        }
        call.response.header(HttpHeaders.CacheControl, "private, max-age=600")
        call.response.header("X-Content-Type-Options", "nosniff")
        call.respond(LocalPathContent(file, type))
    }
}
