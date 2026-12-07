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
import anystream.di.ServerScope
import anystream.metadata.core.MetadataImageStore
import anystream.models.Descriptor
import anystream.models.ImageType
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.service.dlna.CONNECTION_MANAGER
import anystream.service.dlna.CONTENT_DIRECTORY
import anystream.service.dlna.CONVERTED_FEATURES
import anystream.service.dlna.DLNA_PATH
import anystream.service.dlna.DlnaDevice
import anystream.service.dlna.DlnaLibrary
import anystream.service.dlna.DlnaPage
import anystream.service.dlna.DlnaSettings
import anystream.service.dlna.DlnaStreams
import anystream.service.dlna.DlnaViewer
import anystream.service.dlna.ORIGINAL_FEATURES
import anystream.service.dlna.PROTOCOLS
import anystream.service.dlna.SEARCH_CAPABILITIES
import anystream.service.dlna.SUBTITLE_TYPE
import anystream.service.dlna.SoapRequest
import anystream.service.dlna.UpnpException
import anystream.service.dlna.createDidl
import anystream.service.dlna.originalType
import anystream.service.dlna.parseSearchCriteria
import anystream.service.dlna.parseSoap
import anystream.service.dlna.soapFault
import anystream.service.dlna.soapResponse
import anystream.service.dlna.toSubRip
import anystream.service.dlna.writeSegments
import anystream.service.stream.StreamService
import anystream.service.stream.StreamStartException
import anystream.util.HomeNetwork
import anystream.util.TrustedProxies
import anystream.util.parseAddress
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.BadRequest
import io.ktor.http.HttpStatusCode.Companion.InternalServerError
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.RequestedRangeNotSatisfiable
import io.ktor.http.HttpStatusCode.Companion.ServiceUnavailable
import io.ktor.http.content.OutgoingContent
import io.ktor.http.withCharset
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.ClosedByteChannelException
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private const val MAX_REQUEST_SIZE = 64 * 1024
private const val CONTENT_FEATURES = "contentFeatures.dlna.org"
private const val TRANSFER_MODE = "transferMode.dlna.org"
private const val TIME_SEEK_RANGE = "TimeSeekRange.dlna.org"

/** Like `npt=335.1-` or `npt=0:05:35.1-0:10:00`. */
private val TIME_RANGE = Regex("""\s*npt=(?:(\d{1,4}):(\d{1,2}):)?(\d{1,7}(?:\.\d{1,9})?)-.*""", RegexOption.IGNORE_CASE)

/** The answer to a HEAD request, for which no stream is started. */
private class FileHead(
    override val contentType: ContentType,
    override val contentLength: Long?,
) : OutgoingContent.NoContent()

