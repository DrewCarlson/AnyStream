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
import anystream.models.api.Notification
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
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

    private val dirty = mutableSetOf<LibraryId?>()
    private val wakeup = Channel<Unit>(Channel.CONFLATED)

    init {
        core.scope.launch {
            notifications.notifications
                .filter {
                    it is Notification.LibraryActivityChanged || it is Notification.ItemChanged ||
                        it is Notification.MediaChanged || it is Notification.SessionReady
                }.collect { notification ->
                    val libraryId = when (notification) {
                        is Notification.LibraryActivityChanged -> notification.libraryId
                        is Notification.MediaChanged -> notification.libraryId
                        else -> null
                    }
                    mutex.withLock { dirty.add(libraryId) }
                    wakeup.trySend(Unit)
                }
        }
        core.scope.launch {
            for (signal in wakeup) {
                delay(500)
                val libraries = mutex.withLock { dirty.toList().also { dirty.clear() } }
                if (null in libraries) invalidate() else libraries.forEach { invalidate(it) }
            }
        }
        core.scope.launch {
            core.sessionManager.tokenFlow.collect {
                mutex.withLock { entries.values.forEach { it.pager.clear() } }
            }
        }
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
}
