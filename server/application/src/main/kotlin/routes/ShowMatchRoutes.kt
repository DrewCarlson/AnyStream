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

import anystream.commands.WorkerOutcome
import anystream.db.MetadataDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.library.ShowMatcher
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RemoteId
import anystream.models.api.ChooseShowMatchBody
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ShowMatchProgress
import anystream.models.api.ShowMatchesResponse
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.withPermission

private const val MAX_NAME_LENGTH = 300
private const val MAX_CANDIDATES = 20
private const val MAX_OVERVIEW_LENGTH = 500

/** Lets users say which show the files of a show belong to, when it was mistaken for another one. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ShowMatchRoutes(
    private val metadataDao: MetadataDao,
    private val userAccessDao: UserAccessDao,
    private val metadata: CoreMetadataService,
    private val showMatcher: ShowMatcher,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageCollection) {
                route("/media/{metadataId}/show-matches") {
                    get { findMatches() }
                    put { chooseMatch() }
                    get("/progress") { findShow()?.let { call.respond(ShowMatchProgress(showMatcher.isMatching(it.id))) } }
                }
            }
        }
    }

    private suspend fun RoutingContext.findMatches() {
        val show = findShow() ?: return
        val title = call.parameters["title"]
            ?.trim()
            .orEmpty()
            .take(MAX_NAME_LENGTH)
        if (title.isEmpty()) return call.respond(UnprocessableEntity)
        when (val result = metadata.search(ProviderQuery(MediaKind.TV, text = title))) {
            is WorkerOutcome.Success -> call.respond(ShowMatchesResponse(result.value.toCandidates(), show.remoteId))
            is WorkerOutcome.Failure -> respondProviderFailure(result)
        }
    }

    private suspend fun RoutingContext.chooseMatch() {
        val show = findShow() ?: return
        // A season or episode would get the files of all of them.
        val remoteId = runCatching { call.receive<ChooseShowMatchBody>() }
            .getOrNull()
            ?.let { RemoteId.parse(it.remoteId) }
            ?.takeIf { it.kind == MediaKind.TV && it.extras == null }
            ?: return call.respond(UnprocessableEntity)
        // A part of the files would leave the episodes in two shows.
        call.respond(withContext(NonCancellable) { showMatcher.match(show, remoteId, currentUserId()) })
    }

    /** Null when it was answered that there is no such show. */
    private suspend fun RoutingContext.findShow(): Metadata? {
        val show = metadataDao
            .find(MetadataId(call.parameters["metadataId"]!!), contentAccess(userAccessDao))
            ?.takeIf { it.mediaType == MediaType.TV_SHOW }
        if (show == null) call.respond(NotFound)
        return show
    }
}

internal fun List<ProviderMatch>.toCandidates(): List<ItemMatchCandidate> =
    take(MAX_CANDIDATES).map { match ->
        ItemMatchCandidate(
            remoteId = match.remoteId.canonical,
            title = match.title,
            year = match.year,
            overview = match.overview?.take(MAX_OVERVIEW_LENGTH),
            posterUrl = match.images.firstOrNull { it.imageType == ImageType.POSTER }?.remoteUrl,
            mediaKind = match.mediaKind,
        )
    }
