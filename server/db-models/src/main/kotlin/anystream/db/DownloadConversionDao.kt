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

import anystream.db.tables.records.DownloadConversionRecord
import anystream.db.tables.references.DOWNLOAD_CONVERSION
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.UserId
import anystream.models.VideoQuality
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.reactive.awaitSingle
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.name
import org.jooq.impl.DSL.not
import org.jooq.impl.DSL.sum
import org.jooq.impl.DSL.table
import org.jooq.impl.SQLDataType
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock
import kotlin.time.Instant

/** A file that is converted for a download. It waits in the queue until it has [sizeBytes] or a [problem]. */
data class DownloadConversionOrder(
    val id: Int,
    val userId: UserId,
    val orderId: String,
    val mediaLinkId: MediaLinkId,
    /** Of the original. */
    val fileVersion: String,
    val quality: VideoQuality,
    val sizeBytes: Long? = null,
    val problem: String? = null,
)

@SingleIn(ServerScope::class)
@Inject
class DownloadConversionDao(
    private val db: DSLContext,
) {
    /** Another order with the same id is replaced, unless it is the same request and still waits. */
    suspend fun insert(
        userId: UserId,
        orderId: String,
        mediaLinkId: MediaLinkId,
        fileVersion: String,
        quality: VideoQuality,
        usedAt: Instant = Clock.System.now(),
    ): DownloadConversionOrder =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isRepeated = isQueued()
                .and(DOWNLOAD_CONVERSION.MEDIA_LINK_ID.eq(mediaLinkId))
                .and(DOWNLOAD_CONVERSION.FILE_VERSION.eq(fileVersion))
                .and(DOWNLOAD_CONVERSION.HEIGHT.eq(quality.height))
                .and(DOWNLOAD_CONVERSION.BITRATE.eq(quality.bitrate))
            tx.deleteFrom(DOWNLOAD_CONVERSION).where(isOrder(userId, orderId), not(isRepeated)).awaitFirstOrNull()
            tx.find(isOrder(userId, orderId))?.let { return@transactionCoroutine it }
            tx
                .insertInto(DOWNLOAD_CONVERSION)
                .set(DOWNLOAD_CONVERSION.ID, tx.createId(usedAt))
                .set(DOWNLOAD_CONVERSION.USER_ID, userId)
                .set(DOWNLOAD_CONVERSION.ORDER_ID, orderId)
                .set(DOWNLOAD_CONVERSION.MEDIA_LINK_ID, mediaLinkId)
                .set(DOWNLOAD_CONVERSION.FILE_VERSION, fileVersion)
                .set(DOWNLOAD_CONVERSION.HEIGHT, quality.height)
                .set(DOWNLOAD_CONVERSION.BITRATE, quality.bitrate)
                .set(DOWNLOAD_CONVERSION.USED_AT, usedAt)
                .awaitFirstOrNull()
            checkNotNull(tx.find(isOrder(userId, orderId)))
        }

    /** Contains the time, as the database doesn't know the last ids any more after a backup was restored. */
    private suspend fun DSLContext.createId(now: Instant): Int {
        val lastId = select(field(name("seq"), SQLDataType.INTEGER))
            .from(table(name("sqlite_sequence")))
            .where(field(name("name"), SQLDataType.VARCHAR).eq(DOWNLOAD_CONVERSION.name))
            .awaitFirstOrNull()
            ?.value1() ?: 0
        return maxOf(lastId + 1, now.epochSeconds.toInt())
    }

    suspend fun find(
        userId: UserId,
        orderId: String,
    ): DownloadConversionOrder? = db.find(isOrder(userId, orderId))

    suspend fun find(id: Int): DownloadConversionOrder? = db.find(DOWNLOAD_CONVERSION.ID.eq(id))

    private suspend fun DSLContext.find(condition: Condition): DownloadConversionOrder? =
        this
            .selectFrom(DOWNLOAD_CONVERSION)
            .where(condition)
            .awaitFirstOrNull()
            ?.toOrder()

    /** The next one in the queue after [lastId] with the path of its original, which isn't missing. */
    suspend fun findNext(lastId: Int): Pair<DownloadConversionOrder, String>? =
        db
            .select(DOWNLOAD_CONVERSION, MEDIA_LINK.FILE_PATH)
            .from(DOWNLOAD_CONVERSION)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(DOWNLOAD_CONVERSION.MEDIA_LINK_ID))
            .where(isQueued(), DOWNLOAD_CONVERSION.ID.gt(lastId), MEDIA_LINK.FILE_PATH.isNotNull, isPresent())
            .orderBy(DOWNLOAD_CONVERSION.ID)
            .limit(1)
            .awaitFirstOrNull()
            ?.let { (order, filePath) -> order.toOrder() to filePath!! }

    /** Those in the queue after [lastId] whose original isn't missing. */
    suspend fun findQueuedIds(lastId: Int = 0): Set<Int> =
        db
            .select(DOWNLOAD_CONVERSION.ID)
            .from(DOWNLOAD_CONVERSION)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(DOWNLOAD_CONVERSION.MEDIA_LINK_ID))
            .where(isQueued(), DOWNLOAD_CONVERSION.ID.gt(lastId), MEDIA_LINK.FILE_PATH.isNotNull, isPresent())
            .fetchAsync()
            .await()
            .mapTo(mutableSetOf()) { (id) -> id!! }

    suspend fun countQueued(userId: UserId): Int =
        db.fetchCountAsync(DOWNLOAD_CONVERSION, isQueued().and(DOWNLOAD_CONVERSION.USER_ID.eq(userId)))

    /** @return false when it was deleted meanwhile. */
    suspend fun markReady(
        id: Int,
        sizeBytes: Long,
    ): Boolean =
        db
            .update(DOWNLOAD_CONVERSION)
            .set(DOWNLOAD_CONVERSION.SIZE_BYTES, sizeBytes)
            .where(DOWNLOAD_CONVERSION.ID.eq(id))
            .awaitFirstOrNull() == 1

    suspend fun markFailed(
        id: Int,
        problem: String,
    ) {
        db
            .update(DOWNLOAD_CONVERSION)
            .set(DOWNLOAD_CONVERSION.PROBLEM, problem)
            .where(DOWNLOAD_CONVERSION.ID.eq(id))
            .awaitFirstOrNull()
    }

    suspend fun markUsed(
        id: Int,
        usedAt: Instant = Clock.System.now(),
    ) {
        db
            .update(DOWNLOAD_CONVERSION)
            .set(DOWNLOAD_CONVERSION.USED_AT, usedAt)
            .where(DOWNLOAD_CONVERSION.ID.eq(id))
            .awaitFirstOrNull()
    }

    suspend fun delete(
        userId: UserId,
        orderId: String,
    ): Boolean =
        db
            .deleteFrom(DOWNLOAD_CONVERSION)
            .where(isOrder(userId, orderId))
            .awaitFirstOrNull() == 1

    suspend fun delete(id: Int) {
        db.deleteFrom(DOWNLOAD_CONVERSION).where(DOWNLOAD_CONVERSION.ID.eq(id)).awaitFirstOrNull()
    }

    suspend fun deleteReady() {
        db.deleteFrom(DOWNLOAD_CONVERSION).where(DOWNLOAD_CONVERSION.SIZE_BYTES.isNotNull).awaitFirstOrNull()
    }

    suspend fun deleteUnused(before: Instant) {
        db.deleteFrom(DOWNLOAD_CONVERSION).where(DOWNLOAD_CONVERSION.USED_AT.lt(before)).awaitFirstOrNull()
    }

    suspend fun findReadyIds(): Set<Int> =
        db
            .select(DOWNLOAD_CONVERSION.ID)
            .from(DOWNLOAD_CONVERSION)
            .where(DOWNLOAD_CONVERSION.SIZE_BYTES.isNotNull)
            .fetchAsync()
            .await()
            .mapTo(mutableSetOf()) { (id) -> id!! }

    /** By all files that weren't deleted yet. */
    suspend fun fetchUsedBytes(): Long =
        db
            .select(sum(DOWNLOAD_CONVERSION.SIZE_BYTES))
            .from(DOWNLOAD_CONVERSION)
            .awaitSingle()
            .value1()
            ?.toLong() ?: 0

    private fun isOrder(
        userId: UserId,
        orderId: String,
    ): Condition = DOWNLOAD_CONVERSION.USER_ID.eq(userId).and(DOWNLOAD_CONVERSION.ORDER_ID.eq(orderId))

    private fun isQueued(): Condition = DOWNLOAD_CONVERSION.SIZE_BYTES.isNull.and(DOWNLOAD_CONVERSION.PROBLEM.isNull)

    private fun DownloadConversionRecord.toOrder() =
        DownloadConversionOrder(
            id = id!!,
            userId = userId,
            orderId = orderId,
            mediaLinkId = mediaLinkId,
            fileVersion = fileVersion,
            quality = VideoQuality(height, bitrate),
            sizeBytes = sizeBytes,
            problem = problem,
        )
}
