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

import anystream.db.tables.records.ReleaseGroupStatsRecord
import anystream.db.tables.references.RELEASE_GROUP_STATS
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ReleaseGroupStatsRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext
import kotlin.time.Duration.Companion.days

private const val QUERY_KEYS = 500

/** Many names only look like they have a group, and those don't come again. */
private const val RARE_COUNT = 5
private val RARE_KEPT_FOR = 60.days

/** What the releases of each group usually have. The keys are in lower case. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseGroupStatsDao(
    private val db: DSLContext,
) {
    suspend fun find(key: String): ReleaseGroupStatsRow? = findAll(listOf(key)).firstOrNull()

    suspend fun findAll(keys: Collection<String>): List<ReleaseGroupStatsRow> = db.findAll(keys)

    /**
     * Changes many of them in one transaction, and forgets rare ones that weren't seen for long.
     *
     * @param change gets the present one, null for one that is new.
     */
    suspend fun update(
        keys: Set<String>,
        change: (key: String, present: ReleaseGroupStatsRow?) -> ReleaseGroupStatsRow,
    ) {
        if (keys.isEmpty()) return
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx.findAll(keys).associateBy { it.groupKey }
            val changed = keys.map { change(it, present[it]) }
            changed.forEach { stats ->
                val record = ReleaseGroupStatsRecord(stats)
                tx
                    .insertInto(RELEASE_GROUP_STATS)
                    .set(record)
                    .onConflict(RELEASE_GROUP_STATS.GROUP_KEY)
                    .doUpdate()
                    .set(record)
                    .awaitFirstOrNull()
            }
            tx
                .deleteFrom(RELEASE_GROUP_STATS)
                .where(
                    RELEASE_GROUP_STATS.RELEASE_COUNT.lt(RARE_COUNT),
                    RELEASE_GROUP_STATS.LAST_SEEN_AT.lt(changed.maxOf { it.lastSeenAt } - RARE_KEPT_FOR),
                ).awaitFirstOrNull()
        }
    }

    private suspend fun DSLContext.findAll(keys: Collection<String>): List<ReleaseGroupStatsRow> =
        keys.distinct().chunked(QUERY_KEYS).flatMap { some ->
            selectFrom(RELEASE_GROUP_STATS).where(RELEASE_GROUP_STATS.GROUP_KEY.`in`(some)).awaitInto<ReleaseGroupStatsRow>()
        }
}
