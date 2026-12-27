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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.PreparedVersionsResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.prepared.PreparedVersionModel
import anystream.presentation.prepared.orderedMessage
import anystream.presentation.prepared.toModels
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingQuestion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private const val VERSIONS_AT_ONCE = 50

/** What the server sends at most. */
private const val MAX_VERSIONS = 200
private const val USUAL_BITRATE = 8_000_000
private val PROGRESS_INTERVAL = 5.seconds
private val IDLE_INTERVAL = 30.seconds

@Stable
private class OptimizedContent(
    private val client: AnyStreamClient,
) {
    var filter by mutableStateOf<PreparedVersionState?>(null)
    var shown by mutableIntStateOf(VERSIONS_AT_ONCE)

    /** What the loaded versions are for. */
    var loadedFor by mutableStateOf<Pair<PreparedVersionState?, Int>?>(null)
        private set
    val versions = ServerContent(::fetch)

    /** From the start each time, as versions leave a filter when they are done. */
    private suspend fun fetch(): PreparedVersionsResponse {
        val state = filter
        val limit = shown
        val first = client.preparedVersions.list(state = state, limit = minOf(limit, MAX_VERSIONS))
        val all = first.versions.toMutableList()
        while (all.size < minOf(limit, first.total)) {
            val next = client.preparedVersions.list(state = state, offset = all.size, limit = minOf(limit - all.size, MAX_VERSIONS))
            if (next.versions.isEmpty()) break
            all += next.versions
        }
        loadedFor = state to limit
        return PreparedVersionsResponse(
            versions = all.distinctBy { it.id },
            total = first.total,
            counts = first.counts,
            current = first.current,
            waitingFor = first.waitingFor,
            usedBytes = first.usedBytes,
            maxBytes = first.maxBytes,
            qualities = first.qualities,
        )
    }
}

/** For those who manage the libraries. */
@Composable
fun optimized(client: AnyStreamClient): OptimizedModel {
    val scope = rememberCoroutineScope()
    return optimized(client, remember(client) { LastLoaded() }, remember { ServerActions(scope) })
}

@Composable
internal fun optimized(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
    actions: ServerActions,
): OptimizedModel {
    val scope = rememberCoroutineScope()
    val content = remember(lastLoaded) {
        lastLoaded.content as? OptimizedContent ?: OptimizedContent(client).also { lastLoaded.content = it }
    }
    val settings = rememberLinkedSettings(client)
    val loaded = content.versions.value
    val isWorking = (loaded?.counts?.get(PreparedVersionState.QUEUED.name) ?: 0) > 0
    LaunchedEffect(content, content.filter, content.shown, isWorking) {
        while (true) {
            content.versions.load()
            delay(if (isWorking) PROGRESS_INTERVAL else IDLE_INTERVAL)
        }
    }
    var asked by remember { mutableStateOf<ThingQuestion?>(null) }

    fun change(
        failure: String,
        request: suspend () -> String?,
    ) = actions.run(failure) {
        try {
            request()
        } finally {
            scope.launch { content.versions.load() }
        }
    }

    fun ask(
        title: String,
        confirm: String,
        failure: String,
        request: suspend () -> Unit,
    ) {
        asked = ThingQuestion(
            title = title,
            text = "Your original files stay.",
            confirm = confirm,
            isBusy = false,
            error = null,
            onConfirm = {
                asked = null
                change(failure) {
                    request()
                    null
                }
            },
            onDismiss = { asked = null },
        )
    }

    fun delete(version: PreparedVersionModel) {
        val failure = "Couldn't delete the version. Try again."
        // Nothing is lost when it wasn't made yet.
        if (version.isQueued || version.canRetry) {
            change(failure) {
                client.preparedVersions.delete(version.id)
                null
            }
        } else {
            ask("Delete ${version.name} in ${version.quality}?", "Delete", failure) { client.preparedVersions.delete(version.id) }
        }
    }

    val filter = content.filter
    return OptimizedModel(
        isForbidden = content.versions.isForbidden,
        versions = remember(loaded, filter, content.loadedFor) {
            loaded?.takeIf { content.loadedFor?.first == filter }?.toModels()
        },
        filter = filter,
        filters = loaded?.counts?.let(::findFilters).orEmpty(),
        space = loaded?.run { "${formatSpace(usedBytes)}${maxBytes?.let { " of ${formatSpace(it)}" }.orEmpty()} used" },
        waitingFor = loaded?.waitingFor,
        hasMore = loaded != null && content.loadedFor?.first == filter && loaded.versions.size < loaded.total,
        isLoading = content.loadedFor != filter to content.shown && !content.versions.hasFailed,
        hasFailed = content.versions.hasFailed,
        order = orderOf(client, loaded?.qualities.orEmpty(), ::change),
        deleteAll = filter?.takeIf { (loaded?.counts?.get(it.name) ?: 0) > 0 }?.let { state ->
            val label = if (state == PreparedVersionState.QUEUED) "Cancel all" else "Delete all"
            ThingAction(id = "delete-all", title = label, isDangerous = true, isEnabled = !actions.isRunning) {
                ask(state.deleteQuestion, label, "Couldn't delete the versions. Try again.") { client.preparedVersions.deleteAll(state) }
            }
        },
        question = asked,
        isBusy = actions.isRunning,
        spaceLink = settings.link("prepared.max_gb", "Change space"),
        hoursLink = settings.link("prepared.hours", "Change schedule"),
        feedback = actions.feedback,
        onFilterChanged = { state ->
            if (state != content.filter) {
                content.shown = VERSIONS_AT_ONCE
                content.filter = state
            }
        },
        onShowMore = { if (content.loadedFor == content.filter to content.shown) content.shown += VERSIONS_AT_ONCE },
        onTryAgain = { version ->
            change("Couldn't try again. Try again later.") {
                client.preparedVersions.retry(version.id)
                null
            }
        },
        onDelete = ::delete,
        onRetry = { scope.launch { content.versions.load() } },
    )
}

