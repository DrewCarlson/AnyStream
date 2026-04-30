package anystream.routes

import anystream.data.MetadataDbQueries
import anystream.data.UserSession
import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.jobs.GenerateVideoPreviewJob
import anystream.library.LibraryCoordinator
import anystream.library.LibraryReader
import anystream.models.DirectoryId
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.RemoteId
import anystream.models.api.*
import anystream.models.filename
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sessions.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MediaLinkRoutes(
    private val libraryReader: LibraryReader,
    private val coordinator: LibraryCoordinator,
    private val mediaLinkDao: MediaLinkDao,
    private val queries: MetadataDbQueries,
    private val generateVideoPreviewJob: GenerateVideoPreviewJob,
    private val scope: CoroutineScope,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/medialink") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    route("/{mediaLinkId}") {
                        get { getMediaLink() }
                    }
                }
                withAnyPermission(Permission.ManageCollection) {
                    get { getMediaLinks() }

                    route("/libraries") {
                        get { getLibraryFolders() }

                        post("/unmapped") { getUnmappedFiles() }

                        get("/list-files") { getListFiles() }
                    }

                    route("/{mediaLinkId}") {
                        get("/generate-preview") { getGeneratePreview() }

                        route("/matches") {
                            put { putMediaLinkMatch() }
                        }

                        delete { deleteMediaLink() }
                    }
                }
            }
        }
    }

    suspend fun RoutingContext.getMediaLinks() {
        val parent = call.parameters["parent"]
        val result = when {
            !parent.isNullOrBlank() -> mediaLinkDao.findByDirectoryId(DirectoryId(parent))
            else -> mediaLinkDao.all()
        }
            // TODO: Sort in query
            .sortedBy { it.filename }
        call.respond(result)
    }

    suspend fun RoutingContext.getLibraryFolders() {
        call.respond(LibraryFolderList(libraryReader.getLibraryFolders()))
    }

    suspend fun RoutingContext.getUnmappedFiles() {
        val import = runCatching { call.receiveNullable<MediaScanRequest>() }
            .getOrNull() ?: return call.respond(UnprocessableEntity)
        call.respond(libraryReader.findUnmappedFiles(import))
    }

    suspend fun RoutingContext.getListFiles() {
        val root = call.parameters["root"]
        val showFiles = call.parameters["showFiles"]?.toBoolean() == true

        call.respond(libraryReader.listFiles(root, showFiles))
    }

    suspend fun RoutingContext.getGeneratePreview() {
        val mediaLink = mediaLink() ?: return call.respond(NotFound)
        scope.launch { generateVideoPreviewJob.execute(mediaLink.id) }
        call.respond(OK)
    }

    suspend fun RoutingContext.putMediaLinkMatch() {
        val mediaLink = mediaLink() ?: return call.respond(NotFound)
        val body = call.receive<JsonObject>()
        val remoteId = body["remoteId"]
            ?.jsonPrimitive
            ?.contentOrNull
            ?.let(RemoteId::parse)
            ?: return call.respond(UnprocessableEntity)
        call.respond(coordinator.rematch(mediaLink.id, remoteId))
    }

    suspend fun RoutingContext.deleteMediaLink() {
        val mediaLink = mediaLink() ?: return call.respond(NotFound)
        call.respond(coordinator.removeMediaLink(mediaLink.id))
    }

    suspend fun RoutingContext.getMediaLink() {
        val includeMetadata = call.parameters["includeMetadata"]?.toBoolean() == true
        val mediaLink = mediaLink() ?: return call.respond(NotFound)
        val session = call.sessions.get<UserSession>()!!
        val metadataId = mediaLink.metadataId
        val metadata = if (includeMetadata && metadataId != null) {
            queries.findMediaById(
                metadataId = metadataId,
                includeLinks = false,
                includePlaybackStateForUser = session.userId,
            )
        } else {
            null
        }
        val response = MediaLinkResponse(
            mediaLink = mediaLink,
            metadata = metadata,
        )
        call.respond(response)
    }

    private suspend fun RoutingContext.mediaLink(): MediaLink? {
        val mediaLinkId = call.parameters["mediaLinkId"]
            ?.takeIf(String::isNotBlank)
            ?.let(::MediaLinkId)
            ?: return run {
                call.respond(UnprocessableEntity)
                null
            }
        return mediaLinkDao.findById(mediaLinkId)
    }
}
