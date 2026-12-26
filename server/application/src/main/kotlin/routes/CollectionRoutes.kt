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
import anystream.data.UserSession
import anystream.db.CollectionDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.library.LibraryReader
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.LibraryId
import anystream.models.MediaCollection
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.CollectionBody
import anystream.models.api.MoveCollectionItemBody
import anystream.util.contentAccess
import anystream.util.respondTagged
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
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
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class CollectionRoutes(
    private val collectionDao: CollectionDao,
    private val collectionQueries: CollectionQueries,
    private val libraryReader: LibraryReader,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/collections") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { getCollections() }
                    get("/{collectionId}") { getCollection() }
                }
                withAnyPermission(Permission.ManageCollection) {
                    post { createCollection() }
                    route("/{collectionId}") {
                        put { changeCollection() }
                        delete { respondDone(collectionDao.delete(collectionId())) }
                        route("/items/{metadataId}") {
                            put { respondDone(collectionDao.add(collectionId(), metadataId())) }
                            delete { respondDone(collectionDao.remove(collectionId(), metadataId())) }
                            put("/position") { moveItem() }
                        }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.getCollections() {
        val type = call.parameters["type"]
        respondTagged(
            collectionQueries.findAll(
                userId = userId(),
                access = contentAccess(userAccessDao),
                canEdit = canEdit(),
                libraryId = call.parameters["libraryId"]?.let(::LibraryId),
                type = CollectionType.entries.firstOrNull { it.name.equals(type, ignoreCase = true) },
            ),
        )
    }

    private suspend fun RoutingContext.getCollection() {
        val response = collectionQueries.find(
            id = collectionId(),
            userId = userId(),
            access = contentAccess(userAccessDao),
            canEdit = canEdit(),
            offset = call.parameters["offset"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            limit = call.parameters["limit"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
        )
        if (response == null) call.respond(NotFound) else call.respond(response)
    }

    private suspend fun RoutingContext.createCollection() {
        val body = receiveCollection() ?: return call.respond(UnprocessableEntity)
        val filter = body.filter
        if (filter != null) {
            val library = libraryReader.getLibrary(filter.libraryId) ?: return call.respond(NotFound)
            if (library.mediaKind != MediaKind.MOVIE && library.mediaKind != MediaKind.TV) return call.respond(UnprocessableEntity)
        }
        val id = collectionDao.create(body.name, body.description, filter)
        val type = if (filter == null) CollectionType.CUSTOM else CollectionType.SMART
        call.respond(MediaCollection(id, body.name, type, body.description, size = 0.takeIf { filter == null }))
    }

    private suspend fun RoutingContext.changeCollection() {
        val body = receiveCollection() ?: return call.respond(UnprocessableEntity)
        respondDone(collectionDao.change(collectionId(), body.name, body.description))
    }

    private suspend fun RoutingContext.moveItem() {
        val body = runCatching { call.receive<MoveCollectionItemBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        respondDone(collectionDao.move(collectionId(), metadataId(), body.before))
    }

    /** Null when it can't be used. */
    private suspend fun RoutingContext.receiveCollection(): CollectionBody? {
        val body = runCatching { call.receive<CollectionBody>() }.getOrNull() ?: return null
        val name = body.name.trim()
        val description = body.description?.trim()?.ifEmpty { null }
        val isValid = name.isNotEmpty() &&
            name.length <= MediaCollection.MAX_NAME_LENGTH &&
            description.orEmpty().length <= MediaCollection.MAX_DESCRIPTION_LENGTH
        return body.copy(name = name, description = description).takeIf { isValid }
    }

    private suspend fun RoutingContext.respondDone(isKnown: Boolean) = call.respond(if (isKnown) NoContent else NotFound)

    private fun RoutingContext.canEdit(): Boolean =
        Permission.check(Permission.ManageCollection, checkNotNull(call.principal<UserSession>()).permissions)

    private fun RoutingContext.userId(): UserId = checkNotNull(currentUserId())

    private fun RoutingContext.collectionId() = CollectionId(call.parameters["collectionId"]!!)

    private fun RoutingContext.metadataId() = MetadataId(call.parameters["metadataId"]!!)
}
