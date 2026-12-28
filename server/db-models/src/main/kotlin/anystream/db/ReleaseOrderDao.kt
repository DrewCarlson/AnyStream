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

import anystream.db.tables.records.ReleaseOrderRecord
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.RELEASE_ORDER
import anystream.db.tables.references.WANTED_TITLE
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.Namesake
import anystream.models.ReleaseOrderRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine

/** How sites count the episodes of wanted shows. It goes with the show. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseOrderDao(
    private val db: DSLContext,
) {
    /** Null when it was never loaded. */
    suspend fun find(showId: MetadataId): ReleaseOrderRow? =
        db.selectFrom(RELEASE_ORDER).where(RELEASE_ORDER.METADATA_ID.eq(showId)).awaitFirstOrNullInto()

    /**
     * Adds or replaces it.
     *
     * @return false when the show isn't wanted.
     */
    suspend fun save(order: ReleaseOrderRow): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (tx.fetchCountAsync(WANTED_TITLE, WANTED_TITLE.METADATA_ID.eq(order.metadataId)) == 0) return@transactionCoroutine false
            val record = ReleaseOrderRecord(order)
            tx
                .insertInto(RELEASE_ORDER)
                .set(record)
                .onConflict(RELEASE_ORDER.METADATA_ID)
                .doUpdate()
                .set(record)
                .awaitFirstOrNull()
            true
        }

    /**
     * Whether sites have another show with the same name. It can be found later, but doesn't go away again by itself, and what a
     * person has said about it stays.
     *
     * @return whether it has changed.
     */
    suspend fun saveNamesake(
        showId: MetadataId,
        namesake: Namesake,
    ): Boolean {
        val isUnknown = WANTED_TITLE.NAMESAKE.isNull
        val canChange = if (namesake == Namesake.FOUND) isUnknown.or(WANTED_TITLE.NAMESAKE.eq(Namesake.NONE)) else isUnknown
        return db
            .update(WANTED_TITLE)
            .set(WANTED_TITLE.NAMESAKE, namesake)
            .where(WANTED_TITLE.METADATA_ID.eq(showId), canChange)
            .awaitFirstOrNull() == 1
    }

    /** The monitored shows of which something isn't known that decides about their releases. */
    suspend fun findUnchecked(): List<MetadataId> =
        db
            .select(WANTED_TITLE.METADATA_ID)
            .from(WANTED_TITLE)
            .join(METADATA)
            .on(METADATA.ID.eq(WANTED_TITLE.METADATA_ID))
            .where(
                METADATA.MEDIA_TYPE.eq(MediaType.TV_SHOW),
                WANTED_TITLE.NAMESAKE.isNull.or(
                    WANTED_TITLE.METADATA_ID.notIn(select(RELEASE_ORDER.METADATA_ID).from(RELEASE_ORDER)),
                ),
                WANTED_TITLE.METADATA_ID.`in`(
                    select(WANTED_VERSION.METADATA_ID)
                        .from(WANTED_VERSION)
                        .where(WANTED_VERSION.IS_MONITORED.isTrue, WANTED_VERSION.MANAGED_BY.isNull),
                ),
            ).orderBy(WANTED_TITLE.ADDED_AT, WANTED_TITLE.METADATA_ID)
            .awaitInto()
}
