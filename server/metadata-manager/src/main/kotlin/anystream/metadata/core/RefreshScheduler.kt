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

import anystream.commands.CommandAcceptance
import anystream.commands.LibraryCommand
import anystream.db.LOOK_UP_BOOKS_SETTING
import anystream.db.LOOK_UP_MUSIC_SETTING
import anystream.db.SettingsDao
import anystream.db.tables.references.JOB
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.REQUESTED_LOOKUP
import anystream.di.ServerScope
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.Stage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Sink for scheduled refresh commands. Tests provide a recording stub; in
 * production the application graph wires this to the library coordinator's
 * `submit`.
 *
 * The scheduler is decoupled from `LibraryCoordinator` to keep
 * `metadata-manager` core free of a `library-manager` dependency.
 */
fun interface RefreshCommandSink {
    suspend fun submit(command: LibraryCommand): CommandAcceptance
}

/**
 * Periodically polls the `metadata` table for rows with
 * `next_refresh_at <= now()` and submits a [LibraryCommand.RefreshMetadata]
 * for each movie, show, book, album or artist through the configured [RefreshCommandSink]. The conflict policy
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
        val settings = SettingsDao(db)
        val isNew = METADATA.NEXT_REFRESH_AT.isNull
        val isRequested = isDue.or(isNew).and(METADATA.ID.`in`(DSL.select(REQUESTED_LOOKUP.METADATA_ID).from(REQUESTED_LOOKUP)))
        val looksUpBooks = settings.getBoolean(LOOK_UP_BOOKS_SETTING, default = false)
        val books = findLookups(
            conditions = listOfNotNull(isRequested, isDue.or(isNew).takeIf { looksUpBooks }),
            maxOpen = MAX_BOOKS,
            MediaKind.AUDIOBOOK,
            MediaKind.BOOK,
        )
        // The number of tracks is needed to find an album, so all of its files have to be read before.
        val isComplete = METADATA.CREATED_AT.le(Instant.fromEpochMilliseconds(nowEpochMillis) - MUSIC_DELAY)
        val looksUpMusic = settings.getBoolean(LOOK_UP_MUSIC_SETTING, default = false)
        val isMusicDue = isDue.or(isNew.and(isComplete))
        val music = findLookups(
            conditions = listOfNotNull(
                isRequested,
                METADATA.MEDIA_TYPE
                    .eq(MediaType.MUSIC_ALBUM)
                    .and(isMusicDue)
                    .takeIf { looksUpMusic },
                // Artists are found by their albums, and not only by a name that others can have.
                METADATA.MEDIA_TYPE
                    .eq(MediaType.MUSIC_ARTIST)
                    .and(isMusicDue)
                    .takeIf { looksUpMusic },
            ),
            maxOpen = MAX_MUSIC,
            MediaKind.MUSIC,
        )
        var dispatched = 0
        for ((id, type) in titles + books + music) {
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
                val acceptance = sink.submit(LibraryCommand.RefreshMetadata(target, RefreshDepth.SELF_ONLY))
                if (acceptance is CommandAcceptance.Rejected) {
                    logger.warn("The refresh of {} was rejected: {}", id, acceptance.reason)
                } else {
                    dispatched++
                }
            } catch (t: Throwable) {
                logger.warn("Scheduler submit failed for {}", id, t)
            }
        }
        return dispatched
    }

    /**
     * No more than [maxOpen] of these [kinds] are in the queue at a time, however long each one takes.
     *
     * @param conditions the first one that a title meets, the others wait for it.
     */
    private suspend fun findLookups(
        conditions: List<Condition>,
        maxOpen: Int,
        vararg kinds: MediaKind,
    ): List<Pair<MetadataId, MediaType>> {
        val isKind = METADATA.MEDIA_KIND.`in`(*kinds)
        val open = db
            .selectCount()
            .from(JOB)
            .join(METADATA)
            .on(METADATA.ID.cast(String::class.java).eq(JOB.TARGET_ID))
            .where(isKind, JOB.STAGE.eq(Stage.REFRESH_METADATA.name), JOB.STATE.`in`("PENDING", "RUNNING"))
            .fetchAsync()
            .await()
            .single()
            .value1()
        if (open >= maxOpen) return emptyList()
        return conditions.firstNotNullOfOrNull { findTitles(isKind.and(it), maxOpen - open).ifEmpty { null } }.orEmpty()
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

            // Only the id is used of a target, the kind is that of the title.
            MediaType.AUDIOBOOK, MediaType.BOOK, MediaType.MUSIC_ALBUM, MediaType.MUSIC_ARTIST -> MetadataTarget.Book(id)

            MediaType.MUSIC_TRACK -> error("$type is never refreshed on its own")
        }

    companion object {
        private val RETRY_DELAY: Duration = 1.days

        /** In the queue at the same time. Each one needs several requests, for which the others would have to wait. */
        private const val MAX_BOOKS = 5
        private const val MAX_MUSIC = 5
        private val MUSIC_DELAY: Duration = 10.minutes
    }
}
