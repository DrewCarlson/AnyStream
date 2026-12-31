/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.data.*
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.media.analyzer.MediaFileAnalyzer
import anystream.models.Descriptor
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RemoteId
import anystream.models.UserId
import anystream.models.api.*
import anystream.service.acquisition.TitleAcquisitions
import anystream.service.requests.AwaitedEpisodes
import anystream.service.stream.WatchedStateService
import anystream.util.contentAccess
import anystream.util.isRemoteId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.server.auth.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withAnyPermission
import kotlin.random.Random

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MediaRoutes(
    private val queries: MetadataDbQueries,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val analyzer: MediaFileAnalyzer,
    private val watchedStateService: WatchedStateService,
    private val userAccessDao: UserAccessDao,
    private val titleAcquisitions: TitleAcquisitions,
    private val awaitedEpisodes: AwaitedEpisodes,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/media") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    route("/{metadataId}") {
                        get { getMedia() }
                        put("/watched") { setWatched(isWatched = true) }
                        delete("/watched") { setWatched(isWatched = false) }
                        put("/previous/watched") {
                            respondDone(watchedStateService.setPreviousWatched(userId(), metadataId(), contentAccess(userAccessDao)))
                        }
                        delete("/progress") { removeFromWatching() }
                        put("/progress") {
                            respondDone(watchedStateService.restoreToWatching(userId(), metadataId(), contentAccess(userAccessDao)))
                        }
                        get("/shuffle") { getShuffledEpisodes() }
                        get("/files") { getFiles() }
                    }
                }
            }
        }
    }

    suspend fun RoutingContext.getMedia() {
        val session = checkNotNull(call.principal<UserSession>())
        val metadataId = call.parameters["metadataId"]
            ?.let(::MetadataId)
            ?: return call.respond(NotFound)
        val includeLinks = call.parameters["includeLinks"]?.toBoolean() ?: true
        val includePlaybackState =
            call.parameters["includePlaybackStates"]?.toBoolean() ?: true
        val playbackStateUserId = if (includePlaybackState) session.userId else null

        val effectiveId = if (metadataId.isRemoteId) {
            val remoteId = RemoteId.parse(metadataId.value)
                ?: return call.respond(NotFound)
            // Never imported here, limited users and read only keys must not add titles.
            metadataDao.findByRemoteId(remoteId.canonical)?.id
                ?: return call.respond(NotFound)
        } else {
            metadataId
        }

        val access = contentAccess(userAccessDao)
        val response = queries.findMediaById(
            metadataId = effectiveId,
            access = access,
            includeLinks = includeLinks,
            includePlaybackStateForUser = playbackStateUserId,
        )
        if (response == null) {
            call.respond(NotFound)
        } else {
            val canManage = Permission.check(Permission.ManageTorrents, session.permissions)
            val showId = (response as? TvShowResponse)?.tvShow?.id
            val awaited = if (showId == null || playbackStateUserId == null) {
                null
            } else {
                awaitedEpisodes.find(showId, playbackStateUserId, access, canManage)
            }
            call.respond(titleAcquisitions.addTo(response, access, canManage, awaited))
        }
    }

    /** The first one is a random episode, the others are played after it. */
    private suspend fun RoutingContext.getShuffledEpisodes() {
        val seed = call.request.queryParameters["seed"]?.toIntOrNull() ?: Random.nextInt()
        val episodes = queries.findShuffledEpisodes(metadataId(), seed, contentAccess(userAccessDao), userId())
        if (episodes == null) call.respond(NotFound) else call.respond(episodes)
    }

    /** Of a title and its parts, like the tracks of an album. */
    private suspend fun RoutingContext.getFiles() {
        val access = contentAccess(userAccessDao)
        val title = metadataDao.find(metadataId(), access) ?: return call.respond(NotFound)
        val files = mediaLinkDao.findTitleFiles(title.id, access)
        val streams = mediaLinkDao.findStreamEncodings(files.map(MediaLink::id))
        // Only the details of videos are stored.
        val unread = files.filter { it.descriptor == Descriptor.AUDIO && streams[it.id].isNullOrEmpty() }
        call.respond(MediaFilesResponse(files, streams + analyzer.readAudioFiles(unread)))
    }

    suspend fun RoutingContext.setWatched(isWatched: Boolean) =
        respondDone(watchedStateService.setWatched(userId(), metadataId(), contentAccess(userAccessDao), isWatched))

    suspend fun RoutingContext.removeFromWatching() =
        respondDone(watchedStateService.removeFromWatching(userId(), metadataId(), contentAccess(userAccessDao)))

    private suspend fun RoutingContext.respondDone(isKnown: Boolean) = call.respond(if (isKnown) NoContent else NotFound)

    private fun RoutingContext.userId(): UserId = checkNotNull(currentUserId())

    private fun RoutingContext.metadataId() = MetadataId(call.parameters["metadataId"]!!)
}
