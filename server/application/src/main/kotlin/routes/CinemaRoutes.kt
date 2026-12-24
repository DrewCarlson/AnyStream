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

import anystream.db.CinemaDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.CinemaMode
import anystream.models.api.CinemaProgram
import anystream.models.api.CinemaVideo
import anystream.service.stream.PreRollVideos
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

private const val MAX_TRAILERS = 3

/** What plays before a movie, for users who have turned it on. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class CinemaRoutes(
    private val cinemaDao: CinemaDao,
    private val mediaLinkDao: MediaLinkDao,
    private val metadataDao: MetadataDao,
    private val playbackStatesDao: PlaybackStatesDao,
    private val userAccessDao: UserAccessDao,
    private val preRollVideos: PreRollVideos,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/cinema") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { call.respond(CinemaMode(cinemaDao.isOn(userId()))) }
                    put { updateMode() }
                    get("/program/{mediaLinkId}") { getProgram() }
                }
            }
        }
    }

    private suspend fun RoutingContext.updateMode() {
        val mode = runCatching { call.receive<CinemaMode>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        cinemaDao.setOn(userId(), mode.isOn)
        call.respond(mode)
    }

    private suspend fun RoutingContext.getProgram() {
        val videos = findVideos(
            userId = userId(),
            access = contentAccess(userAccessDao),
            mediaLinkId = MediaLinkId(call.parameters["mediaLinkId"]!!),
            startsOver = call.parameters["startsOver"] == "true",
        )
        call.respond(CinemaProgram(videos))
    }

    /** Nothing for episodes and extras, and when the movie continues somewhere. */
    private suspend fun findVideos(
        userId: UserId,
        access: ContentAccess,
        mediaLinkId: MediaLinkId,
        startsOver: Boolean,
    ): List<CinemaVideo> {
        if (!cinemaDao.isOn(userId)) return emptyList()
        val movie = mediaLinkDao
            .findById(mediaLinkId, access)
            ?.metadataId
            ?.let { metadataDao.findByIdAndType(it, MediaType.MOVIE) }
            ?: return emptyList()
        if (!startsOver && playbackStatesDao.findByUserIdAndMetadataId(userId, movie.id, access) != null) return emptyList()
        val trailers = cinemaDao.findTrailers(userId, before = movie.id, movie.minAge, access, MAX_TRAILERS)
        return trailers + listOfNotNull(preRollVideos.findRandom()?.let { CinemaVideo(it) })
    }

    private fun RoutingContext.userId(): UserId = checkNotNull(currentUserId())
}
