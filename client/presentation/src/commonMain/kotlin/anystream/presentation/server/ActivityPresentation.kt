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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.client.util.withFailedFiles
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.ProblemCode
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupView
import anystream.models.api.RenameScope
import anystream.presentation.account.count
import anystream.presentation.core.LastLoaded
import anystream.presentation.rename.rememberRenameBrowser
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

private const val GROUPS_AT_ONCE = 25

/** What the server sends at most. */
private const val MAX_GROUPS = 100
private val UPDATE_INTERVAL = 3.seconds

@Stable
private class ActivityContent(
    private val client: AnyStreamClient,
) {
    /** Stays as it was while the connection is lost. */
    val snapshot = ServerContent(::loadSnapshot)
    val groups = ServerContent(::loadGroups)
    val history = CursorPager<ActivityHistoryEntry, Long> { before ->
        client.activity.history(before).run { CursorPage(entries, nextBefore) }
    }
    var isServerOutdated by mutableStateOf(false)
        private set
    var shownGroups by mutableIntStateOf(GROUPS_AT_ONCE)

    private suspend fun loadSnapshot(): ActivitySnapshot {
        val sent = client.activityStatus.snapshot
        isServerOutdated = false
        return sent.value ?: try {
            // What was sent in the meantime is newer.
            client.activity.now().let { sent.value ?: it }
        } catch (e: Throwable) {
            isServerOutdated = e.isUnknownRequest
            throw e
        }
    }

    private suspend fun loadGroups(): ProblemGroupListView =
        if (snapshot.value?.attentionCount == 0) {
            ProblemGroupListView(emptyList())
        } else {
            client.activity.problemGroups(limit = shownGroups)
        }

    /** Loads everything else again when [snapshot] says that it changed. */
    suspend fun keepUpToDate() =
        coroutineScope {
            launch { snapshot.load() }
            launch {
                snapshotFlow { snapshot.value?.run { attentionCount to attentionAt } }.filterNotNull().collect {
                    groups.load()
                    delay(UPDATE_INTERVAL)
                }
            }
            client.activityStatus.snapshot
                .filterNotNull()
                .collect { snapshot.replace(it) }
        }

    /** Loads the finished work again when the server has saved more of it. */
    suspend fun keepHistoryUpToDate() =
        snapshotFlow { snapshot.value?.run { listOfNotNull(historyAt) } }.filterNotNull().collect {
            history.refresh()
            delay(UPDATE_INTERVAL)
        }
}

