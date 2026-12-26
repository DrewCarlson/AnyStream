/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.db

import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.MediaType
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Some choices depend on the time, see [LibraryFilters.addedWithin]. */
private val MAX_AGE = 10.minutes

/** Others can read what a transaction has written only after it ends. */
private val MAX_TRANSACTION_TIME = 5.seconds

private const val MAX_ENTRIES = 200

/** Everything that [MetadataDao.findLibraryFilters] reads. */
private val TITLE_TABLES =
    Regex("\\b(metadata|metadata_genre|book_title|tag|media_link|directory|library|stream_encoding)\\b", RegexOption.IGNORE_CASE)
private val READING = Regex("[\\s(]*(select|with)\\b", RegexOption.IGNORE_CASE)

/** Notices each statement that can change the filters of a library. */
@SingleIn(ServerScope::class)
@Inject
class TitleChanges(
    internal val timeSource: TimeSource = TimeSource.Monotonic,
) : ExecuteListener {
    private val count = AtomicLong()

    /** Another one after each change. */
    val version: Long get() = count.get()

    @Volatile
    private var lastChange: TimeMark? = null

    /** Whether the last change can be read by now. */
    val isSettled: Boolean get() = lastChange.let { it == null || it.elapsedNow() > MAX_TRANSACTION_TIME }

    override fun executeEnd(ctx: ExecuteContext) {
        if (listOfNotNull(ctx.sql(), *ctx.batchSQL()).none(::isChange)) return
        lastChange = timeSource.markNow()
        count.incrementAndGet()
    }

    private fun isChange(sql: String): Boolean = !READING.matchesAt(sql, 0) && TITLE_TABLES.containsMatchIn(sql)
}

/** Keeps the filters of the libraries until a title or file changes, separately for all who can't see the same titles. */
@SingleIn(ServerScope::class)
@Inject
class LibraryFilterCache(
    private val metadataDao: MetadataDao,
    private val changes: TitleChanges,
) {
    private data class Key(
        val type: MediaType,
        val libraryId: LibraryId,
        val access: ContentAccess,
    )

    private class Entry(
        val filters: LibraryFilters,
        val version: Long,
        val time: TimeMark,
    )

    private val entries = ConcurrentHashMap<Key, Entry>()

    suspend fun find(
        type: MediaType,
        libraryId: LibraryId,
        access: ContentAccess,
    ): LibraryFilters {
        val key = Key(type, libraryId, access)
        val version = changes.version
        entries[key]?.takeIf { it.version == version && it.time.elapsedNow() < MAX_AGE }?.let { return it.filters }
        val isSettled = changes.isSettled
        val filters = metadataDao.findLibraryFilters(type, libraryId, access)
        if (isSettled) {
            if (entries.size >= MAX_ENTRIES) entries.clear()
            entries[key] = Entry(filters, version, changes.timeSource.markNow())
        }
        return filters
    }
}
