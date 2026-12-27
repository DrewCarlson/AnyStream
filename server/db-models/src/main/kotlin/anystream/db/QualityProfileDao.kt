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

import anystream.db.tables.records.QualityProfileRecord
import anystream.db.tables.references.QUALITY_PROFILE
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.selectOne
import org.jooq.kotlin.coroutines.transactionCoroutine

@SingleIn(ServerScope::class)
@Inject
class QualityProfileDao(
    private val db: DSLContext,
) {
    suspend fun findAll(): List<QualityProfileRow> = db.selectFrom(QUALITY_PROFILE).orderBy(QUALITY_PROFILE.ID).awaitInto()

    suspend fun find(id: QualityProfileId): QualityProfileRow? =
        db.selectFrom(QUALITY_PROFILE).where(QUALITY_PROFILE.ID.eq(id)).awaitFirstOrNullInto()

    suspend fun findDefault(): QualityProfileRow? =
        db.selectFrom(QUALITY_PROFILE).where(QUALITY_PROFILE.IS_DEFAULT.eq(true)).awaitFirstOrNullInto()

    /** Adds or replaces it. When it's the default, no other one is anymore. */
    suspend fun save(profile: QualityProfileRow) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (profile.isDefault) {
                tx
                    .update(QUALITY_PROFILE)
                    .set(QUALITY_PROFILE.IS_DEFAULT, false)
                    .where(QUALITY_PROFILE.ID.ne(profile.id))
                    .awaitFirstOrNull()
            }
            val record = QualityProfileRecord(profile)
            val updated = tx
                .update(QUALITY_PROFILE)
                .set(record)
                .where(QUALITY_PROFILE.ID.eq(profile.id))
                .awaitFirstOrNull()
            if (updated != 1) tx.insertInto(QUALITY_PROFILE).set(record).awaitFirstOrNull()
        }
    }

    /** Returns false when it doesn't exist, is the default or is used by a title. */
    suspend fun delete(id: QualityProfileId): Boolean =
        db
            .deleteFrom(QUALITY_PROFILE)
            .where(QUALITY_PROFILE.ID.eq(id), QUALITY_PROFILE.IS_DEFAULT.eq(false))
            .and(notExists(selectOne().from(WANTED_VERSION).where(WANTED_VERSION.QUALITY_PROFILE_ID.eq(id))))
            .awaitFirstOrNull() == 1
}