/** Servers can also answer unknown addresses with their web page. */
internal val Throwable.isUnknownRequest: Boolean
    get() = this is NoTransformationFoundException || (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound

@Composable
internal fun activity(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
    actions: ServerActions,
): ActivityModel {
    val scope = rememberCoroutineScope()
    val content = remember(lastLoaded) {
        lastLoaded.content as? ActivityContent ?: ActivityContent(client).also { lastLoaded.content = it }
    }
    LaunchedEffect(content) { content.keepUpToDate() }
    val files = attentionFiles(client, content, actions)
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    // The server refuses it to everybody else.
    LaunchedEffect(content, canConfigure) { if (canConfigure) content.keepHistoryUpToDate() }
    val history by content.history.state.collectAsState()
    var failed by remember { mutableStateOf<ActivityHistoryEntry?>(null) }
    var opened by remember { mutableStateOf<ActivityHistoryEntry?>(null) }
    var shownTask by remember { mutableStateOf<String?>(null) }
    val now = Clock.System.now()
    val withFailedFiles = history.items.withFailedFiles()

    fun change(
        failure: String,
        request: suspend () -> Unit,
    ) = actions.run(failure) {
        request()
        content.snapshot.load()
        null
    }

    fun pause(request: ActivityPauseRequest) = change("Couldn't change this. Try again.") { client.activity.setPause(request) }

    return ActivityModel(
        snapshot = content.snapshot.value,
        isServerOutdated = content.isServerOutdated,
        hasFailed = content.snapshot.hasFailed,
        isForbidden = content.snapshot.isForbidden,
        attention = files.attention,
        rename = files.rename,
        hasMoreAttention = files.hasMore,
        // Without the permission they are only left out.
        hasAttentionFailed = files.hasFailed && !files.isForbidden,
        recent = history.items.map { entry ->
            entry.toRecentActivity(now).copy(
                onShowFailures = if (entry.id in withFailedFiles) ({ failed = entry }) else null,
                onShowItems = if (entry.itemCount > 0) ({ opened = entry }) else null,
            )
        },
        hasMoreRecent = history.hasMore,
        hasRecentFailed = history.failed,
        canPause = canConfigure,
        titleFinder = files.titleFinder,
        episodeFiles = files.episodeFiles,
        episodePicker = files.episodePicker,
        failures = failed?.let { entry -> key(entry.id) { failures(client, entry, actions, onDismiss = { failed = null }) } },
        taskItems = content.snapshot.value
            ?.tasks
            ?.find { it.id == shownTask && it.hasItems }
            ?.let { task -> key(task.id) { activityItems(client, task) } },
        entryItems = opened?.let { entry ->
            key(entry.id) {
                val shown = entry.toRecentActivity(now)
                ActivityEntryItems(
                    title = shown.title,
                    details = shown.details,
                    items = activityItems(client, entry),
                    onShowFailures = if (entry.id in withFailedFiles) ({ failed = entry }) else null,
                    onDismiss = { opened = null },
                )
            }
        },
        feedback = actions.feedback,
        onTaskShown = { shownTask = it },
        onCancel = { task -> change("Couldn't cancel this. Try again.") { client.activity.cancelTask(task.id) } },
        onTryNow = { task -> change("Couldn't try this now. Try again.") { client.activity.retryTask(task.id) } },
        onPause = { length ->
            val until = length.until(Clock.System.now(), TimeZoneContext.System.currentTimeZone())
            pause(ActivityPauseRequest(isPaused = true, until))
        },
        onResume = { pause(ActivityPauseRequest(isPaused = false)) },
        onShowMoreAttention = files.onShowMore,
        onRetryAttention = files.onRetry,
        onShowMoreRecent = {
            if (!history.loading) scope.launch { content.history.run { if (history.items.isEmpty()) refresh() else loadMore() } }
        },
        onRetry = { scope.launch { content.snapshot.load() } },
    )
}

/** The files that need attention on a page of their own. */
@Composable
internal fun files(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
    actions: ServerActions,
): FilesModel {
    val scope = rememberCoroutineScope()
    val content = remember(lastLoaded) {
        lastLoaded.content as? ActivityContent ?: ActivityContent(client).also { lastLoaded.content = it }
    }
    LaunchedEffect(content) { content.keepUpToDate() }
    val files = attentionFiles(client, content, actions)
    // Nothing is loaded before it is known whether there are any.
    val isUnknown = content.snapshot.value == null
    return files.copy(
        hasFailed = files.hasFailed || (isUnknown && content.snapshot.hasFailed),
        isServerOutdated = content.isServerOutdated,
        isForbidden = files.isForbidden || (isUnknown && content.snapshot.isForbidden),
        onRetry = { if (isUnknown) scope.launch { content.snapshot.load() } else files.onRetry() },
    )
}

@Composable
private fun attentionFiles(
    client: AnyStreamClient,
    content: ActivityContent,
    actions: ServerActions,
): FilesModel {
    val scope = rememberCoroutineScope()
    val groups = content.groups.value
    val isProcessing = groups?.groups.orEmpty().any { it.processing > 0 }
    LaunchedEffect(content, isProcessing) {
        // Their number stays the same when it doesn't help.
        while (isProcessing) {
            delay(UPDATE_INTERVAL)
            content.groups.load()
        }
    }
    var improve by remember { mutableStateOf<ProblemGroupView?>(null) }
    var matched by remember { mutableStateOf<ProblemGroupView?>(null) }
    var opened by remember { mutableStateOf<ProblemGroupView?>(null) }

    fun change(
        failure: String,
        request: suspend () -> String,
    ) = actions.run(failure) { request().also { content.groups.load() } }

    val episodes = opened?.let { group ->
        key(group.id) {
            episodeFiles(
                client = client,
                group = group,
                onDone = { fileName, chosen ->
                    actions.tell("Matching $fileName with $chosen")
                    scope.launch { content.groups.load() }
                },
                onDismiss = { opened = null },
            )
        }
    }

    return FilesModel(
        rename = improve?.let { group ->
            val request = RenameScope(
                group.libraryId,
                group.directoryId,
                fileId = group.mediaLinkId.takeIf { group.directoryId == null },
            )
            rememberRenameBrowser(client, request, unmatched = true) {
                improve = null
                scope.launch { content.groups.load() }
            }
        },
        attention = groups?.groups?.mapNotNull { group ->
            val id = group.id ?: return@mapNotNull null
            group.toAttentionGroup(id).copy(
                onChooseTitle = { matched = group },
                onImprove = when (group.mediaKind) {
                    MediaKind.MOVIE, MediaKind.TV -> ({ improve = group })
                    else -> null
                },
                onChooseEpisodes = { opened = group },
                onKeepMatch = {
                    change("Couldn't keep the match. Try again.") {
                        client.keepMatches(group)
                        "Match kept"
                    }
                },
                onTryAgain = {
                    change("Couldn't try again. Try again later.") {
                        "Processing ${count(client.tryAgain(group).toLong(), "file")} again"
                    }
                },
            )
        },
        hasMore = groups?.nextOffset != null && content.shownGroups < MAX_GROUPS,
        hasFailed = content.groups.hasFailed,
        isForbidden = content.groups.isForbidden,
        titleFinder = matched?.let { group ->
            key(group.id) {
                titleFinder(
                    client = client,
                    group = group,
                    onChoose = { title, files ->
                        matched = null
                        actions.tell("Matching ${count(files.toLong(), "file")} with $title")
                        scope.launch { content.groups.load() }
                    },
                    onDismiss = { matched = null },
                )
            }
        },
        episodeFiles = episodes?.files,
        episodePicker = episodes?.picker,
        feedback = actions.feedback,
        onShowMore = {
            content.shownGroups = (content.shownGroups + GROUPS_AT_ONCE).coerceAtMost(MAX_GROUPS)
            scope.launch { content.groups.load() }
        },
        onRetry = { scope.launch { content.groups.load() } },
    )
}

@Composable
private fun failures(
    client: AnyStreamClient,
    entry: ActivityHistoryEntry,
    actions: ServerActions,
    onDismiss: () -> Unit,
): ActivityFailures {
    val scope = rememberCoroutineScope()
    val kind = checkNotNull(entry.kind)
    val content = remember { ServerContent { client.activity.failures(kind) } }
    LaunchedEffect(content) { content.load() }
    val shown = entry.toRecentActivity(Clock.System.now())
    return ActivityFailures(
        title = shown.title,
        details = shown.details,
        files = content.value,
        hasFailed = content.hasFailed,
        onRetryLoading = { scope.launch { content.load() } },
        onTryAgain = {
            onDismiss()
            actions.run("Couldn't try again. Try again later.") {
                client.activity.retryFailures(kind)
                "Trying again"
            }
        },
        onDismiss = onDismiss,
    )
}

/** Files without a folder have requests of their own. */
private suspend fun AnyStreamClient.keepMatches(group: ProblemGroupView) {
    val folder = group.directoryId
    if (folder != null) {
        activity.keepProblemGroupMatches(folder)
        return
    }
    val problems = group.mediaLinkId
        ?.let { activity.itemDetail(it) }
        ?.summary
        ?.problems
        .orEmpty()
    problems.filter { it.code == ProblemCode.UNCERTAIN_MATCH }.forEach { activity.dismissProblem(it.id) }
}

/** @return how many files are processed. */
private suspend fun AnyStreamClient.tryAgain(group: ProblemGroupView): Int {
    val folder = group.directoryId
    if (folder != null) return activity.retryProblemGroup(folder).files
    group.mediaLinkId?.let { activity.retryItem(it) }
    return 1
}