@Composable
private fun orderOf(
    client: AnyStreamClient,
    qualities: List<VideoQuality>,
    change: (failure: String, request: suspend () -> String?) -> Unit,
): OptimizeOrder? {
    val all by client.library.libraries.collectAsState()
    var chosenLibrary by remember { mutableStateOf<LibraryId?>(null) }
    var chosenQuality by remember { mutableStateOf<VideoQuality?>(null) }
    val libraries = all.filter { it.mediaKind == MediaKind.MOVIE || it.mediaKind == MediaKind.TV }
    val library = libraries.find { it.id == chosenLibrary } ?: libraries.firstOrNull() ?: return null
    val quality = chosenQuality ?: qualities.find { it.bitrate <= USUAL_BITRATE } ?: qualities.firstOrNull() ?: return null
    return OptimizeOrder(
        libraries = libraries,
        qualities = qualities,
        libraryId = library.id,
        quality = quality,
        onLibraryChanged = { chosenLibrary = it },
        onQualityChanged = { chosenQuality = it },
        onOrder = {
            change("Couldn't add the versions. Try again.") { orderedMessage(client.preparedVersions.orderUnwatched(quality, library.id)) }
        },
    )
}

private fun findFilters(counts: Map<String, Int>): List<OptimizedFilter> =
    listOf(OptimizedFilter(null, "All", counts.values.sum())) +
        PreparedVersionState.entries.map { OptimizedFilter(it, it.label, counts[it.name] ?: 0) }

private val PreparedVersionState.label: String
    get() = when (this) {
        PreparedVersionState.QUEUED -> "Queued"
        PreparedVersionState.READY -> "Ready"
        PreparedVersionState.FAILED -> "Failed"
        PreparedVersionState.UNNEEDED -> "Not needed"
    }

private val PreparedVersionState.deleteQuestion: String
    get() = when (this) {
        PreparedVersionState.QUEUED -> "Cancel all queued versions?"
        PreparedVersionState.READY -> "Delete all ready versions?"
        PreparedVersionState.FAILED -> "Remove all failed versions?"
        PreparedVersionState.UNNEEDED -> "Remove all versions that aren't needed?"
    }
