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

import anystream.db.PodcastDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.ImportPodcastsResponse
import anystream.models.api.PodcastsResponse
import anystream.models.api.SubscribeToPodcastBody
import anystream.service.podcast.OpmlFeed
import anystream.service.podcast.PodcastPlayback
import anystream.service.podcast.Podcasts
import anystream.service.podcast.readOpml
import anystream.service.podcast.writeOpml
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.PayloadTooLarge
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import org.drewcarlson.ktor.permissions.withAnyPermission

private const val MAX_NEXT_EPISODES = 30
private const val MAX_OPML_BYTES = 2L * 1024 * 1024

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class PodcastRoutes(
    private val podcasts: Podcasts,
    private val podcastDao: PodcastDao,
    private val playback: PodcastPlayback,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/podcasts") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { getPodcasts() }
                    post { subscribe() }
                    get("/opml") { exportFeeds() }
                    post("/opml") { importFeeds() }
                    get("/{podcastId}") { getPodcast() }
                    delete("/{podcastId}") { unsubscribe() }
                }
            }
            // Players can't log in, the address has a secret of their session.
            get("/episodes/{episodeId}/{name}") { getAudio() }
        }
    }

    suspend fun RoutingContext.getPodcasts() {
        val access = access()
        val nextEpisodes = podcastDao.findNextEpisodes(userId(), access, MAX_NEXT_EPISODES)
        call.respond(PodcastsResponse(podcastDao.findAll(userId(), access), nextEpisodes))
    }

    suspend fun RoutingContext.getPodcast() {
        call.respond(podcastDao.find(userId(), podcastId(), access()) ?: NotFound)
    }

    suspend fun RoutingContext.subscribe() {
        val body = runCatching { call.receive<SubscribeToPodcastBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        call.respond(podcasts.subscribe(userId(), access(), body.url))
    }

    suspend fun RoutingContext.unsubscribe() {
        call.respond(if (podcasts.unsubscribe(userId(), podcastId())) NoContent else NotFound)
    }

    suspend fun RoutingContext.exportFeeds() {
        val feeds = podcastDao.findFeeds(userId(), access()).map { (url, title) -> OpmlFeed(url, title) }
        call.respondText(writeOpml(feeds), ContentType.Text.Xml)
    }

    suspend fun RoutingContext.importFeeds() {
        val bytes = call.receiveChannel().readRemaining(MAX_OPML_BYTES + 1).readByteArray()
        if (bytes.size > MAX_OPML_BYTES) return call.respond(PayloadTooLarge)
        val feeds = readOpml(bytes) ?: return call.respond(UnprocessableEntity)
        call.respond(ImportPodcastsResponse(podcasts.import(userId(), access(), feeds)))
    }

    suspend fun RoutingContext.getAudio() {
        val token = call.parameters["token"] ?: return call.respond(NotFound)
        val episodeId = MetadataId(call.parameters["episodeId"]!!)
        with(playback) { respondAudio(episodeId, token) }
    }

    private fun RoutingContext.userId(): UserId = checkNotNull(currentUserId())

    private fun RoutingContext.podcastId() = MetadataId(call.parameters["podcastId"]!!)

    private suspend fun RoutingContext.access(): ContentAccess = contentAccess(userAccessDao)
}
