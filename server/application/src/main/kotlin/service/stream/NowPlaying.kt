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
package anystream.service.stream

import anystream.di.ServerScope
import anystream.jobs.PreviewStore
import anystream.models.PlaybackSession
import anystream.models.PlaybackSessionId
import anystream.models.api.PlaybackSessions
import anystream.models.api.SessionCommand
import anystream.models.toPublic
import anystream.service.devices.DeviceHub
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.io.path.exists

/** What is played, together with where to find pictures of it. */
suspend fun StreamService.getPlaybackSessions(previewStore: PreviewStore): PlaybackSessions =
    getPlaybackSessions().map { sessions ->
        withContext(Dispatchers.IO) {
            sessions.map { session ->
                val file = session.state.mediaLinkId
                if (previewStore.file(file).exists()) session.copy(previewsUrl = "/api/image/previews/$file") else session
            }
        }
    }

private suspend fun PlaybackSessions.map(change: suspend (List<PlaybackSession>) -> List<PlaybackSession>) =
    PlaybackSessions(change(sessions), users, mediaLookups)

/** What administrators see of all streams, and how they control them. */
@SingleIn(ServerScope::class)
@Inject
class NowPlaying(
    private val streamService: StreamService,
    private val previewStore: PreviewStore,
    private val deviceHub: DeviceHub,
    private val queries: StreamServiceQueries,
) {
    enum class CommandResult {
        DONE,

        /** The stream has ended. */
        NOT_FOUND,

        /** Its device isn't connected, or belongs to an app that can't do it. */
        NOT_CONNECTED,
    }

    suspend fun find(): PlaybackSessions {
        val playing = streamService.getPlaybackSessions(previewStore)
        val tokens = playing.sessions
            .mapNotNull { session ->
                streamService.findSession(session.id)?.let { session.id to it.token }
            }.toMap()
        val players = deviceHub.findPlayers(tokens.values.toSet())
        val sessions = playing.sessions.map { session ->
            val player = players[tokens[session.id]] ?: return@map session
            session.copy(isBuffering = player.isBuffering, group = player.group, canControl = true)
        }
        // Somebody in the group can have the video still closed.
        val missing = sessions.flatMap { it.group }.toSet() - playing.users.keys
        val others = if (missing.isEmpty()) emptyList() else queries.fetchUsersByIds(missing.toList()).map { it.toPublic() }
        return PlaybackSessions(sessions, playing.users + others.associateBy { it.id }, playing.mediaLookups)
    }

    suspend fun send(
        id: PlaybackSessionId,
        command: SessionCommand,
    ): CommandResult {
        val session = streamService.findSession(id) ?: return CommandResult.NOT_FOUND
        return if (deviceHub.control(session.token, command)) CommandResult.DONE else CommandResult.NOT_CONNECTED
    }
}
