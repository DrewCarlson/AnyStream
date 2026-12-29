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

import anystream.db.tables.records.ActivityHistoryItemRecord
import anystream.db.tables.records.ActivityHistoryRecord
import anystream.db.tables.references.ACTIVITY_HISTORY
import anystream.db.tables.references.ACTIVITY_HISTORY_ITEM
import anystream.di.ServerScope
import anystream.models.ProblemCode
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.case_
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.max
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private val KEPT_FOR = 30.days
private const val MAX_ENTRIES = 200

/** Of each entry, those that failed are kept rather than others. */
const val MAX_ACTIVITY_ITEMS = 250
private const val INSERTED_AT_ONCE = 50

/** The work that the server has finished, for a limited time. */
@SingleIn(ServerScope::class)
@Inject
class ActivityHistoryDao(
    private val db: DSLContext,
) {
    /**
     * Adds [entry] with its [items] and forgets the oldest ones.
     *
     * @param replacedId of an entry that is part of the new one.
     * @return the id of the new entry.
     */
    suspend fun add(
        entry: ActivityHistoryEntry,
        replacedId: Long? = null,
        items: List<ActivityItem> = emptyList(),
    ): Long =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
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
            if (replacedId != null) {
                tx
                    .update(ACTIVITY_HISTORY_ITEM)
                    .set(ACTIVITY_HISTORY_ITEM.HISTORY_ID, id.toInt())
                    .where(ACTIVITY_HISTORY_ITEM.HISTORY_ID.eq(replacedId.toInt()))
                    .awaitFirstOrNull()
                tx.deleteFrom(ACTIVITY_HISTORY).where(ACTIVITY_HISTORY.ID.eq(replacedId.toInt())).awaitFirstOrNull()
            }
            if (items.isNotEmpty()) tx.addItems(id.toInt(), items)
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
            .let { entries -> addItemsTo(entries) }

    /** Those that failed first, then the newest. */
    suspend fun findItems(id: Long): List<ActivityItem> =
        db
            .selectFrom(ACTIVITY_HISTORY_ITEM)
            .where(ACTIVITY_HISTORY_ITEM.HISTORY_ID.eq(id.toInt()))
            .orderBy(FAILED_FIRST, ACTIVITY_HISTORY_ITEM.FINISHED_AT.desc(), ACTIVITY_HISTORY_ITEM.ID.desc())
            .fetchAsync()
            .await()
            .map { it.toItem() }

    private suspend fun addItemsTo(entries: List<ActivityHistoryEntry>): List<ActivityHistoryEntry> {
        val counts = db
            .select(ACTIVITY_HISTORY_ITEM.HISTORY_ID, count(), max(ACTIVITY_HISTORY_ITEM.ID))
            .from(ACTIVITY_HISTORY_ITEM)
            .where(ACTIVITY_HISTORY_ITEM.HISTORY_ID.`in`(entries.map { it.id.toInt() }))
            .groupBy(ACTIVITY_HISTORY_ITEM.HISTORY_ID)
            .fetchAsync()
            .await()
            .associate { (historyId, count, itemId) -> historyId!!.toLong() to (count to itemId) }
        val single = db
            .selectFrom(ACTIVITY_HISTORY_ITEM)
            .where(ACTIVITY_HISTORY_ITEM.ID.`in`(counts.values.filter { (count) -> count == 1 }.map { (_, itemId) -> itemId }))
            .fetchAsync()
            .await()
            .associate { it.historyId.toLong() to it.toItem() }
        return entries.map { it.copy(itemCount = counts[it.id]?.first ?: 0, item = single[it.id]) }
    }

    private suspend fun DSLContext.addItems(
        historyId: Int,
        items: List<ActivityItem>,
    ) {
        val isOfEntry = ACTIVITY_HISTORY_ITEM.HISTORY_ID.eq(historyId)
        val records = items.map { item ->
            ActivityHistoryItemRecord(
                historyId = historyId,
                title = item.title,
                detail = item.detail,
                fileName = item.fileName,
                mediaKind = item.mediaKind,
                libraryName = item.libraryName,
                state = (item.state ?: ActivityItemState.DONE).name,
                problem = item.problem?.name,
                message = item.message,
                finishedAt = (item.finishedAt ?: Clock.System.now()).toEpochMilliseconds(),
            )
        }
        records.chunked(INSERTED_AT_ONCE).forEach { insertInto(ACTIVITY_HISTORY_ITEM).set(it).awaitFirstOrNull() }
        // A title can be processed several times, which is one item.
        val other = ACTIVITY_HISTORY_ITEM.`as`("other")
        val isRepeated = exists(
            selectOne()
                .from(other)
                .where(
                    other.HISTORY_ID.eq(historyId),
                    other.ID.gt(ACTIVITY_HISTORY_ITEM.ID),
                    other.TITLE.eq(ACTIVITY_HISTORY_ITEM.TITLE),
                    other.DETAIL.isNotDistinctFrom(ACTIVITY_HISTORY_ITEM.DETAIL),
                    other.FILE_NAME.isNotDistinctFrom(ACTIVITY_HISTORY_ITEM.FILE_NAME),
                    other.LIBRARY_NAME.isNotDistinctFrom(ACTIVITY_HISTORY_ITEM.LIBRARY_NAME),
                ),
        )
        deleteFrom(ACTIVITY_HISTORY_ITEM).where(isOfEntry, isRepeated).awaitFirstOrNull()
        val kept = select(ACTIVITY_HISTORY_ITEM.ID)
            .from(ACTIVITY_HISTORY_ITEM)
            .where(isOfEntry)
            .orderBy(FAILED_FIRST, ACTIVITY_HISTORY_ITEM.FINISHED_AT.desc(), ACTIVITY_HISTORY_ITEM.ID.desc())
            .limit(MAX_ACTIVITY_ITEMS)
        deleteFrom(ACTIVITY_HISTORY_ITEM).where(isOfEntry, ACTIVITY_HISTORY_ITEM.ID.notIn(kept)).awaitFirstOrNull()
    }

    private fun ActivityHistoryItemRecord.toItem() =
        ActivityItem(
            title = title,
            detail = detail,
            fileName = fileName,
            mediaKind = mediaKind,
            libraryName = libraryName,
            state = ActivityItemState.entries.find { it.name == state },
            problem = ProblemCode.entries.find { it.name == problem },
            message = message,
            finishedAt = Instant.fromEpochMilliseconds(finishedAt),
        )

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

private val FAILED_FIRST = case_(ACTIVITY_HISTORY_ITEM.STATE).`when`(ActivityItemState.FAILED.name, 0).else_(1)
