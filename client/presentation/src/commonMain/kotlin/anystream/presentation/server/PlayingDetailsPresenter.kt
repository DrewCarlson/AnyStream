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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.PlaybackSessionId
import anystream.models.api.Notification
import anystream.models.api.PlaybackSessions
import anystream.models.api.SessionCommand
import anystream.models.api.SessionGraph
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val GRAPH_INTERVAL = 5.seconds

/** Until the server tells that a player has paused, it can take one of its updates and the player's answer. */
private val LONGEST_ANSWER = 6.seconds

data class PlayingDetailsProps(
    val sessionId: PlaybackSessionId,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onBack: () -> Unit = {},
    /** Opens another stream of the same group. */
    val onPlayingClicked: (PlaybackSessionId) -> Unit = {},
    /** Lead to the limit for everyone outside the home network and to those of the users, null where they can't be changed. */
    val onRemoteLimitClicked: (() -> Unit)? = null,
    val onUserLimitClicked: (() -> Unit)? = null,
)

data class PlayingDetailsModel(
    /** As it was last when it [hasEnded], null until it is loaded. */
    val session: PlayingSession? = null,
    /** The streams of those who watch together with it. */
    val others: List<PlayingSession> = emptyList(),
    val hasEnded: Boolean = false,
    val hasFailed: Boolean = false,
    val bandwidth: PlayingGraph? = null,
    /** How fast it is transcoded, null when nothing has to be. */
    val speed: PlayingGraph? = null,
    val isBusy: Boolean = false,
    val feedback: ServerFeedback = ServerFeedback(),
    val onPause: () -> Unit = {},
    val onResume: () -> Unit = {},
    val onSendMessage: (String) -> Unit = {},
    /** With a message for the user, or null. */
    val onStop: (message: String?) -> Unit = {},
    /** Null when it isn't the bandwidth limit, or it can't be changed here. */
    val onChangeLimit: (() -> Unit)? = null,
    val onPlayingClicked: (PlaybackSessionId) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onBack: () -> Unit = {},
) : ScreenModel

/** What everyone plays right now, for those who configure the server. */
@Composable
fun nowPlaying(
    client: AnyStreamClient,
    onOpen: (PlaybackSessionId) -> Unit = {},
): PlayingModel = playing(client, remember(client) { ServerContent(client.admin::getPlaybackSessions) }, onOpen)

@Composable
internal fun playing(
    client: AnyStreamClient,
    content: ServerContent<PlaybackSessions>,
    onOpen: (PlaybackSessionId) -> Unit,
): PlayingModel {
    val scope = rememberCoroutineScope()
    KeepPlaying(client, content)
    val playing = content.value
    return PlayingModel(
        sessions = remember(playing) { playing?.toPlaying(client) },
        hasFailed = content.hasFailed,
        onOpen = onOpen,
        onRetry = { scope.launch { content.load() } },
    )
}

@Composable
private fun KeepPlaying(
    client: AnyStreamClient,
    content: ServerContent<PlaybackSessions>,
) = LaunchedEffect(content) {
    launch { content.load() }
    client.notifications.notifications.collect { notification ->
        when (notification) {
            is Notification.PlaybackSessionsUpdate -> content.replace(notification.sessions)

            // Only changes are sent, which is nothing for what is paused.
            is Notification.SessionReady -> launch { content.load() }

            else -> Unit
        }
    }
}

/** Everything about one stream, and what can be done with it. */
@SingleIn(AppScope::class)
@Inject
class PlayingDetailsPresenter(
    private val client: AnyStreamClient,
) : Presenter<PlayingDetailsProps, PlayingDetailsModel> {
    @Composable
    override fun model(props: PlayingDetailsProps): PlayingDetailsModel {
        val scope = rememberCoroutineScope()
        val actions = remember { ServerActions(scope) }
        val content = props.lastLoaded.rememberServerContent(client.admin::getPlaybackSessions)
        KeepPlaying(client, content)
        val loaded = content.value
        val sessions = remember(loaded) { loaded?.toPlaying(client) }

        // Another quality or track starts a new stream, which is still the same for whoever looks at it.
        var id by remember(props.sessionId) { mutableStateOf(props.sessionId) }
        val found = sessions?.run { find { it.id == id } ?: find { it.replaces == id } }
        var last by remember(props.sessionId) { mutableStateOf<PlayingSession?>(null) }
        LaunchedEffect(found) {
            if (found == null) return@LaunchedEffect
            id = found.id
            last = found
        }
        val hasEnded = sessions != null && found == null

        // The button changes at once, unless the player doesn't follow.
        var isPausing by remember(props.sessionId) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(isPausing, found?.isPaused) {
            if (isPausing == null) return@LaunchedEffect
            if (found?.isPaused != isPausing) delay(LONGEST_ANSWER)
            isPausing = null
        }
        val session = (found ?: last)?.let { session -> session.copy(isPaused = isPausing ?: session.isPaused) }
        val graph = rememberGraph(id, isActive = found != null)

        fun control(
            command: SessionCommand,
            failure: String,
            result: String? = null,
        ) = actions.run(failure) {
            client.admin.controlSession(id, command)
            if (command == SessionCommand.Pause) isPausing = true
            if (command == SessionCommand.Resume) isPausing = false
            result
        }

        return PlayingDetailsModel(
            session = session,
            others = if (sessions == null || found == null) emptyList() else sessions.togetherWith(found),
            hasEnded = hasEnded,
            hasFailed = content.hasFailed && sessions == null,
            bandwidth = remember(graph) { graph?.let(PlayingGraph::ofBandwidth) },
            speed = remember(graph) { graph?.let(PlayingGraph::ofSpeed) },
            isBusy = actions.isRunning,
            feedback = actions.feedback,
            onPause = { control(SessionCommand.Pause, "Couldn't pause playback. Try again.") },
            onResume = { control(SessionCommand.Resume, "Couldn't resume playback. Try again.") },
            onSendMessage = { text ->
                control(SessionCommand.Message(text.trim()), "Couldn't send the message. Try again.", result = "Message sent")
            },
            onStop = { message ->
                actions.run("Couldn't stop playback. Try again.") {
                    val isStopped = client.stream.stopStreamSession(id, message?.trim()?.ifEmpty { null })
                    content.load()
                    // It can also have ended by itself.
                    check(isStopped || content.value?.sessions?.none { it.id == id } == true)
                    null
                }
            },
            onChangeLimit = when {
                session?.isOverLimit != true -> null
                session.isRemote == true -> props.onRemoteLimitClicked
                else -> props.onUserLimitClicked
            },
            onPlayingClicked = props.onPlayingClicked,
            onRetry = { scope.launch { content.load() } },
            onBack = props.onBack,
        )
    }

    /** Null until it is loaded, and always for older servers. */
    @Composable
    private fun rememberGraph(
        id: PlaybackSessionId,
        isActive: Boolean,
    ): SessionGraph? {
        var graph by remember { mutableStateOf<SessionGraph?>(null) }
        LaunchedEffect(id, isActive) {
            while (isActive) {
                try {
                    graph = client.admin.getSessionGraph(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e.isUnknownRequest) return@LaunchedEffect
                }
                delay(GRAPH_INTERVAL)
            }
        }
        return graph
    }
}
