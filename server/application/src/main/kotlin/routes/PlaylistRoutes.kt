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

import anystream.data.CollectionQueries
import anystream.data.MetadataDbQueries
import anystream.db.PlaylistDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.CollectionId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.AddToPlaylistResponse
import anystream.models.api.MovePlaylistItemBody
import anystream.models.api.PlaylistBody
import anystream.service.PlaylistNotifier
import anystream.util.contentAccess
import anystream.util.respondTagged
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class PlaylistRoutes(
    private val playlistDao: PlaylistDao,
    private val queries: MetadataDbQueries,
    private val collectionQueries: CollectionQueries,
    private val userAccessDao: UserAccessDao,
    private val playlistNotifier: PlaylistNotifier,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/playlists") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { respondTagged(playlistDao.findAll(userId(), contentAccess(userAccessDao))) }
                    post { createPlaylist() }
                    route("/{playlistId}") {
                        get { getPlaylist() }
                        put { renamePlaylist() }
                        delete { change { playlistDao.delete(userId(), playlistId()) } }
                        route("/items/{metadataId}") {
                            put { addItem() }
                            delete { change { playlistDao.remove(userId(), playlistId(), metadataId()) } }
                            put("/position") { moveItem() }
                        }
                    }
                }
            }
        }
    }

    /** Players go through a collection like through a playlist, with its id. */
    private suspend fun RoutingContext.getPlaylist() {
        val access = contentAccess(userAccessDao)
        val playlist = queries.findPlaylist(userId(), playlistId(), access)
            ?: collectionQueries.findPlaylist(CollectionId(playlistId().value), userId(), access)
        respondOrNotFound(playlist)
    }

    private suspend fun RoutingContext.createPlaylist() {
        val name = receivePlaylistName() ?: return call.respond(UnprocessableEntity)
        val playlist = playlistDao.create(userId(), name)
        playlistNotifier.changed(playlist.id)
        call.respond(playlist)
    }

    private suspend fun RoutingContext.renamePlaylist() {
        val name = receivePlaylistName() ?: return call.respond(UnprocessableEntity)
        change { playlistDao.rename(userId(), playlistId(), name) }
    }

    private suspend fun RoutingContext.addItem() {
        val access = contentAccess(userAccessDao)
        val added = playlistNotifier.announce(playlistId()) { playlistDao.add(userId(), playlistId(), metadataId(), access) }
        respondOrNotFound(added?.let(::AddToPlaylistResponse))
    }

    private suspend fun RoutingContext.moveItem() {
        val body = runCatching { call.receive<MovePlaylistItemBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        change { playlistDao.move(userId(), playlistId(), metadataId(), body.before) }
    }

    private suspend inline fun <reified T : Any> RoutingContext.respondOrNotFound(response: T?) {
        if (response == null) call.respond(NotFound) else call.respond(response)
    }

    /** @param change returns false for what the user doesn't see or may not change. */
    private suspend fun RoutingContext.change(change: suspend () -> Boolean) =
        call.respond(if (playlistNotifier.announce(playlistId(), change)) NoContent else NotFound)

    private fun RoutingContext.userId(): UserId = checkNotNull(currentUserId())

    private fun RoutingContext.playlistId() = UserListId(call.parameters["playlistId"]!!)

    private fun RoutingContext.metadataId() = MetadataId(call.parameters["metadataId"]!!)
}

/** Null when it can't be used. */
internal suspend fun RoutingContext.receivePlaylistName(): String? =
    runCatching { call.receive<PlaylistBody>() }
        .getOrNull()
        ?.name
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it.length <= PlaylistBody.MAX_NAME_LENGTH }
