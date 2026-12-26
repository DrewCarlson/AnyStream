/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CommandAction
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.client.util.attentionText
import anystream.client.util.commandFeedback
import anystream.client.util.summary
import anystream.models.InviteCode
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.Permission
import anystream.models.api.ActivityKind
import anystream.models.api.LibraryFoldersView
import anystream.models.api.ManagedUser
import anystream.models.api.Notification
import anystream.models.api.OperationKindView
import anystream.models.api.OperationSummaryView
import anystream.models.api.PlaybackSessions
import anystream.models.api.ProblemAnswerBody
import anystream.models.api.ProblemReport
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.routing.ServerPage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

private const val RECENT_SCANS = 10
private val PROGRESS_INTERVAL = 3.seconds

data class ServerScreenProps(
    /** Null for the overview, which leads to them. */
    val page: ServerPage? = null,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onPageClicked: (ServerPage) -> Unit = {},
)

@SingleIn(AppScope::class)
@Inject
class ServerScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<ServerScreenProps, ServerScreenModel> {
    @Composable
    override fun model(props: ServerScreenProps): ServerScreenModel {
        val scope = rememberCoroutineScope()
        val actions = remember { ServerActions(scope) }
        return when (props.page) {
            null -> overview(props, actions)
            ServerPage.ACTIVITY -> activity(client, props.lastLoaded, actions)
            ServerPage.CONVERSION -> conversion(props.lastLoaded, actions)
            ServerPage.LIBRARIES -> libraries(props.lastLoaded, actions)
            ServerPage.STORAGE -> storage(client, props.lastLoaded, actions)
            ServerPage.PROBLEMS -> problems(props.lastLoaded, actions)
            ServerPage.TASKS -> tasks(props.lastLoaded, actions)
            ServerPage.USERS -> users(props.lastLoaded, actions)
            ServerPage.SETTINGS -> settings(client, props.lastLoaded, actions)
        }
    }

    @Composable
    private fun overview(
        props: ServerScreenProps,
        actions: ServerActions,
    ): ServerScreenModel.Overview {
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val pages = ServerPage.allowed(permissions.orEmpty())
        val openProblemCount by client.problems.openCount.collectAsState()
        val hasProblems = ServerPage.PROBLEMS in pages
        LaunchedEffect(hasProblems) { if (hasProblems) client.problems.keepOpenCount() }
        val activity by client.activityStatus.snapshot.collectAsState()
        val canSeePlayers = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
        return ServerScreenModel.Overview(
            playing = if (canSeePlayers) {
                playing(props.lastLoaded.rememberServerContent(client.admin::getPlaybackSessions), actions)
            } else {
                null
            },
            pages = pages,
            activity = activity?.run { summary() ?: attentionCount.takeIf { it > 0 }?.let(::attentionText) },
            openProblemCount = openProblemCount,
            feedback = actions.feedback,
            onPageClicked = props.onPageClicked,
        )
    }

