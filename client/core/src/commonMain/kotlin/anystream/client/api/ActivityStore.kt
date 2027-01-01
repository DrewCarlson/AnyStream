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
package anystream.client.api

import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.client.util.changesFolder
import anystream.models.LibraryId
import anystream.models.Permission
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.FolderListView
import anystream.models.api.FolderView
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemSummaryView
import anystream.models.api.Notification
import anystream.models.api.OperationKindView
import anystream.models.api.OperationSummaryView
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

class ActivityStore(
    private val core: AnyStreamApiCore,
    notifications: Flow<Notification>,
    private val activity: StateFlow<ActivitySnapshot?> = MutableStateFlow(null),
    /** How often the overview of the folders is loaded during a scan. */
    private val overviewInterval: Duration = 30.seconds,
) {
    private class Entry(
        val pager: CursorPager<*, *>,
        val libraryId: LibraryId?,
        val itemFilter: ((ItemSummaryView) -> Boolean)?,
        var subscribers: Int = 0,
    )

    private val entries = mutableMapOf<List<Any?>, Entry>()
    private val mutex = Mutex()

    private val stale = mutableSetOf<LibraryId?>()

    // Libraries whose summaries are stale; file lists there only refresh when a file enters them.
    private val staleSummaries = mutableSetOf<LibraryId?>()
    private val staleEntries = mutableSetOf<Entry>()

    // The overview of all folders is expensive, and the activity shows the progress of a scan.
    private val staleOverviews = mutableSetOf<LibraryId?>()
    private var overviewLoadedAt: TimeMark? = null
    private var overviewTimer: Job? = null
    private val wakeup = Channel<Unit>(Channel.CONFLATED)

    /** Of the user whose lists are shown. */
    private var token = core.sessionManager.fetchToken()

    init {
        core.scope.launch {
            notifications.collect { notification ->
                when (notification) {
                    is Notification.RunChanged -> {
                        patch { patchRun(it, notification.run) }
                        if (notification.run.completedAt != null) markStale(notification.run.libraryId)
                    }

                    is Notification.ItemStatusChanged -> {
                        itemChanged(notification.item)
                    }

                    is Notification.MediaChanged -> {
                        markStale(notification.libraryId)
                    }

                    is Notification.SessionReady, Notification.ResyncRequired -> {
                        invalidate()
                    }

                    else -> {}
                }
            }
        }
        core.scope.launch { followScans() }
        core.scope.launch {
            for (signal in wakeup) {
                delay(STALE_REFRESH_MS)
                val pagers = mutex.withLock {
                    val overviews = takeStaleOverviews()
                    wakeUpForOverviews()

                    fun Set<LibraryId?>.covers(entry: Entry) =
                        isNotEmpty() && (entry.libraryId == null || null in this || entry.libraryId in this)
                    entries.values
                        .filter { entry ->
                            when {
                                entry.subscribers == 0 -> {
                                    false
                                }

                                entry.pager.state.value.items
                                    .firstOrNull() is FolderListView -> {
                                    overviews.covers(entry)
                                }

                                else -> {
                                    entry in staleEntries ||
                                        stale.covers(entry) ||
                                        (entry.itemFilter == null && staleSummaries.covers(entry))
                                }
                            }
                        }.map { it.pager }
                        .also {
                            stale.clear()
                            staleSummaries.clear()
                            staleEntries.clear()
                        }
                }
                pagers.forEach { it.refreshFirstPage() }
            }
        }
        core.scope.launch {
            core.sessionManager.tokenFlow.collect { newToken ->
                // The first one arrives late at times, and would empty what was already loaded with it.
                if (newToken == token) return@collect
                token = newToken
                mutex.withLock { entries.values.forEach { it.pager.clear() } }
            }
        }
    }

    private suspend fun markStale(libraryId: LibraryId?) {
        mutex.withLock {
            stale.add(libraryId)
            staleOverviews.add(libraryId)
        }
        wakeup.trySend(Unit)
    }

    /** Folders appear when their first scan starts, and those who only manage libraries aren't told about single files. */
    private suspend fun followScans() {
        var scanned = emptySet<LibraryId>()
        var problems: Pair<Int, Instant?>? = null
        activity.filterNotNull().collect { snapshot ->
            val scanning = snapshot.scannedLibraries()
            if ((scanning - scanned).isNotEmpty()) mutex.withLock { overviewLoadedAt = null }
            ((scanning - scanned) + (scanned - scanning)).forEach { markStale(it) }
            scanned = scanning

            val found = snapshot.attentionCount to snapshot.attentionAt
            val isTold = Permission.check(Permission.ConfigureSystem, core.sessionManager.fetchPermissions().orEmpty())
            if (problems != null && problems != found && !isTold) markStale(null)
            problems = found
        }
    }

    /** Leaves out libraries that are being scanned, except from time to time. Requires [mutex]. */
    private fun takeStaleOverviews(): Set<LibraryId?> {
        val isDue = overviewLoadedAt?.let { it.elapsedNow() >= overviewInterval } ?: true
        val scanning = if (isDue) emptySet() else activity.value?.scannedLibraries().orEmpty()
        val due = staleOverviews.filterTo(mutableSetOf<LibraryId?>()) { if (it == null) scanning.isEmpty() else it !in scanning }
        staleOverviews.removeAll(due)
        if (due.isNotEmpty()) overviewLoadedAt = TimeSource.Monotonic.markNow()
        return due
    }

    /** The rest of [staleOverviews] is loaded once it is due, even when nothing else changes. Requires [mutex]. */
    private fun wakeUpForOverviews() {
        if (staleOverviews.isEmpty()) {
            overviewTimer?.cancel()
            overviewTimer = null
        } else if (overviewTimer?.isActive != true) {
            val age = overviewLoadedAt?.elapsedNow() ?: overviewInterval
            overviewTimer = core.scope.launch {
                delay(overviewInterval - age)
                wakeup.trySend(Unit)
            }
        }
    }

    private suspend fun itemChanged(file: ItemSummaryView) {
        patch { patchItem(it, file) }
        val lists = mutex.withLock { entries.values.filter { it.itemFilter != null } }
        val entered = lists.filter { entry ->
            val pager = entry.pager
            val items = pager.state.value.items
            val matches = entry.itemFilter!!(file)
            val shown = items.any { it is ItemSummaryView && it.mediaLinkId == file.mediaLinkId }
            when {
                items.firstOrNull() is ItemDetailView -> matches
                shown && !matches -> false.also { pager.remove { it is ItemSummaryView && it.mediaLinkId == file.mediaLinkId } }
                else -> !shown && matches
            }
        }
        mutex.withLock {
            staleEntries += entered
            staleSummaries += file.libraryId
            staleOverviews += file.libraryId
        }
        wakeup.trySend(Unit)
    }

    private suspend fun patch(transform: (Any?) -> Any?) {
        val pagers = mutex.withLock { entries.values.map { it.pager } }
        @Suppress("UNCHECKED_CAST")
        pagers.forEach { (it as CursorPager<Any?, Any?>).update(transform) }
    }

    suspend fun invalidate(libraryId: LibraryId? = null) {
        val active = mutex.withLock {
            entries.values
                .filter {
                    it.subscribers > 0 && (libraryId == null || it.libraryId == null || it.libraryId == libraryId)
                }.map { it.pager }
        }
        active.forEach { it.refresh() }
    }

    /**
     * Shares one pager per [key] between subscribers. Lists of files pass [itemFilter] so a file
     * change only refreshes them when the file enters the list; other entries refresh when their library changes.
     */
    suspend fun <T, C> observe(
        key: List<Any?>,
        libraryId: LibraryId?,
        fetch: suspend (C?) -> CursorPage<T, C>,
        itemFilter: ((ItemSummaryView) -> Boolean)? = null,
        onReady: (CursorPager<T, C>) -> Unit,
    ) {
        val (entry, first) = mutex.withLock {
            val entry = entries.getOrPut(key) { Entry(CursorPager(fetch), libraryId, itemFilter) }
            entry.subscribers++
            entry to (entry.subscribers == 1)
        }
        @Suppress("UNCHECKED_CAST")
        val pager = entry.pager as CursorPager<T, C>
        try {
            onReady(pager)
            if (first) pager.refresh()
            awaitCancellation()
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    entry.subscribers--
                    if (entry.subscribers == 0) entries.remove(key)
                }
            }
        }
    }

    private companion object {
        const val STALE_REFRESH_MS = 2_000L
    }
}

