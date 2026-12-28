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

import anystream.acquisition.wanted.WantedItems
import anystream.data.UserSession
import anystream.db.StorageDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.jobs.DownloadConversions
import anystream.jobs.PreviewScheduler
import anystream.media.scanner.MediaFileScanner
import anystream.models.LibraryId
import anystream.models.MediaLink
import anystream.models.Permission
import anystream.models.api.StorageFile
import anystream.models.api.StorageFilesBody
import anystream.models.api.StorageFilesResponse
import anystream.models.api.StorageRemovalBody
import anystream.models.api.StorageRemovalResponse
import anystream.service.storage.StorageInsights
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val MAX_PAGE_SIZE = 200
private const val MAX_UNWATCHED_DAYS = 36_500

/** What takes space on the server, and how to get some back. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class StorageRoutes(
    private val insights: StorageInsights,
    private val storageDao: StorageDao,
    private val scanner: MediaFileScanner,
    private val downloads: DownloadConversions,
    private val previews: PreviewScheduler,
    private val wantedItems: WantedItems,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override fun init(parent: Route) {
        parent.route("/storage") {
            authenticate {
                withAnyPermission(Permission.ManageCollection) {
                    get { call.respond(insights.findOverview(contentAccess(userAccessDao))) }
                    get("/titles") { getTitles() }
                    get("/versions") { getVersions() }
                    post("/files") { getFiles() }
                    post("/remove") { removeVideos() }
                    delete("/downloads") {
                        downloads.deleteReady()
                        call.respond(NoContent)
                    }
                    delete("/previews") {
                        withContext(IO) { previews.deleteAll() }
                        call.respond(NoContent)
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.getTitles() {
        val unwatchedDays = call.parameters["unwatchedDays"]?.let {
            it.toIntOrNull()?.takeIf { days -> days in 1..MAX_UNWATCHED_DAYS } ?: return call.respond(UnprocessableEntity)
        }
        val unusedSince = unwatchedDays?.let { Clock.System.now() - it.days }
        call.respond(insights.findTitles(libraryId(), contentAccess(userAccessDao), unusedSince, offset(), limit()))
    }

    private suspend fun RoutingContext.getVersions() =
        call.respond(insights.findVersions(libraryId(), contentAccess(userAccessDao), offset(), limit()))

    private suspend fun RoutingContext.getFiles() {
        val body = runCatching { call.receive<StorageFilesBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        if (body.titleIds.size !in 1..StorageFilesBody.MAX_TITLES) return call.respond(UnprocessableEntity)
        val videos = storageDao.findVideosOfTitles(body.titleIds, body.libraryId, contentAccess(userAccessDao))
        call.respond(StorageFilesResponse(videos.map { StorageFile(it) }))
    }

    private suspend fun RoutingContext.removeVideos() {
        val body = runCatching { call.receive<StorageRemovalBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        if (body.files.size !in 1..StorageRemovalBody.MAX_FILES) return call.respond(UnprocessableEntity)
        val session = checkNotNull(call.principal<UserSession>())
        if (body.deleteFiles && !Permission.check(Permission.ConfigureSystem, session.permissions)) return call.respond(Forbidden)
        val seen = body.files.associateBy { it.id }
        val videos = storageDao.findVideos(seen.keys.toList(), contentAccess(userAccessDao))
        if (videos.isEmpty()) return call.respond(NotFound)
        // A movie whose file is new would count as one that never had any, and be downloaded again.
        wantedItems.refresh(videos.mapNotNull { it.metadataId }.distinct())
        val removed = videos.count { video ->
            // A scan can have found another file under the same name in the meantime.
            (!body.deleteFiles || StorageFile(video) == seen[video.id]) && remove(video, body.deleteFiles)
        }
        call.respond(StorageRemovalResponse(removed, videos.size - removed))
    }

    private suspend fun remove(
        video: MediaLink,
        deleteFile: Boolean,
    ): Boolean =
        try {
            if (deleteFile) {
                scanner.delete(video).also { if (it) logger.info("Deleted {}", video.filePath) }
            } else {
                scanner.remove(video)
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to remove {} from the library", video.filePath, e)
            false
        }

    private fun RoutingContext.libraryId(): LibraryId? = call.parameters["libraryId"]?.let(::LibraryId)

    private fun RoutingContext.offset(): Int = call.parameters["offset"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    private fun RoutingContext.limit(): Int = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, MAX_PAGE_SIZE) ?: MAX_PAGE_SIZE
}
