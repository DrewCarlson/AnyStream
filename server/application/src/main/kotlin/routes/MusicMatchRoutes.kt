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
import anystream.db.MusicDao
import anystream.db.MusicDetailsDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.ChooseMusicMatchBody
import anystream.models.api.MusicMatchesResponse
import anystream.models.api.Notification
import anystream.music.MatchResult
import anystream.music.MusicDetailsUpdater
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Accepted
import io.ktor.http.HttpStatusCode.Companion.BadGateway
import io.ktor.http.HttpStatusCode.Companion.NoContent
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.withPermission
import org.slf4j.LoggerFactory

private const val MAX_NAME_LENGTH = 300
private val MUSICBRAINZ_ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

/** Lets users say which album or artist it is, when it wasn't found or another one was. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MusicMatchRoutes(
    private val musicDao: MusicDao,
    private val mediaLinkDao: MediaLinkDao,
    private val userAccessDao: UserAccessDao,
    private val musicDetailsDao: MusicDetailsDao,
    private val musicDetails: MusicDetailsUpdater,
    private val notificationBus: NotificationBus,
) : RoutingController {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageCollection) {
                route("/media/{metadataId}/music-matches") {
                    get { findMatches() }
                    put { chooseMatch() }
                }
            }
        }
    }

    private suspend fun RoutingContext.findMatches() {
        val title = findTitle() ?: return
        val name = parameter("title")
        if (name.isEmpty()) return call.respond(UnprocessableEntity)
        val matches = online { musicDetails.findMatches(title.mediaType, name, parameter("artist")) } ?: return call.respond(BadGateway)
        call.respond(MusicMatchesResponse(matches, musicDetailsDao.find(title.id)?.foundId))
    }

    private fun RoutingContext.parameter(name: String): String =
        call.parameters[name]
            ?.trim()
            .orEmpty()
            .take(MAX_NAME_LENGTH)

    private suspend fun RoutingContext.chooseMatch() {
        val title = findTitle() ?: return
        val body = runCatching { call.receive<ChooseMusicMatchBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val id = body.id
        if (id != null && !MUSICBRAINZ_ID.matches(id)) return call.respond(UnprocessableEntity)
        // A part of it would leave the text of one album with the cover of another one.
        val result = withContext(NonCancellable) {
            online { musicDetails.choose(title, id) }.also { if (it != null && it != MatchResult.GONE) publishChange(title) }
        } ?: return call.respond(BadGateway)
        val status = when (result) {
            MatchResult.DONE -> NoContent
            MatchResult.LATER -> Accepted
            MatchResult.GONE -> NotFound
        }
        call.respond(status)
    }

    /** Null when nobody answered. */
    private suspend fun <T : Any> online(question: suspend () -> T): T? =
        try {
            question()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Looking up music failed", e)
            null
        }

    private suspend fun publishChange(title: Metadata) {
        val libraryId = if (title.mediaType == MediaType.MUSIC_ARTIST) {
            musicDao.findArtist(title.id, ContentAccess.All)?.libraryId
        } else {
            mediaLinkDao.findLibraryId(title.id, ContentAccess.All)
        }
        libraryId?.let { notificationBus.emit(Notification.MediaChanged(it)) }
        notificationBus.emit(Notification.MediaImageChanged(title.id, ImageType.POSTER, System.currentTimeMillis()))
    }

    /** Null when it was answered that there is no such album or artist. */
    private suspend fun RoutingContext.findTitle(): Metadata? {
        val title = musicDao
            .findTitle(MetadataId(call.parameters["metadataId"]!!), contentAccess(userAccessDao))
            ?.takeIf { it.mediaType == MediaType.MUSIC_ALBUM || it.mediaType == MediaType.MUSIC_ARTIST }
        if (title == null) call.respond(NotFound)
        return title
    }
}
