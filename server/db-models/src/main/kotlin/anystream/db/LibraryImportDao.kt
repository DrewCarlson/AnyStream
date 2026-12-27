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

import anystream.db.tables.records.LibraryImportCheckRecord
import anystream.db.tables.records.LibraryImportRecord
import anystream.db.tables.references.LIBRARY_IMPORT
import anystream.db.tables.references.LIBRARY_IMPORT_CHECK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_COLLECTION
import anystream.db.tables.references.METADATA_COLLECTION_ITEM
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.DownloadClientId
import anystream.models.LibraryId
import anystream.models.LibraryImportCheckRow
import anystream.models.LibraryImportRow
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine

/** How imported files are named. Nothing is imported into a library that isn't in here. */
@SingleIn(ServerScope::class)
@Inject
class LibraryImportDao(
    private val db: DSLContext,
) {
    suspend fun findAll(): List<LibraryImportRow> = db.selectFrom(LIBRARY_IMPORT).awaitInto()

    suspend fun find(libraryId: LibraryId): LibraryImportRow? =
        db.selectFrom(LIBRARY_IMPORT).where(LIBRARY_IMPORT.LIBRARY_ID.eq(libraryId)).awaitFirstOrNullInto()

    suspend fun save(import: LibraryImportRow) {
        val record = LibraryImportRecord(import)
        db
            .insertInto(LIBRARY_IMPORT)
            .set(record)
            .onConflict(LIBRARY_IMPORT.LIBRARY_ID)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /** Nothing is imported into the library anymore. */
    suspend fun delete(libraryId: LibraryId): Boolean =
        db.deleteFrom(LIBRARY_IMPORT).where(LIBRARY_IMPORT.LIBRARY_ID.eq(libraryId)).awaitFirstOrNull() == 1

    /** The name of the movies that this one belongs to, which can be part of its path. */
    suspend fun findCollectionName(movieId: MetadataId): String? =
        db
            .select(METADATA_COLLECTION.NAME)
            .from(METADATA_COLLECTION)
            .join(METADATA_COLLECTION_ITEM)
            .on(METADATA_COLLECTION_ITEM.COLLECTION_ID.eq(METADATA_COLLECTION.ID))
            .join(METADATA)
            .on(METADATA.REMOTE_ID.eq(METADATA_COLLECTION_ITEM.REMOTE_ID))
            .where(METADATA.ID.eq(movieId))
            .orderBy(METADATA_COLLECTION.NAME)
            .limit(1)
            .awaitFirstOrNull()
            ?.value1()

    suspend fun findChecks(): List<LibraryImportCheckRow> = db.selectFrom(LIBRARY_IMPORT_CHECK).awaitInto()

    /** Replaces what was known for the client. */
    suspend fun saveChecks(
        clientId: DownloadClientId,
        checks: List<LibraryImportCheckRow>,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.deleteFrom(LIBRARY_IMPORT_CHECK).where(LIBRARY_IMPORT_CHECK.CLIENT_ID.eq(clientId)).awaitFirstOrNull()
            checks.forEach {
                tx.insertInto(LIBRARY_IMPORT_CHECK).set(LibraryImportCheckRecord(it.copy(clientId = clientId))).awaitFirstOrNull()
            }
        }
    }
}
