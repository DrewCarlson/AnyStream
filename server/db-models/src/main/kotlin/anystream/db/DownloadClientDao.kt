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

import anystream.db.tables.records.DownloadClientRecord
import anystream.db.tables.references.DOWNLOAD_CLIENT
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadProtocol
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine

/** The settings of the download clients. Their secrets are encrypted here. */
@SingleIn(ServerScope::class)
@Inject
class DownloadClientDao(
    private val db: DSLContext,
) {
    suspend fun findAll(): List<DownloadClientRow> =
        db.selectFrom(DOWNLOAD_CLIENT).awaitInto<DownloadClientRow>().sortedBy(DownloadClientRow::createdAt)

    suspend fun find(id: DownloadClientId): DownloadClientRow? =
        db.selectFrom(DOWNLOAD_CLIENT).where(DOWNLOAD_CLIENT.ID.eq(id)).awaitFirstOrNullInto()

    /** The one that new downloads of this kind go to. */
    suspend fun findEnabled(protocol: DownloadProtocol): DownloadClientRow? =
        db
            .selectFrom(DOWNLOAD_CLIENT)
            .where(DOWNLOAD_CLIENT.PROTOCOL.eq(protocol), DOWNLOAD_CLIENT.IS_ENABLED.eq(true))
            .awaitFirstOrNullInto()

    /** Adds or replaces it. When it's enabled, the others with the same protocol are turned off. */
    suspend fun save(client: DownloadClientRow) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (client.isEnabled) {
                tx
                    .update(DOWNLOAD_CLIENT)
                    .set(DOWNLOAD_CLIENT.IS_ENABLED, false)
                    .where(DOWNLOAD_CLIENT.PROTOCOL.eq(client.protocol), DOWNLOAD_CLIENT.ID.ne(client.id))
                    .awaitFirstOrNull()
            }
            val record = DownloadClientRecord(client)
            // Not an upsert: that reports a second enabled client as a conflict of the index and not of the id.
            val updated = tx
                .update(DOWNLOAD_CLIENT)
                .set(record)
                .where(DOWNLOAD_CLIENT.ID.eq(client.id))
                .awaitFirstOrNull()
            if (updated != 1) tx.insertInto(DOWNLOAD_CLIENT).set(record).awaitFirstOrNull()
        }
    }

    /** Its downloads stay in the history. Returns false when it doesn't exist. */
    suspend fun delete(id: DownloadClientId): Boolean =
        db
            .deleteFrom(DOWNLOAD_CLIENT)
            .where(DOWNLOAD_CLIENT.ID.eq(id))
            .awaitFirstOrNull() == 1
}