/**
 * Lets TVs without an app browse and play, see [DlnaSettings]. They can't sign in, so everything looks as if it didn't
 * exist to everyone outside the home network.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class DlnaRoutes(
    private val settings: DlnaSettings,
    private val device: DlnaDevice,
    private val library: DlnaLibrary,
    private val streams: DlnaStreams,
    private val streamService: StreamService,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val imageStore: MetadataImageStore,
    private val homeNetwork: HomeNetwork,
    private val trustedProxies: TrustedProxies,
) : RoutingController {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override fun init(parent: Route) {
        parent.route("/dlna") {
            get("/description.xml") { withViewer { respondXml(device.describe(trustedProxies.serverUrl(call))) } }
            get("/content-directory.xml") { withViewer { respondXml(readResource("content-directory.xml")) } }
            get("/connection-manager.xml") { withViewer { respondXml(readResource("connection-manager.xml")) } }
            post("/content-directory") { control(CONTENT_DIRECTORY) { request, viewer -> useContentDirectory(request, viewer) } }
            post("/connection-manager") { control(CONNECTION_MANAGER) { request, _ -> useConnectionManager(request) } }
            get("/images/{metadataId}.jpg") { getImage() }
            get("/subtitles/{mediaLinkId}.srt") { getSubtitles() }
            // Some TVs only recognize the format by the file name.
            get("/files/{mediaLinkId}/{name}") { getOriginal() }
            get("/converted/{mediaLinkId}/{name}") { getConverted() }
        }
    }

    /**
     * Only runs [block] for devices in the home network. Browsers there could be tricked by any website, but tell that
     * with their headers: the origin, or the name of a website that resolves to this server.
     */
    private suspend fun RoutingContext.withViewer(block: suspend (DlnaViewer) -> Unit) {
        val isWebsite = HttpHeaders.Origin in call.request.headers ||
            parseAddress(trustedProxies.serverUrl(call).substringAfter("://")) == null
        val viewer = if (!isWebsite && homeNetwork.isAtHome(call)) settings.findViewer() else null
        if (viewer == null) call.respond(NotFound) else block(viewer)
    }

    /** The server turns HEAD into GET before it looks for the route, only the connection still knows it. */
    private val RoutingContext.isHead: Boolean get() = call.request.local.method == HttpMethod.Head

    private val RoutingContext.baseUrl: String get() = trustedProxies.serverUrl(call) + DLNA_PATH

    private fun readResource(name: String): String = checkNotNull(javaClass.getResource("/dlna/$name")).readText()

    private suspend fun RoutingContext.respondXml(
        text: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = call.respondText(text, ContentType.Text.Xml.withCharset(Charsets.UTF_8), status)

    /** Runs an action of [service]. */
    private suspend fun RoutingContext.control(
        service: String,
        action: suspend RoutingContext.(SoapRequest, DlnaViewer) -> List<Pair<String, Any>>,
    ) = withViewer { viewer ->
        val body = call.receiveChannel().readRemaining(MAX_REQUEST_SIZE + 1L).readByteArray()
        call.response.header("EXT", "")
        try {
            val request = body.takeIf { it.size <= MAX_REQUEST_SIZE }?.let(::parseSoap) ?: throw UpnpException.invalidArguments()
            respondXml(soapResponse(service, request.action, action(request, viewer)))
        } catch (e: UpnpException) {
            respondXml(soapFault(e), InternalServerError)
        }
    }

    private suspend fun RoutingContext.useContentDirectory(
        request: SoapRequest,
        viewer: DlnaViewer,
    ): List<Pair<String, Any>> {
        val updateId = System.currentTimeMillis() / 60_000
        val offset = request.arguments["StartingIndex"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = request.arguments["RequestedCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val page = when (request.action) {
            "GetSearchCapabilities" -> {
                return listOf("SearchCaps" to SEARCH_CAPABILITIES)
            }

            "GetSortCapabilities" -> {
                return listOf("SortCaps" to "")
            }

            // Changes aren't counted, so TVs that remember lists have to ask again after a while.
            "GetSystemUpdateID" -> {
                return listOf("Id" to updateId)
            }

            "Browse" -> {
                browse(request.arguments, viewer, offset, limit)
            }

            "Search" -> {
                val condition = parseSearchCriteria(request.arguments["SearchCriteria"].orEmpty())
                val folderId = request.arguments["ContainerID"] ?: throw UpnpException.invalidArguments()
                library.search(folderId, condition, viewer, offset, limit) ?: throw UpnpException.noSuchContainer()
            }

            else -> {
                throw UpnpException.invalidAction()
            }
        }
        return listOf(
            "Result" to createDidl(page.objects, baseUrl, viewer.limits),
            "NumberReturned" to page.objects.size,
            "TotalMatches" to page.total,
            "UpdateID" to updateId,
        )
    }

    private suspend fun browse(
        arguments: Map<String, String>,
        viewer: DlnaViewer,
        offset: Int,
        limit: Int,
    ): DlnaPage {
        val id = arguments["ObjectID"] ?: throw UpnpException.invalidArguments()
        val page = when (arguments["BrowseFlag"]) {
            "BrowseMetadata" -> library.find(id, viewer)?.let { DlnaPage(listOf(it), total = 1) }
            "BrowseDirectChildren" -> library.findChildren(id, viewer, offset, limit)
            else -> throw UpnpException.invalidArguments()
        }
        return page ?: throw UpnpException.noSuchObject()
    }

    private fun useConnectionManager(request: SoapRequest): List<Pair<String, Any>> =
        when (request.action) {
            "GetProtocolInfo" -> listOf("Source" to PROTOCOLS, "Sink" to "")

            "GetCurrentConnectionIDs" -> listOf("ConnectionIDs" to 0)

            "GetCurrentConnectionInfo" -> listOf(
                "RcsID" to -1,
                "AVTransportID" to -1,
                "ProtocolInfo" to "",
                "PeerConnectionManager" to "",
                "PeerConnectionID" to -1,
                "Direction" to "Output",
                "Status" to "OK",
            )

            else -> throw UpnpException.invalidAction()
        }

    /** Episodes without a picture have the one of their show. */
    private suspend fun RoutingContext.getImage() =
        withViewer { viewer ->
            val metadata = metadataDao.find(MetadataId(call.parameters["metadataId"]!!), viewer.access)
            val image = listOfNotNull(metadata?.id, metadata?.rootId)
                .firstNotNullOfOrNull { id -> imageStore.get(id, ImageType.POSTER) }
                ?: return@withViewer call.respond(NotFound)
            try {
                call.respond(LocalPathContent(image.path, ContentType.parse(image.mimeType)))
            } catch (_: ClosedByteChannelException) {
                // The TV shows something else by now.
            }
        }

    private suspend fun RoutingContext.getSubtitles() =
        withViewer { viewer ->
            val id = MediaLinkId(call.parameters["mediaLinkId"]!!)
            val cues = try {
                streamService.getSubtitleFile(id, viewer.access, viewer.subtitleLanguages)
            } catch (e: IOException) {
                logger.warn("Failed to read the subtitles of file '{}'", id, e)
                null
            } ?: return@withViewer call.respond(NotFound)
            call.respondText(cues.toSubRip(), ContentType.parse(SUBTITLE_TYPE).withCharset(Charsets.UTF_8))
        }

    private suspend fun RoutingContext.getOriginal() =
        withViewer { viewer ->
            val file = findFile(viewer) ?: return@withViewer call.respond(NotFound)
            val contentType = file.originalType?.let { ContentType.parse(it) } ?: return@withViewer call.respond(NotFound)
            addHeaders(file, viewer, ORIGINAL_FEATURES)
            if (isHead) {
                call.response.header(HttpHeaders.AcceptRanges, "bytes")
                return@withViewer call.respond(FileHead(contentType, file.sizeBytes))
            }
            stream {
                streams.use(clientAddress, viewer, file.id, isConverted = false) { session ->
                    val original = session.original
                    if (original == null) {
                        call.respond(NotFound)
                    } else {
                        // With a limited bandwidth it can be a version that was prepared.
                        val isFile = original.path.toString() == file.filePath
                        respondOriginal(original, if (isFile) contentType else original.contentType, session.job)
                    }
                }
            }
        }

    private suspend fun RoutingContext.getConverted() =
        withViewer { viewer ->
            val file = findFile(viewer) ?: return@withViewer call.respond(NotFound)
            val range = call.request.header(TIME_SEEK_RANGE)
            val startAt = if (range == null) ZERO else parseTimeSeek(range) ?: return@withViewer call.respond(BadRequest)
            addHeaders(file, viewer, CONVERTED_FEATURES)
            call.response.header(HttpHeaders.AcceptRanges, "none")
            if (isHead) return@withViewer call.respond(FileHead(ContentType.Video.MPEG, contentLength = null))
            stream {
                streams.use(clientAddress, viewer, file.id, isConverted = true, startAt = startAt) { session ->
                    val plan = streamService.getPlan(session) ?: return@use call.respond(NotFound)
                    if (startAt >= plan.runtime && startAt > ZERO) return@use call.respond(RequestedRangeNotSatisfiable)
                    if (range != null) {
                        val start = plan.segmentStarts[plan.segmentAt(startAt)].toNpt()
                        call.response.header(TIME_SEEK_RANGE, "npt=$start-${plan.runtime.toNpt()}/${plan.runtime.toNpt()}")
                    }
                    call.respondBytesWriter(ContentType.Video.MPEG) { writeSegments(streamService, session, plan, startAt) }
                }
            }
        }

    /** TVs show their own message when there is no stream, so the reason is only in the log. */
    private suspend fun RoutingContext.stream(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: StreamStartException) {
            logger.warn("No stream for the TV at {}: {}", clientAddress, e.message)
            call.respond(ServiceUnavailable)
        }
    }

    private val RoutingContext.clientAddress: String get() = trustedProxies.clientAddress(call).address

    private suspend fun RoutingContext.findFile(viewer: DlnaViewer): MediaLink? =
        mediaLinkDao
            .findById(MediaLinkId(call.parameters["mediaLinkId"]!!), viewer.access)
            ?.takeIf { it.descriptor == Descriptor.VIDEO && it.extraType == null }

    private suspend fun RoutingContext.addHeaders(
        file: MediaLink,
        viewer: DlnaViewer,
        features: String,
    ) {
        call.response.header(CONTENT_FEATURES, features)
        call.response.header(TRANSFER_MODE, "Streaming")
        call.response.header(HttpHeaders.CacheControl, "private, no-store")
        // Samsung only shows subtitles that are also named here.
        if ("getCaptionInfo.sec" !in call.request.headers) return
        if (library.hasSubtitles(file, viewer)) call.response.header("CaptionInfo.sec", "$baseUrl/subtitles/${file.id.value}.srt")
    }
}

/** Where to start, null when [text] can't be read. */
internal fun parseTimeSeek(text: String): Duration? {
    val (hours, minutes, seconds) = TIME_RANGE.matchEntire(text)?.destructured ?: return null
    return ((hours.toLongOrNull() ?: 0L) * 3600 + (minutes.toLongOrNull() ?: 0L) * 60).seconds + seconds.toDouble().seconds
}

private fun Duration.toNpt(): String = "%.3f".format(Locale.ROOT, toDouble(SECONDS))
