/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.db.tables.references.USER_HOME_LAYOUT
import anystream.di.ServerScope
import anystream.models.UserId
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.slf4j.LoggerFactory

/** Titles aren't stored, as they can change with every version. */
@Serializable
private class StoredRow(
    val id: String,
    val isHidden: Boolean = false,
)

private val json = Json { ignoreUnknownKeys = true }

/** The rows of the home screen in the order of each user. */
@SingleIn(ServerScope::class)
@Inject
class HomeLayoutDao(
    private val db: DSLContext,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun find(userId: UserId): List<HomeRow> {
        val stored = db
            .select(USER_HOME_LAYOUT.ROWS)
            .from(USER_HOME_LAYOUT)
            .where(USER_HOME_LAYOUT.USER_ID.eq(userId))
            .awaitFirstOrNull()
            ?.value1()
            ?: return complete(emptyList())
        return try {
            complete(json.decodeFromString<List<StoredRow>>(stored))
        } catch (e: SerializationException) {
            logger.error("The home layout of {} can't be read", userId, e)
            complete(emptyList())
        }
    }

    /** @return what is stored, which always has every known row once. */
    suspend fun save(
        userId: UserId,
        rows: List<HomeRow>,
    ): List<HomeRow> {
        val completed = complete(rows.map { StoredRow(it.id, it.isHidden) })
        val value = json.encodeToString(completed.map { StoredRow(it.id, it.isHidden) })
        db
            .insertInto(USER_HOME_LAYOUT)
            .set(USER_HOME_LAYOUT.USER_ID, userId)
            .set(USER_HOME_LAYOUT.ROWS, value)
            .onConflict(USER_HOME_LAYOUT.USER_ID)
            .doUpdate()
            .set(USER_HOME_LAYOUT.ROWS, value)
            .awaitFirstOrNull()
        return completed
    }

    /** Rows that the user doesn't know yet come after the one that they usually follow. */
    private fun complete(stored: List<StoredRow>): List<HomeRow> {
        val types = HomeRowType.entries
        val rows = stored
            .distinctBy(StoredRow::id)
            .mapNotNull { row -> types.find { it.id == row.id }?.let { HomeRow(it.id, it.title, row.isHidden) } }
            .toMutableList()
        types.forEachIndexed { index, type ->
            if (rows.any { it.id == type.id }) return@forEachIndexed
            val previous = types.getOrNull(index - 1)
            rows.add(rows.indexOfFirst { it.id == previous?.id } + 1, HomeRow(type.id, type.title))
        }
        return rows
    }
}
