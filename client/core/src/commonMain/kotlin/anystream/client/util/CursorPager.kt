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
package anystream.client.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class CursorPage<T, C>(
    val items: List<T>,
    val next: C?,
)

data class PagingState<T>(
    val items: List<T> = emptyList(),
    val loading: Boolean = false,
    val hasMore: Boolean = false,
    val failed: Boolean = false,
)

class CursorPager<T, C>(
    private val fetch: suspend (C?) -> CursorPage<T, C>,
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(PagingState<T>())
    val state = mutableState.asStateFlow()
    private var cursor: C? = null
    private var pagesLoaded = 0

    /** What was changed while a page is loaded, which the answer of the server may not contain. */
    private val changes = MutableStateFlow<List<(List<T>) -> List<T>>>(emptyList())

    suspend fun clear() =
        mutex.withLock {
            cursor = null
            pagesLoaded = 0
            mutableState.value = PagingState()
        }

    suspend fun refresh() = load(refresh = true)

    /** Refreshes when only the first page is loaded; deeper lists keep their rows and rely on [update]. */
    suspend fun refreshFirstPage() {
        if (pagesLoaded <= 1) refresh()
    }

    fun update(transform: (T) -> T) = change { it.map(transform) }

    fun remove(predicate: (T) -> Boolean) = change { it.filterNot(predicate) }

    private fun change(transform: (List<T>) -> List<T>) {
        if (mutableState.value.loading) changes.update { it + transform }
        mutableState.update { it.copy(items = transform(it.items)) }
    }

    suspend fun loadMore() = load(refresh = false)

    private suspend fun load(refresh: Boolean) =
        mutex.withLock {
            if (!refresh && pagesLoaded > 0 && cursor == null) return@withLock
            changes.value = emptyList()
            mutableState.update { it.copy(loading = true, failed = false) }
            try {
                var next = if (refresh) null else cursor
                val rows = if (refresh) mutableListOf() else mutableState.value.items.toMutableList()
                var count = if (refresh) 0 else pagesLoaded
                val pagesToFetch = if (refresh) pagesLoaded.coerceAtLeast(1) else 1
                for (pageIndex in 0 until pagesToFetch) {
                    val page = fetch(next)
                    check(page.next == null || page.next != next) { "Pagination cursor did not advance" }
                    rows.addAll(page.items)
                    count++
                    next = page.next
                    if (next == null) break
                }
                cursor = next
                pagesLoaded = count
                mutableState.update {
                    PagingState(
                        items = changes.value.fold<_, List<T>>(rows) { items, change -> change(items) },
                        loading = true,
                        hasMore =
                            next != null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Browsers report a lost connection as an error.
                mutableState.update { it.copy(failed = true) }
            } finally {
                mutableState.update { it.copy(loading = false) }
                changes.value = emptyList()
            }
        }
}
