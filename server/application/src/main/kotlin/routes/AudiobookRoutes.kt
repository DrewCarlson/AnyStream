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
package anystream.routes

import anystream.db.AudiobookDao
import anystream.db.PodcastDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.AudiobookStateBody
import anystream.models.api.AudiobooksResponse
import anystream.models.api.MAX_AUDIOBOOK_SPEED
import anystream.models.api.MIN_AUDIOBOOK_SPEED
import anystream.service.podcast.Podcasts
import anystream.service.stream.WatchedStateService
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class AudiobookRoutes(
    private val audiobookDao: AudiobookDao,
    private val userAccessDao: UserAccessDao,
    private val podcasts: Podcasts,
    private val podcastDao: PodcastDao,
    private val watchedStateService: WatchedStateService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/audiobooks") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get("/library/{libraryId}") { getBooks() }
                    get("/{bookId}") { getBook() }
                    put("/{bookId}/state") { updateState() }
                }
            }
        }
    }

    suspend fun RoutingContext.getBooks() {
        val libraryId = LibraryId(call.parameters["libraryId"]!!)
        val access = contentAccess(userAccessDao)
        if (!access.allowsLibrary(libraryId)) return call.respond(NotFound)
        call.respond(AudiobooksResponse(audiobookDao.findAll(libraryId, access, checkNotNull(currentUserId())), hasFilters = true))
    }

    suspend fun RoutingContext.getBook() {
        val bookId = MetadataId(call.parameters["bookId"]!!)
        val access = contentAccess(userAccessDao)
        val userId = checkNotNull(currentUserId())
        call.respond(audiobookDao.find(bookId, access, userId) ?: podcasts.findAsBook(userId, bookId, access) ?: NotFound)
    }

    suspend fun RoutingContext.updateState() {
        val body = runCatching { call.receive<AudiobookStateBody>() }
            .getOrNull()
            ?.takeIf { body -> body.speed?.let { it in MIN_AUDIOBOOK_SPEED..MAX_AUDIOBOOK_SPEED } != false }
            ?: return call.respond(UnprocessableEntity)
        val bookId = MetadataId(call.parameters["bookId"]!!)
        val userId = checkNotNull(currentUserId())
        val access = contentAccess(userAccessDao)
        if (audiobookDao.findByIds(listOf(bookId), access, userId).isEmpty()) {
            podcastDao.findAsBook(userId, bookId, access) ?: return call.respond(NotFound)
            body.speed?.let { podcastDao.saveSpeed(userId, bookId, it) }
            body.isFinished?.let { podcastDao.setPlayed(userId, bookId, it) }
            return call.respond(checkNotNull(podcastDao.findAsBook(userId, bookId, access)))
        }
        body.speed?.let { audiobookDao.saveSpeed(userId, bookId, it) }
        body.isFinished?.let { watchedStateService.setWatched(userId, bookId, access, it) }
        call.respond(checkNotNull(audiobookDao.find(bookId, access, userId)))
    }
}
