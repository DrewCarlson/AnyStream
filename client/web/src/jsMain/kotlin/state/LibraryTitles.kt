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
package anystream.state

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.api.LibraryApiClient
import anystream.models.Library
import anystream.models.LibraryQuery
import anystream.models.MediaItem
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.TvShowsResponse
import anystream.models.toMediaItems
import kotlinx.coroutines.CancellationException

private const val PAGE_SIZE = 60

/** Can start earlier and contain more than what was asked for. */
internal class LibraryPage<out T>(
    val items: List<T>,
    val offset: Int,
    val total: Int,
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
)

internal suspend fun LibraryApiClient.getPage(
    library: Library,
    query: LibraryQuery,
    offset: Int,
    limit: Int,
): LibraryPage<MediaItem> =
    when (library.mediaKind) {
        MediaKind.MOVIE -> getMovies(library.id, offset, limit, query).run { LibraryPage(toMediaItems(), offset, total, userStates) }
        MediaKind.TV -> getTvShows(library.id, offset, limit, query).toPage(offset)
        else -> LibraryPage(emptyList(), 0, 0)
    }

/** Older servers send all shows and no total. */
internal fun TvShowsResponse.toPage(offset: Int): LibraryPage<MediaItem> =
    LibraryPage(toMediaItems(), if (total == null) 0 else offset, total ?: tvShows.size, userStates)

/** The titles of a library, of which only the pages around the visible part are loaded. */
@Stable
internal class LibraryTitles<T>(
    private val load: suspend (offset: Int, limit: Int) -> LibraryPage<T>,
) {
    private val pages = mutableStateMapOf<Int, List<T>>()
    private val loading = mutableSetOf<Int>()
    private var visible = 0..0

    // Pages requested before a refresh may not fit to those loaded after it.
    private var generation = 0

    /** Null until the first page was loaded. */
    var total by mutableStateOf<Int?>(null)
        private set
    var userStates by mutableStateOf(emptyMap<MetadataId, UserMediaState>())
        private set

    /** How often everything was loaded. */
    var loads by mutableStateOf(0)
        private set
    var hasFailed by mutableStateOf(false)
        private set

    /** Where to continue when returning to the list. */
    var scrollTop = 0

    /** The index of the item to scroll to, null once it is there. */
    var jumpTarget by mutableStateOf<Int?>(null)

    /** Null while it isn't loaded. */
    operator fun get(index: Int): T? = pages[index / PAGE_SIZE]?.getOrNull(index % PAGE_SIZE)

    /** In the order of the list, without the pages that are missing in between. */
    val loaded: List<T> get() = pages.entries.sortedBy { it.key }.flatMap { it.value }

    /** Load the visible pages again and forget the others. */
    suspend fun refresh() {
        val offset = visible.first / PAGE_SIZE * PAGE_SIZE
        val limit = visible.last / PAGE_SIZE * PAGE_SIZE + PAGE_SIZE - offset
        generation++
        loading.clear()
        request(offset, limit) { page ->
            pages.clear()
            userStates = emptyMap()
            store(page)
            loads++
        }
        // The list may have been scrolled in the meantime.
        if (total != null && !hasFailed) show(visible)
    }

    suspend fun show(range: IntRange) {
        visible = range
        val last = range.last.coerceAtMost((total ?: Int.MAX_VALUE) - 1)
        if (last < range.first) return
        val missing = (range.first / PAGE_SIZE..last / PAGE_SIZE).filter { it !in pages && it !in loading }
        if (missing.isEmpty()) return
        loading += missing
        val offset = missing.first() * PAGE_SIZE
        val requestedIn = generation
        try {
            request(offset, (missing.last() + 1) * PAGE_SIZE - offset, ::store)
        } finally {
            if (requestedIn == generation) loading -= missing.toSet()
        }
    }

    private suspend fun request(
        offset: Int,
        limit: Int,
        onLoaded: (LibraryPage<T>) -> Unit,
    ) {
        hasFailed = false
        val requestedIn = generation
        try {
            val page = load(offset, limit)
            if (requestedIn == generation) onLoaded(page)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (requestedIn == generation) hasFailed = true
        }
    }

    private fun store(page: LibraryPage<T>) {
        page.items.chunked(PAGE_SIZE).forEachIndexed { index, items -> pages[page.offset / PAGE_SIZE + index] = items }
        userStates += page.userStates
        total = page.total
    }
}