    @Composable
    private fun playing(
        content: ServerContent<PlaybackSessions>,
        actions: ServerActions,
    ): PlayingModel {
        val scope = rememberCoroutineScope()
        LaunchedEffect(content) {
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
        return PlayingModel(
            sessions = content.value?.toPlaying(client),
            hasFailed = content.hasFailed,
            onStop = { session ->
                actions.run("Couldn't stop playback. Try again.") {
                    val isStopped = client.stream.stopStreamSession(session.id)
                    content.load()
                    // It can also have ended by itself.
                    val isGone = isStopped || content.value?.sessions?.none { it.id == session.id } == true
                    if (isGone) null else "Couldn't stop playback. Try again."
                }
            },
            onRetry = { scope.launch { content.load() } },
        )
    }

    @Composable
    private fun conversion(
        lastLoaded: LastLoaded,
        actions: ServerActions,
    ): ServerScreenModel.Conversion {
        val scope = rememberCoroutineScope()
        val hardware = lastLoaded.rememberServerContent(client.admin::getHardware)
        KeepUpToDate(client, hardware) { it is Notification.PlaybackSessionsUpdate }
        val isDetecting = hardware.value?.isDetecting == true
        LaunchedEffect(isDetecting) {
            while (isDetecting) {
                delay(PROGRESS_INTERVAL)
                hardware.load()
            }
        }
        val playing = playing(remember { ServerContent(client.admin::getPlaybackSessions) }, actions)
        return ServerScreenModel.Conversion(
            playing = playing.copy(sessions = playing.sessions?.filter { it.isConverted }),
            hardware = hardware.value,
            hasFailed = hardware.hasFailed,
            feedback = actions.feedback,
            onCheckAgain = {
                actions.run("Couldn't check your hardware. Try again.") {
                    hardware.replace(client.admin.detectHardware())
                    null
                }
            },
            onRetry = { scope.launch { hardware.load() } },
        )
    }

    private class LibrariesContent(
        val libraries: List<Library>,
        /** Null when the server doesn't show them to the user, like [scans]. */
        val folders: Map<LibraryId, LibraryFoldersView>?,
        val scans: List<OperationSummaryView>?,
    )

    private suspend fun loadLibraries(): LibrariesContent {
        val canSeeScans = client.user.hasPermission(Permission.ConfigureSystem)
        return LibrariesContent(
            libraries = client.library.getLibraries(),
            folders = try {
                client.activity
                    .listFolders()
                    .libraries
                    .associateBy { it.libraryId }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Older servers only show them to those who configure the system.
                if (canSeeScans) throw e
                null
            },
            scans = if (canSeeScans) {
                client.activity.listOperations(kind = OperationKindView.SCAN.name, limit = RECENT_SCANS).operations
            } else {
                null
            },
        )
    }

    @Composable
    private fun libraries(
        lastLoaded: LastLoaded,
        actions: ServerActions,
    ): ServerScreenModel.Libraries {
        val scope = rememberCoroutineScope()
        val content = lastLoaded.rememberServerContent(::loadLibraries)
        KeepUpToDate(client, content) { notification ->
            when (notification) {
                is Notification.RunChanged -> true

                // Who doesn't configure the system isn't told about runs.
                is Notification.ActivityChanged -> notification.snapshot.tasks.any { it.kind == ActivityKind.SCAN }

                else -> false
            }
        }
        val loaded = content.value
        val now = Clock.System.now()
        return ServerScreenModel.Libraries(
            libraries = loaded?.libraries?.map { it.toServerLibrary(loaded.folders?.get(it.id), now) },
            scans = loaded?.scans?.map { it.toRecentScan(now) },
            hasFailed = content.hasFailed,
            feedback = actions.feedback,
            onScan = { id ->
                actions.run("Couldn't start the scan. Try again.") {
                    val feedback = commandFeedback(CommandAction.Scan, client.library.scanLibrary(id))
                    content.load()
                    listOfNotNull(feedback.title, feedback.detail).joinToString(". ")
                }
            },
            onRetry = { scope.launch { content.load() } },
        )
    }

    private class ProblemsContent(
        client: AnyStreamClient,
    ) {
        var showsClosed by mutableStateOf(false)
        var isLoaded by mutableStateOf(false)
        val pager = CursorPager<ProblemReport, String> { cursor ->
            client.problems.getAll(isClosed = showsClosed, cursor = cursor).run { CursorPage(reports, nextCursor) }
        }
    }

    @Composable
    private fun problems(
        lastLoaded: LastLoaded,
        actions: ServerActions,
    ): ServerScreenModel.Problems {
        val scope = rememberCoroutineScope()
        val content = remember { lastLoaded.content as? ProblemsContent ?: ProblemsContent(client).also { lastLoaded.content = it } }
        val pager = content.pager
        val state by pager.state.collectAsState()
        var refreshes by remember { mutableIntStateOf(0) }

        LaunchedEffect(content.showsClosed, refreshes) {
            pager.refresh()
            if (!pager.state.value.failed) content.isLoaded = true
        }

        fun loadMore() {
            if (!pager.state.value.loading) scope.launch { pager.loadMore() }
        }

        return ServerScreenModel.Problems(
            reports = if (content.isLoaded) state.items else null,
            showsClosed = content.showsClosed,
            hasMore = state.hasMore,
            isLoading = state.loading,
            hasFailed = state.failed,
            feedback = actions.feedback,
            onShowsClosedChanged = { showsClosed ->
                if (showsClosed != content.showsClosed) {
                    content.isLoaded = false
                    content.showsClosed = showsClosed
                }
            },
            onLoadMore = ::loadMore,
            onRetry = { if (content.isLoaded) loadMore() else refreshes += 1 },
            onAnswer = { report, answer, isClosed ->
                actions.run("Couldn't change the report. Try again.") {
                    client.problems.answer(report.id, ProblemAnswerBody(answer, isClosed))
                    if (isClosed != report.isClosed) {
                        pager.remove { it.id == report.id }
                    } else if (answer != null) {
                        pager.update { if (it.id == report.id) it.copy(answer = answer.ifEmpty { null }) else it }
                    }
                    when {
                        isClosed == report.isClosed -> "Answer saved"
                        isClosed -> "Report closed"
                        else -> "Report reopened"
                    }
                }
            },
        )
    }

    @Composable
    private fun tasks(
        lastLoaded: LastLoaded,
        actions: ServerActions,
    ): ServerScreenModel.Tasks {
        val scope = rememberCoroutineScope()
        val content = lastLoaded.rememberServerContent(client.admin::getTasks)
        LaunchedEffect(content) { content.load() }
        val isAnyRunning = content.value.orEmpty().any { it.isRunning }
        LaunchedEffect(isAnyRunning) {
            while (isAnyRunning) {
                delay(PROGRESS_INTERVAL)
                content.load()
            }
        }
        return ServerScreenModel.Tasks(
            tasks = content.value,
            hasFailed = content.hasFailed,
            feedback = actions.feedback,
            onStart = { task ->
                actions.run("Couldn't start the task. Try again.") {
                    client.admin.startTask(task.id)
                    content.load()
                    null
                }
            },
            onRetry = { scope.launch { content.load() } },
        )
    }

    private class UsersContent(
        val users: List<ManagedUser>,
        val invites: List<InviteCode>,
        val libraries: List<Library>,
    )

    @Composable
    private fun users(
        lastLoaded: LastLoaded,
        actions: ServerActions,
    ): ServerScreenModel.Users {
        val scope = rememberCoroutineScope()
        val content = lastLoaded.rememberServerContent {
            UsersContent(client.user.getManagedUsers(), client.user.getInvites(), client.library.getLibraries())
        }
        LaunchedEffect(content) { content.load() }
        val loaded = content.value
        val serverUrl by client.core.serverUrlFlow.collectAsState()
        val now = Clock.System.now()
        return ServerScreenModel.Users(
            users = loaded?.users?.map { it.toServerUser(loaded.users, now) },
            invites = loaded?.invites.orEmpty().map { it.toServerInvite(serverUrl.orEmpty(), loaded?.users.orEmpty(), now) },
            libraries = loaded?.libraries.orEmpty(),
            hasFailed = content.hasFailed,
            isBusy = actions.isRunning,
            feedback = actions.feedback,
            onCreateInvite = { access ->
                actions.run("Couldn't create the invite. Try again.") {
                    client.user.createInvite(setOf(Permission.ViewCollection), access)
                    content.load()
                    "Invite created"
                }
            },
            onDeleteInvite = { invite ->
                actions.run("Couldn't delete the invite. Try again.") {
                    client.user.deleteInvite(invite.code)
                    content.load()
                    "Invite deleted"
                }
            },
            onRetry = { scope.launch { content.load() } },
        )
    }
}
