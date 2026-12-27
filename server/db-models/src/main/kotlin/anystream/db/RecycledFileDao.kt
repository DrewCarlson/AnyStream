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

import anystream.db.tables.records.RecycledFileRecord
import anystream.db.tables.references.ACQUISITION_EVENT
import anystream.db.tables.references.ACQUISITION_FILE
import anystream.db.tables.references.ACQUISITION_REPLACED_FILE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.RECYCLED_FILE
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.RecycledFileId
import anystream.models.RecycledFileRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

/** The files in the recycle bins of the libraries. */
@SingleIn(ServerScope::class)
@Inject
class RecycledFileDao(
    private val db: DSLContext,
) {
    /** Has to be stored before the file is moved. */
    suspend fun insert(file: RecycledFileRow) {
        db.insertInto(RECYCLED_FILE).set(RecycledFileRecord(file)).awaitFirstOrNull()
    }

    suspend fun find(id: RecycledFileId): RecycledFileRow? =
        db.selectFrom(RECYCLED_FILE).where(RECYCLED_FILE.ID.eq(id)).awaitFirstOrNullInto()

    /** Those that can be restored, the newest first. Subtitles aren't listed on their own. */
    suspend fun findAll(access: ContentAccess): List<RecycledFileRow> =
        db
            .selectFrom(RECYCLED_FILE)
            .where(
                RECYCLED_FILE.MOVED_AT.isNotNull,
                RECYCLED_FILE.PARENT_ID.isNull,
                access.allowsDownload(RECYCLED_FILE.LIBRARY_ID, RECYCLED_FILE.ROOT_METADATA_ID),
            ).orderBy(RECYCLED_FILE.MOVED_AT.desc())
            .awaitInto()

    /** The subtitles that were moved together with a video. */
    suspend fun findSubtitles(id: RecycledFileId): List<RecycledFileRow> =
        db.selectFrom(RECYCLED_FILE).where(RECYCLED_FILE.PARENT_ID.eq(id)).awaitInto()

    /** The file that was imported instead, which can have another path. Null when that isn't known. */
    suspend fun findReplacement(id: RecycledFileId): MediaLinkId? =
        db
            .select(ACQUISITION_FILE.MEDIA_LINK_ID)
            .from(ACQUISITION_REPLACED_FILE)
            .join(ACQUISITION_FILE)
            .on(
                ACQUISITION_FILE.ACQUISITION_ID.eq(ACQUISITION_REPLACED_FILE.ACQUISITION_ID),
                ACQUISITION_FILE.FILE_INDEX.eq(ACQUISITION_REPLACED_FILE.FILE_INDEX),
            ).where(ACQUISITION_REPLACED_FILE.RECYCLED_ID.eq(id), ACQUISITION_FILE.MEDIA_LINK_ID.isNotNull)
            .limit(1)
            .awaitFirstOrNull()
            ?.value1()
            ?: findRestoredInstead(id)

    /**
     * After a restore, each of the two files can be the one in the bin, which only their import tells. The records keep their ids
     * in the bin.
     */
    private suspend fun findRestoredInstead(id: RecycledFileId): MediaLinkId? {
        val own = select(RECYCLED_FILE.MEDIA_LINK_ID).from(RECYCLED_FILE).where(RECYCLED_FILE.ID.eq(id))
        val old = ACQUISITION_REPLACED_FILE.MEDIA_LINK_ID
        val new = ACQUISITION_FILE.MEDIA_LINK_ID
        return db
            .select(MEDIA_LINK.ID)
            .from(ACQUISITION_REPLACED_FILE)
            .join(ACQUISITION_FILE)
            .on(
                ACQUISITION_FILE.ACQUISITION_ID.eq(ACQUISITION_REPLACED_FILE.ACQUISITION_ID),
                ACQUISITION_FILE.FILE_INDEX.eq(ACQUISITION_REPLACED_FILE.FILE_INDEX),
            ).join(MEDIA_LINK)
            .on(old.eq(own).and(MEDIA_LINK.ID.eq(new)).or(new.eq(own).and(MEDIA_LINK.ID.eq(old))))
            .where(old.ne(new))
            .orderBy(ACQUISITION_REPLACED_FILE.ACQUISITION_ID.desc())
            .limit(1)
            .awaitFirstOrNull()
            ?.value1()
    }

    /** The server stopped while it moved them. */
    suspend fun findUnfinished(): List<RecycledFileRow> = db.selectFrom(RECYCLED_FILE).where(RECYCLED_FILE.MOVED_AT.isNull).awaitInto()

    suspend fun findExpired(now: Instant): List<RecycledFileRow> =
        db.selectFrom(RECYCLED_FILE).where(RECYCLED_FILE.DELETE_AT.le(now)).awaitInto()

    suspend fun finish(
        id: RecycledFileId,
        movedAt: Instant,
        deleteAt: Instant,
    ) {
        db
            .update(RECYCLED_FILE)
            .set(RECYCLED_FILE.MOVED_AT, movedAt)
            .set(RECYCLED_FILE.DELETE_AT, deleteAt)
            .where(RECYCLED_FILE.ID.eq(id))
            .awaitFirstOrNull()
    }

    /** It was restored or deleted, so the history doesn't offer it anymore. */
    suspend fun delete(id: RecycledFileId) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .update(ACQUISITION_EVENT)
                .setNull(ACQUISITION_EVENT.RECYCLED_ID)
                .where(ACQUISITION_EVENT.RECYCLED_ID.eq(id))
                .awaitFirstOrNull()
            tx.deleteFrom(RECYCLED_FILE).where(RECYCLED_FILE.ID.eq(id)).awaitFirstOrNull()
        }
    }
}
