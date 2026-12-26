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
package anystream.db

import anystream.db.tables.records.ActivityHistoryRecord
import anystream.db.tables.references.ACTIVITY_HISTORY
import anystream.di.ServerScope
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private val KEPT_FOR = 30.days
private const val MAX_ENTRIES = 200

/** The work that the server has finished, for a limited time. */
@SingleIn(ServerScope::class)
@Inject
class ActivityHistoryDao(
    private val db: DSLContext,
) {
    /**
     * Adds [entry] and forgets the oldest ones.
     *
     * @param replacedId of an entry that is part of the new one.
     * @return the id of the new entry.
     */
    suspend fun add(
        entry: ActivityHistoryEntry,
        replacedId: Long? = null,
    ): Long =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (replacedId != null) {
                tx.deleteFrom(ACTIVITY_HISTORY).where(ACTIVITY_HISTORY.ID.eq(replacedId.toInt())).awaitFirstOrNull()
            }
            val id = tx
                .insertInto(ACTIVITY_HISTORY)
                .set(ACTIVITY_HISTORY.KIND, (entry.kind ?: ActivityKind.SERVER_TASK).name)
                .set(ACTIVITY_HISTORY.NAME, entry.name)
                .set(ACTIVITY_HISTORY.LIBRARY_NAME, entry.libraryName)
                .set(ACTIVITY_HISTORY.RESULT, (entry.result ?: ActivityResult.DONE).name)
                .set(ACTIVITY_HISTORY.DONE, entry.done)
                .set(ACTIVITY_HISTORY.ADDED, entry.added)
                .set(ACTIVITY_HISTORY.UPDATED, entry.updated)
                .set(ACTIVITY_HISTORY.REMOVED, entry.removed)
                .set(ACTIVITY_HISTORY.FAILED, entry.failed)
                .set(ACTIVITY_HISTORY.STARTED_AT, entry.startedAt.toEpochMilliseconds())
                .set(ACTIVITY_HISTORY.FINISHED_AT, entry.finishedAt.toEpochMilliseconds())
                .returningResult(ACTIVITY_HISTORY.ID)
                .fetchAsync()
                .await()
                .single()
                .value1()!!
                .toLong()
            val newest = select(ACTIVITY_HISTORY.ID)
                .from(ACTIVITY_HISTORY)
                .orderBy(ACTIVITY_HISTORY.ID.desc())
                .limit(MAX_ENTRIES)
            tx
                .deleteFrom(ACTIVITY_HISTORY)
                .where(
                    ACTIVITY_HISTORY.FINISHED_AT
                        .lt((entry.finishedAt - KEPT_FOR).toEpochMilliseconds())
                        .or(ACTIVITY_HISTORY.ID.notIn(newest)),
                ).awaitFirstOrNull()
            id
        }

    /** The newest first, only those [before] an id if there is one. */
    suspend fun find(
        limit: Int,
        before: Long? = null,
    ): List<ActivityHistoryEntry> =
        db
            .selectFrom(ACTIVITY_HISTORY)
            .where(before?.let { ACTIVITY_HISTORY.ID.lt(it.toInt()) } ?: noCondition())
            .orderBy(ACTIVITY_HISTORY.ID.desc())
            .limit(limit)
            .fetchAsync()
            .await()
            .map { it.toEntry() }

    private fun ActivityHistoryRecord.toEntry() =
        ActivityHistoryEntry(
            id = id!!.toLong(),
            kind = ActivityKind.entries.find { it.name == kind },
            name = name,
            libraryName = libraryName,
            result = ActivityResult.entries.find { it.name == result },
            done = done ?: 0,
            added = added ?: 0,
            updated = updated ?: 0,
            removed = removed ?: 0,
            failed = failed ?: 0,
            startedAt = Instant.fromEpochMilliseconds(startedAt),
            finishedAt = Instant.fromEpochMilliseconds(finishedAt),
        )
}
