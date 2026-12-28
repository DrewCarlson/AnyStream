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

import anystream.db.tables.records.ImportRecordRecord
import anystream.db.tables.records.ImportSourceRecord
import anystream.db.tables.references.IMPORT_RECORD
import anystream.db.tables.references.IMPORT_SOURCE
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.ImportSourceId
import anystream.models.ImportSourceRow
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

/** Other programs that something was taken over from, and what it was. */
@SingleIn(ServerScope::class)
@Inject
class ImportSourceDao(
    private val db: DSLContext,
) {
    /** The oldest first. */
    suspend fun findAll(): List<ImportSourceRow> = db.selectFrom(IMPORT_SOURCE).orderBy(IMPORT_SOURCE.CREATED_AT).awaitInto()

    suspend fun find(id: ImportSourceId): ImportSourceRow? =
        db.selectFrom(IMPORT_SOURCE).where(IMPORT_SOURCE.ID.eq(id)).awaitFirstOrNullInto()

    suspend fun find(
        program: ImportProgram,
        address: String,
    ): ImportSourceRow? =
        db
            .selectFrom(IMPORT_SOURCE)
            .where(IMPORT_SOURCE.PROGRAM.eq(program), IMPORT_SOURCE.ADDRESS.eq(address))
            .awaitFirstOrNullInto()

    /** Adds or replaces it. */
    suspend fun save(source: ImportSourceRow) {
        val record = ImportSourceRecord(source)
        db
            .insertInto(IMPORT_SOURCE)
            .set(record)
            .onConflict(IMPORT_SOURCE.ID)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /** Returns false when it doesn't exist or still takes care of titles. What was taken over stays. */
    suspend fun delete(id: ImportSourceId): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (tx.fetchCountAsync(WANTED_VERSION, WANTED_VERSION.MANAGED_BY.eq(id)) > 0) return@transactionCoroutine false
            tx.deleteFrom(IMPORT_SOURCE).where(IMPORT_SOURCE.ID.eq(id)).awaitFirstOrNull() == 1
        }

    suspend fun findRecords(id: ImportSourceId): List<ImportRecordRow> =
        db.selectFrom(IMPORT_RECORD).where(IMPORT_RECORD.SOURCE_ID.eq(id)).awaitInto()

    /** Adds or replaces them, in one transaction. */
    suspend fun saveRecords(records: Collection<ImportRecordRow>) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            records.forEach {
                val record = ImportRecordRecord(it)
                tx
                    .insertInto(IMPORT_RECORD)
                    .set(record)
                    .onConflict(IMPORT_RECORD.SOURCE_ID, IMPORT_RECORD.KIND, IMPORT_RECORD.REMOTE_KEY)
                    .doUpdate()
                    .set(record)
                    .awaitFirstOrNull()
            }
        }
    }

    /** What the program still takes care of. */
    suspend fun findManaged(id: ImportSourceId): List<WantedVersionRow> =
        db.selectFrom(WANTED_VERSION).where(WANTED_VERSION.MANAGED_BY.eq(id)).awaitInto()

    /**
     * From now on, the server takes care of everything that the program did.
     *
     * @param items what follows from it for them, saved in the same transaction.
     */
    suspend fun handOver(
        id: ImportSourceId,
        at: Instant,
        items: Collection<WantedItemRow>,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .update(WANTED_VERSION)
                .setNull(WANTED_VERSION.MANAGED_BY)
                .where(WANTED_VERSION.MANAGED_BY.eq(id))
                .awaitFirstOrNull()
            items.forEach { tx.saveItem(it) }
            tx
                .update(IMPORT_SOURCE)
                .set(IMPORT_SOURCE.HANDED_OVER_AT, at)
                .where(IMPORT_SOURCE.ID.eq(id))
                .awaitFirstOrNull()
        }
    }

    /** The program takes care of the versions again that were taken over from it. */
    suspend fun handBack(id: ImportSourceId) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val versionIds = select(IMPORT_RECORD.LOCAL_ID)
                .from(IMPORT_RECORD)
                .where(IMPORT_RECORD.SOURCE_ID.eq(id), IMPORT_RECORD.KIND.`in`(ImportRecordKind.MOVIE, ImportRecordKind.SHOW))
            tx
                .update(WANTED_VERSION)
                .set(WANTED_VERSION.MANAGED_BY, id)
                .where(WANTED_VERSION.ID.coerce(String::class.java).`in`(versionIds))
                .awaitFirstOrNull()
            tx
                .update(IMPORT_SOURCE)
                .setNull(IMPORT_SOURCE.HANDED_OVER_AT)
                .where(IMPORT_SOURCE.ID.eq(id))
                .awaitFirstOrNull()
        }
    }
}
