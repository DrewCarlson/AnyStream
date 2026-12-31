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

import anystream.db.tables.records.SeasonGroupRecord
import anystream.db.tables.references.SEASON_GROUP
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.SeasonGroupRow
import anystream.models.WantedVersionId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext

/** The release group that is preferred for each season of a wanted version, in each order of its episodes. They go with their version. */
@SingleIn(ServerScope::class)
@Inject
class SeasonGroupDao(
    private val db: DSLContext,
) {
    suspend fun findAll(versionIds: Collection<WantedVersionId>): List<SeasonGroupRow> =
        versionIds.distinct().chunked(WANTED_QUERY_IDS).flatMap { ids ->
            db.selectFrom(SEASON_GROUP).where(SEASON_GROUP.VERSION_ID.`in`(ids)).awaitInto<SeasonGroupRow>()
        }

    /** Adds or replaces what a person has chosen. */
    suspend fun choose(group: SeasonGroupRow) {
        val record = SeasonGroupRecord(group)
        db
            .insertInto(SEASON_GROUP)
            .set(record)
            .onConflict(SEASON_GROUP.VERSION_ID, SEASON_GROUP.SEASON, SEASON_GROUP.EPISODE_ORDER)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /** Adds or replaces what the server has learned, unless a person has chosen something since then. */
    suspend fun learn(groups: Collection<SeasonGroupRow>) {
        if (groups.isEmpty()) return
        db.transactionCoroutine { configuration ->
            groups.forEach { group ->
                val record = SeasonGroupRecord(group)
                configuration
                    .dsl()
                    .insertInto(SEASON_GROUP)
                    .set(record)
                    .onConflict(SEASON_GROUP.VERSION_ID, SEASON_GROUP.SEASON, SEASON_GROUP.EPISODE_ORDER)
                    .doUpdate()
                    .set(record)
                    .where(SEASON_GROUP.IS_CHOSEN.isFalse, SEASON_GROUP.UPDATED_AT.le(group.updatedAt))
                    .awaitFirstOrNull()
            }
        }
    }
}
