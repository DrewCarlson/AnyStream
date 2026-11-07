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
import anystream.models.LibraryId
import anystream.models.api.ActiveActivityView
import anystream.models.api.FolderListView
import anystream.models.api.FolderView
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemSummaryView
import anystream.models.api.Notification
import anystream.models.api.OperationKindView
import anystream.models.api.OperationSummaryView
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ActivityStore(
    private val core: AnyStreamApiCore,
    notifications: NotificationsClient,
) {
    private class Entry(
        val pager: CursorPager<*, *>,
        val libraryId: LibraryId?,
        var subscribers: Int = 0,
    )

    private val entries = mutableMapOf<List<Any?>, Entry>()
    private val mutex = Mutex()

    private val stale = mutableSetOf<LibraryId?>()
    private val wakeup = Channel<Unit>(Channel.CONFLATED)

    init {
        core.scope.launch {
            notifications.notifications.collect { notification ->
                when (notification) {
                    is Notification.RunChanged -> {
                        patch { patchRun(it, notification.run) }
                        if (notification.run.completedAt != null) markStale(notification.run.libraryId)
                    }

                    is Notification.ItemStatusChanged -> {
                        patch { patchItem(it, notification.item) }
                        markStale(notification.item.libraryId)
                    }

                    is Notification.PreviewsChanged -> {
                        patch { (it as? ActiveActivityView)?.copy(previews = notification.previews) ?: it }
                    }

                    is Notification.MediaChanged -> {
                        markStale(notification.libraryId)
                    }

                    is Notification.SessionReady, Notification.ResyncRequired -> {
                        invalidate()
                    }

                    else -> {
                        Unit
                    }
                }
            }
        }
        core.scope.launch {
            for (signal in wakeup) {
                delay(STALE_REFRESH_MS)
                val libraries = mutex.withLock { stale.toList().also { stale.clear() } }
                val pagers = mutex.withLock {
                    entries.values
                        .filter { entry ->
                            entry.subscribers > 0 &&
                                entry.pager.state.value.items
                                    .firstOrNull() !is ActiveActivityView &&
                                (entry.libraryId == null || null in libraries || entry.libraryId in libraries)
                        }.map { it.pager }
                }
                pagers.forEach { it.refreshFirstPage() }
            }
        }
        core.scope.launch {
            core.sessionManager.tokenFlow.collect {
                mutex.withLock { entries.values.forEach { it.pager.clear() } }
            }
        }
    }

    private suspend fun markStale(libraryId: LibraryId?) {
        mutex.withLock { stale.add(libraryId) }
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

    suspend fun <T, C> observe(
        key: List<Any?>,
        libraryId: LibraryId?,
        fetch: suspend (C?) -> CursorPage<T, C>,
        onReady: (CursorPager<T, C>) -> Unit,
    ) {
        val (entry, first) = mutex.withLock {
            val entry = entries.getOrPut(key) { Entry(CursorPager(fetch), libraryId) }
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

internal fun patchRun(
    item: Any?,
    run: OperationSummaryView,
): Any? =
    when (item) {
        is OperationSummaryView -> {
            if (item.rootJobId == run.rootJobId) run else item
        }

        is ActiveActivityView -> {
            val others = item.operations.filterNot { it.rootJobId == run.rootJobId }
            val operations = if (run.diagnosticsAvailable) (others + run).sortedByDescending { it.startedAt } else others
            item.copy(operations = operations)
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
            active -> run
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
