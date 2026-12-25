/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service

import anystream.data.DiscoveryQueries
import anystream.data.MetadataDbQueries
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeRowType
import anystream.models.api.WatchlistItem
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val ROW_SIZE = 20

/** Fewer don't look like a choice. */
private const val MIN_ROW_SIZE = 3
private const val MAX_WATCHED_ROWS = 2
private const val MAX_GENRE_ROWS = 2

/** Of the titles watched last, as not all of them have something similar. */
private const val MAX_WATCHED_TITLES = 6

/** Most of them can be left out because the user continues with them anyway. */
private const val MAX_UNFINISHED_SHOWS = 60

/** Until titles that were added are considered. */
private val LIFETIME = 15.minutes

/** Rows that help users to choose something new, without asking any other service. */
@SingleIn(ServerScope::class)
@Inject
class DiscoveryService(
    private val discoveryQueries: DiscoveryQueries,
    private val queries: MetadataDbQueries,
    private val scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /** The titles are loaded for every request, so that what the user may not see anymore is never shown. */
    private class Row(
        val type: HomeRowType,
        val ids: List<MetadataId>,
        val genre: String? = null,
        val watchedId: MetadataId? = null,
    )

    private data class Key(
        val access: ContentAccess,
        val types: Set<HomeRowType>,
        val activity: DiscoveryQueries.Activity,
    )

    private class CachedRows(
        val key: Key,
        val rows: List<Row>,
        val time: TimeMark = TimeSource.Monotonic.markNow(),
    ) {
        fun isCurrent(key: Key) = this.key == key && time.elapsedNow() < LIFETIME
    }

    private class UserRows {
        val lock = Mutex()
        val isUpdating = AtomicBoolean()

        @Volatile
        var cached: CachedRows? = null
    }

    private val rowsByUser = ConcurrentHashMap<UserId, UserRows>()

    /**
     * @param types what the user wants to see.
     * @param continuedIds shows that the user can continue, which are left out.
     */
    suspend fun findRows(
        userId: UserId,
        access: ContentAccess,
        types: Set<HomeRowType>,
        continuedIds: Set<MetadataId>,
    ): List<DiscoveryRow> {
        val rows = findCachedRows(userId, access, types)
        val items = queries
            .findItems(userId, rows.flatMap { it.ids + listOfNotNull(it.watchedId) }, access)
            .associateBy(WatchlistItem::metadataId)
        return rows.mapNotNull { row ->
            val title = when (row.type) {
                HomeRowType.BECAUSE_YOU_WATCHED -> "Because you watched ${items[row.watchedId]?.title ?: return@mapNotNull null}"
                HomeRowType.GENRE_FAVORITES -> "${row.genre} you haven't seen"
                else -> row.type.title
            }
            val shown = row.ids
                .filterNot(continuedIds::contains)
                .mapNotNull(items::get)
                .take(ROW_SIZE)
            if (shown.isEmpty()) null else DiscoveryRow(row.type.id, title, shown)
        }
    }

    private suspend fun findCachedRows(
        userId: UserId,
        access: ContentAccess,
        types: Set<HomeRowType>,
    ): List<Row> {
        val userRows = rowsByUser.getOrPut(userId, ::UserRows)
        val key = Key(access, types, discoveryQueries.findActivity(userId))
        val cached = userRows.cached
        return when {
            cached == null || cached.key.access != access || cached.key.types != types -> {
                userRows.update(userId, key)
            }

            cached.isCurrent(key) -> {
                cached.rows
            }

            cached.rows.all { it.type == HomeRowType.UNFINISHED_SHOWS || it.ids.isEmpty() } -> {
                userRows.update(userId, key)
            }

            else -> {
                userRows.updateInBackground(userId, key)
                cached.rows.withoutStarted(userId, access)
            }
        }
    }

    /** Several devices don't have to find the same. */
    private suspend fun UserRows.update(
        userId: UserId,
        key: Key,
    ): List<Row> =
        lock.withLock {
            val current = cached?.takeIf { it.isCurrent(key) } ?: CachedRows(key, computeRows(userId, key.access, key.types))
            cached = current
            current.rows
        }

    /** Finding suggestions takes longest of the whole home screen, which doesn't wait for new ones. */
    private fun UserRows.updateInBackground(
        userId: UserId,
        key: Key,
    ) {
        if (!isUpdating.compareAndSet(false, true)) return
        scope.launch {
            try {
                update(userId, key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Couldn't update the suggestions of {}", userId, e)
            } finally {
                isUpdating.set(false)
            }
        }
    }

    /** Rows from before the user watched something. */
    private suspend fun List<Row>.withoutStarted(
        userId: UserId,
        access: ContentAccess,
    ): List<Row> {
        val newIds = discoveryQueries.findNew(filter { it.type != HomeRowType.UNFINISHED_SHOWS }.flatMap(Row::ids), userId, access)
        return map { row ->
            val ids = when (row.type) {
                HomeRowType.UNFINISHED_SHOWS -> discoveryQueries.findUnfinishedShows(userId, access, MAX_UNFINISHED_SHOWS)
                else -> row.ids.filter(newIds::contains)
            }
            Row(row.type, ids, row.genre, row.watchedId)
        }
    }

    private suspend fun computeRows(
        userId: UserId,
        access: ContentAccess,
        types: Set<HomeRowType>,
    ): List<Row> {
        val used = mutableSetOf<MetadataId>()

        /** Every title is suggested once. */
        fun MutableList<Row>.addNew(row: Row): Boolean {
            val ids = row.ids.filterNot(used::contains).take(ROW_SIZE)
            if (ids.size < MIN_ROW_SIZE) return false
            used += ids
            return add(Row(row.type, ids, row.genre, row.watchedId))
        }
        // Enough when all of the other rows have the same titles.
        val limit = ROW_SIZE * (MAX_WATCHED_ROWS + MAX_GENRE_ROWS)
        return buildList {
            if (HomeRowType.BECAUSE_YOU_WATCHED in types) {
                var count = 0
                for (id in discoveryQueries.findWatchedTitles(userId, access, MAX_WATCHED_TITLES)) {
                    val similar = discoveryQueries.findSimilarTitles(id, userId, access, limit)
                    if (addNew(Row(HomeRowType.BECAUSE_YOU_WATCHED, similar, watchedId = id))) count++
                    if (count == MAX_WATCHED_ROWS) break
                }
            }
            if (HomeRowType.GENRE_FAVORITES in types) {
                discoveryQueries.findFavoriteGenres(userId, access, MAX_GENRE_ROWS).forEach { genre ->
                    val titles = discoveryQueries.findBestRatedTitles(genre, userId, access, limit)
                    addNew(Row(HomeRowType.GENRE_FAVORITES, titles, genre = genre.name))
                }
            }
            if (HomeRowType.UNFINISHED_SHOWS in types) {
                add(Row(HomeRowType.UNFINISHED_SHOWS, discoveryQueries.findUnfinishedShows(userId, access, MAX_UNFINISHED_SHOWS)))
            }
        }
    }
}

private val WatchlistItem.title: String? get() = movie?.title ?: tvShow?.name
