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
package anystream.metadata.core

import anystream.commands.LibraryCommand
import anystream.db.LOOK_UP_BOOKS_SETTING
import anystream.db.SettingsDao
import anystream.db.tables.references.METADATA
import anystream.di.ServerScope
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/**
 * Sink for scheduled refresh commands. Tests provide a recording stub; in
 * production the application graph wires this to the library coordinator's
 * `submit`.
 *
 * The scheduler is decoupled from `LibraryCoordinator` to keep
 * `metadata-manager` core free of a `library-manager` dependency.
 */
fun interface RefreshCommandSink {
    suspend fun submit(command: LibraryCommand)
}

/**
 * Periodically polls the `metadata` table for rows with
 * `next_refresh_at <= now()` and submits a [LibraryCommand.RefreshMetadata]
 * for each movie, show or book through the configured [RefreshCommandSink]. The conflict policy
 * inside the coordinator handles overlap, so re-issuing on a record that's
 * already mid-refresh just `Coalesces`.
 *
 * Plan §2.5.
 */
@SingleIn(ServerScope::class)
@Inject
class RefreshScheduler(
    private val db: DSLContext,
    private val sink: RefreshCommandSink,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Called every minute. */
    suspend fun tick(
        nowEpochMillis: Long = System.currentTimeMillis(),
        batchSize: Int = 20,
    ): Int {
        // A show is always refreshed as a whole.
        val isDue = METADATA.NEXT_REFRESH_AT.le(nowEpochMillis)
        val titles = findTitles(isDue.and(METADATA.MEDIA_KIND.notIn(MediaKind.MUSIC, MediaKind.AUDIOBOOK, MediaKind.BOOK)), batchSize)
        val books = if (SettingsDao(db).getBoolean(LOOK_UP_BOOKS_SETTING, default = false)) {
            // New ones have no time.
            val isDueBook = isDue.or(METADATA.NEXT_REFRESH_AT.isNull)
            findTitles(isDueBook.and(METADATA.MEDIA_KIND.`in`(MediaKind.AUDIOBOOK, MediaKind.BOOK)), MAX_BOOKS)
        } else {
            emptyList()
        }
        var dispatched = 0
        for ((id, type) in titles + books) {
            val target = targetFor(id, type)
            // A successful refresh sets the real time. Without one, titles that can't be refreshed
            // would be due again every minute.
            db
                .update(METADATA)
                .set(METADATA.NEXT_REFRESH_AT, nowEpochMillis + RETRY_DELAY.inWholeMilliseconds)
                .where(METADATA.ID.eq(id))
                .executeAsync()
                .await()
            try {
                sink.submit(LibraryCommand.RefreshMetadata(target, RefreshDepth.SELF_ONLY))
                dispatched++
            } catch (t: Throwable) {
                logger.warn("Scheduler submit failed for {}", id, t)
            }
        }
        return dispatched
    }

    /** The [limit] that are due the longest. */
    private suspend fun findTitles(
        condition: Condition,
        limit: Int,
    ): List<Pair<MetadataId, MediaType>> =
        db
            .select(METADATA.ID, METADATA.MEDIA_TYPE)
            .from(METADATA)
            .where(condition, METADATA.ROOT_ID.isNull)
            .orderBy(METADATA.NEXT_REFRESH_AT)
            .limit(limit)
            .fetchAsync()
            .await()
            .map { (id, type) -> id!! to type!! }

    private fun targetFor(
        id: MetadataId,
        type: MediaType,
    ): MetadataTarget =
        when (type) {
            MediaType.MOVIE -> MetadataTarget.Movie(id)
            MediaType.TV_SHOW -> MetadataTarget.Show(id)
            MediaType.TV_SEASON -> MetadataTarget.Season(id)
            MediaType.TV_EPISODE -> MetadataTarget.Episode(id)
            MediaType.AUDIOBOOK, MediaType.BOOK -> MetadataTarget.Book(id)
            else -> error("$type has no metadata provider")
        }

    companion object {
        private val RETRY_DELAY: Duration = 1.days

        /** In a minute. Each one needs several requests, for which the others would have to wait. */
        private const val MAX_BOOKS = 5
    }
}
