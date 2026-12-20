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
import anystream.jobs.PreviewStore
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.api.Scene
import anystream.models.api.chapterName
import anystream.service.stream.ChapterProvider
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

/** The chapters of a video with pictures from its previews, none without them. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class SceneRoutes(
    private val chapterProvider: ChapterProvider,
    private val previewStore: PreviewStore,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/medialink/{mediaLinkId}/scenes") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { getScenes() }
                }
            }
        }
    }

    private suspend fun RoutingContext.getScenes() {
        val session = checkNotNull(call.principal<UserSession>())
        val mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!)
        val chapters = chapterProvider.findChapters(mediaLinkId, session.userId, session.permissions) { version ->
            previewStore.hasPreviews(mediaLinkId, version)
        } ?: return call.respond(NotFound)
        val scenes = chapters.mapIndexed { index, chapter ->
            Scene(
                title = chapterName(chapter.title, index),
                start = chapter.start,
                pictureUrl = "/api/image/previews/$mediaLinkId/${chapter.start.inWholeMilliseconds}.jpg",
            )
        }
        call.respond(scenes)
    }
}
