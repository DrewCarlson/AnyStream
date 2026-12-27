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
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.PlaybackSessionId
import anystream.models.api.MAX_SESSION_MESSAGE
import anystream.models.api.SessionCommand
import anystream.service.stream.NowPlaying
import anystream.service.stream.NowPlaying.CommandResult
import anystream.service.stream.StreamService
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withPermission
import org.slf4j.LoggerFactory

/** What is played now by all users. The sessions are also sent by [NotificationsRoute]. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class PlaybackSessionRoutes(
    private val nowPlaying: NowPlaying,
    private val streamService: StreamService,
    private val userDao: UserDao,
) : RoutingController {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ConfigureSystem) {
                route("/admin/playback-sessions") {
                    get { call.respond(nowPlaying.find()) }
                    get("/{id}/graph") { getGraph() }
                    post("/{id}/command") { sendCommand() }
                }
            }
        }
    }

    private suspend fun RoutingContext.getGraph() {
        val session = streamService.findSession(sessionId())
        call.respond(session?.activity?.toGraph() ?: return call.respond(NotFound))
    }

    private suspend fun RoutingContext.sendCommand() {
        val command = runCatching { call.receive<SessionCommand>() }.getOrNull()
        val text = (command as? SessionCommand.Message)?.text
        if (command == null || (text != null && !text.isSessionMessage)) return call.respond(UnprocessableEntity)
        when (nowPlaying.send(sessionId(), command)) {
            CommandResult.NOT_FOUND -> return call.respond(NotFound)
            CommandResult.NOT_CONNECTED -> return call.respond(Conflict)
            CommandResult.DONE -> call.respond(OK)
        }
        val administrator = checkNotNull(call.principal<UserSession>()).userId.let { userDao.fetchUser(it)?.username ?: it.value }
        logger.info("{} sent '{}' to stream {}", administrator, command.name, sessionId())
    }

    private val SessionCommand.name: String
        get() = when (this) {
            SessionCommand.Pause -> "pause"

            SessionCommand.Resume -> "resume"

            // Nobody else has to read it.
            is SessionCommand.Message -> "message"
        }

    private fun RoutingContext.sessionId() = PlaybackSessionId(call.parameters.getOrFail("id"))
}

internal val String.isSessionMessage: Boolean get() = isNotBlank() && length <= MAX_SESSION_MESSAGE
