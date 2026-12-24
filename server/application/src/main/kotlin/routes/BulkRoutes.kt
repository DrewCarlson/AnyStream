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

import anystream.commands.CommandAcceptance
import anystream.data.UserSession
import anystream.db.CollectionDao
import anystream.db.MetadataDao
import anystream.db.PlaylistDao
import anystream.db.UserAccessDao
import anystream.db.WatchlistDao
import anystream.di.ServerScope
import anystream.library.LibraryCoordinator
import anystream.models.CollectionId
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.Permission
import anystream.models.RefreshDepth
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.BulkAction
import anystream.models.api.BulkActionBody
import anystream.models.api.BulkActionResponse
import anystream.service.PlaylistNotifier
import anystream.service.stream.WatchedStateService
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.slf4j.LoggerFactory

/** Does for several titles what the other routes do for one. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class BulkRoutes(
    private val watchedStateService: WatchedStateService,
    private val watchlistDao: WatchlistDao,
    private val playlistDao: PlaylistDao,
    private val collectionDao: CollectionDao,
    private val metadataDao: MetadataDao,
    private val coordinator: LibraryCoordinator,
    private val userAccessDao: UserAccessDao,
    private val playlistNotifier: PlaylistNotifier,
) : RoutingController {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection, Permission.ManageCollection) {
                post("/media/bulk") { changeTitles() }
            }
        }
    }

    private suspend fun RoutingContext.changeTitles() {
        val body = runCatching { call.receive<BulkActionBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val ids = body.ids.distinct()
        if (ids.isEmpty() || ids.size > BulkActionBody.MAX_TITLES) return call.respond(UnprocessableEntity)
        val session = checkNotNull(call.principal<UserSession>())
        if (!Permission.check(body.action.permission, session.permissions)) return call.respond(Forbidden)
        val access = contentAccess(userAccessDao)
        if (!hasTarget(body, session.userId, access)) return call.respond(NotFound)

        val notFound = mutableListOf<MetadataId>()
        val failed = mutableListOf<MetadataId>()
        ids.forEach { id ->
            try {
                if (!change(body, id, session.userId, access)) notFound += id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logger.warn("{} failed for {}", body.action, id, e)
                failed += id
            }
        }
        if (body.action == BulkAction.ADD_TO_PLAYLIST) playlistNotifier.changed(UserListId(body.target.orEmpty()))
        call.respond(BulkActionResponse(ids.size - notFound.size - failed.size, notFound, failed))
    }

    private suspend fun hasTarget(
        body: BulkActionBody,
        userId: UserId,
        access: ContentAccess,
    ): Boolean =
        when (body.action) {
            BulkAction.ADD_TO_PLAYLIST -> playlistDao.find(userId, UserListId(body.target.orEmpty()), access)?.canEdit == true

            BulkAction.ADD_TO_COLLECTION -> collectionDao.isCustom(CollectionId(body.target.orEmpty()))

            BulkAction.WATCHED,
            BulkAction.UNWATCHED,
            BulkAction.ADD_TO_WATCHLIST,
            BulkAction.REMOVE_FROM_WATCHLIST,
            BulkAction.REFRESH_METADATA,
            -> true
        }

    /** @return false for titles that the user can't see, or that the action doesn't fit to. */
    private suspend fun change(
        body: BulkActionBody,
        id: MetadataId,
        userId: UserId,
        access: ContentAccess,
    ): Boolean =
        when (body.action) {
            BulkAction.WATCHED -> watchedStateService.setWatched(userId, id, access, isWatched = true)

            BulkAction.UNWATCHED -> watchedStateService.setWatched(userId, id, access, isWatched = false)

            BulkAction.ADD_TO_WATCHLIST -> watchlistDao.add(userId, id, access)

            BulkAction.REMOVE_FROM_WATCHLIST -> watchlistDao.remove(userId, id, access)

            BulkAction.ADD_TO_PLAYLIST -> playlistDao.add(userId, UserListId(body.target.orEmpty()), id, access) != null

            // Those who are allowed to do this see everything.
            BulkAction.ADD_TO_COLLECTION -> collectionDao.add(CollectionId(body.target.orEmpty()), id)

            BulkAction.REFRESH_METADATA -> refresh(id, userId, access)
        }

    private suspend fun refresh(
        id: MetadataId,
        userId: UserId,
        access: ContentAccess,
    ): Boolean {
        val target = metadataDao.findType(id, access)?.toRefreshTarget(id) ?: return false
        val depth = when (target) {
            is MetadataTarget.Show, is MetadataTarget.Season -> RefreshDepth.SELF_AND_DESCENDANTS
            is MetadataTarget.Movie, is MetadataTarget.Episode, is MetadataTarget.Book -> RefreshDepth.SELF_ONLY
        }
        val acceptance = coordinator.refreshMetadata(target, depth, userId)
        check(acceptance !is CommandAcceptance.Rejected) { "Not accepted: $acceptance" }
        return true
    }
}
