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
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.api.SubtitleDownloadRequest
import anystream.models.api.SubtitleDownloadResponse
import anystream.models.api.SubtitleSearchResponse
import anystream.models.normalizeLanguage
import anystream.service.stream.StreamService
import anystream.service.stream.subtitle.toTrack
import anystream.service.subtitles.SubtitleProviderException
import anystream.service.subtitles.SubtitleService
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withAnyPermission

/** Finds subtitles for a video at an online provider and stores them. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class SubtitleRoutes(
    private val subtitles: SubtitleService,
    private val streamService: StreamService,
    private val mediaLinkDao: MediaLinkDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/subtitles/{mediaLinkId}") {
            authenticate {
                withAnyPermission(Permission.ManageCollection) {
                    get { getDownloads() }
                    get("/search") { search() }
                    post { download() }
                    delete("/{id}") { delete() }
                }
            }
        }
    }

    private suspend fun RoutingContext.getDownloads() {
        val video = findVideo() ?: return call.respond(NotFound)
        call.respond(subtitles.findDownloads(video.id, checkNotNull(currentUserId())))
    }

    private suspend fun RoutingContext.search() {
        val video = findVideo() ?: return call.respond(NotFound)
        val language = normalizeLanguage(call.parameters["language"]) ?: return call.respond(UnprocessableEntity)
        val response = try {
            SubtitleSearchResponse(subtitles.search(video, language))
        } catch (e: SubtitleProviderException) {
            SubtitleSearchResponse(problem = e.message)
        }
        call.respond(response)
    }

    private suspend fun RoutingContext.download() {
        val video = findVideo() ?: return call.respond(NotFound)
        val request = runCatching { call.receive<SubtitleDownloadRequest>() }.getOrNull()
        val language = normalizeLanguage(request?.subtitle?.language)
        if (request == null || language == null) return call.respond(UnprocessableEntity)
        val response = try {
            val track = subtitles.download(video.id, request.subtitle.copy(language = language)).toTrack()
            val session = request.token?.let { streamService.getSession(video.id, it, checkNotNull(currentUserId())) }
            SubtitleDownloadResponse(track = session?.withUrl(track) ?: track)
        } catch (e: SubtitleProviderException) {
            SubtitleDownloadResponse(problem = e.message)
        }
        call.respond(response)
    }

    private suspend fun RoutingContext.delete() {
        val video = findVideo() ?: return call.respond(NotFound)
        call.respond(if (subtitles.delete(video.id, call.parameters["id"].orEmpty())) OK else NotFound)
    }

    private suspend fun RoutingContext.findVideo(): MediaLink? =
        mediaLinkDao
            .findById(MediaLinkId(call.parameters["mediaLinkId"].orEmpty()), contentAccess(userAccessDao))
            ?.takeIf { it.descriptor == Descriptor.VIDEO }
}