private fun ActivitySnapshot.scannedLibraries(): Set<LibraryId> =
    tasks.filter { it.kind == ActivityKind.SCAN && it.state != ActivityState.DONE }.mapNotNullTo(mutableSetOf()) { it.libraryId }

internal fun patchRun(
    item: Any?,
    run: OperationSummaryView,
): Any? =
    when (item) {
        is OperationSummaryView -> {
            if (item.rootJobId == run.rootJobId) run else item
        }

        is FolderListView -> {
            item.copy(
                libraries = item.libraries.map { library ->
                    if (library.libraryId != run.libraryId) {
                        library
                    } else {
                        library.copy(folders = library.folders.map { patchFolder(it, run) })
                    }
                },
            )
        }

        else -> {
            item
        }
    }

private fun patchFolder(
    folder: FolderView,
    run: OperationSummaryView,
): FolderView {
    if (run.directoryId != null && run.directoryId != folder.directoryId) return folder
    val active = run.pendingCount + run.runningCount > 0
    val latest = folder.latestScan
    return folder.copy(
        activeOperation = when {
            active && run.changesFolder -> run
            folder.activeOperation?.rootJobId == run.rootJobId -> null
            else -> folder.activeOperation
        },
        latestScan = if (run.kind == OperationKindView.SCAN &&
            run.directoryId == folder.directoryId &&
            (latest == null || run.rootJobId >= latest.rootJobId)
        ) {
            run
        } else {
            latest
        },
        operationErrors = folder.operationErrors.map { if (it.rootJobId == run.rootJobId) run else it },
    )
}

internal fun patchItem(
    item: Any?,
    file: ItemSummaryView,
): Any? =
    when (item) {
        is ItemSummaryView -> if (item.mediaLinkId == file.mediaLinkId) file else item
        is ItemDetailView -> if (item.summary.mediaLinkId == file.mediaLinkId) item.copy(summary = file) else item
        else -> item
    }
