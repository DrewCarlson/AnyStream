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
import anystream.db.util.awaitFirstOrNull
import anystream.di.ServerScope
import anystream.models.UserId
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.PinnedRowId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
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

private val USUAL_ROWS = HomeRowType.entries.map { HomeRow(it.id, it.title) }

private val RECENT_ROW_IDS = setOf(
    HomeRowType.RECENTLY_ADDED_MOVIES.id,
    HomeRowType.RECENTLY_ADDED_TV.id,
    HomeRowType.RECENTLY_ADDED_MUSIC.id,
    HomeRowType.RECENTLY_ADDED_AUDIOBOOKS.id,
    HomeRowType.RECENTLY_ADDED_BOOKS.id,
)

/** What the user chose themselves, unlike the rest. */
private val PERSONAL_ROW_IDS = setOf(HomeRowType.CONTINUE_WATCHING.id, HomeRowType.WATCHLIST.id)

/** The rows of the home screen in the order of each user. */
@SingleIn(ServerScope::class)
@Inject
class HomeLayoutDao(
    private val db: DSLContext,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Every known row once, and what the user has added. Those have no title, their targets may be gone. */
    suspend fun find(userId: UserId): List<HomeRow> = db.findRows(userId)

    /**
     * Orders and hides rows, but neither adds nor removes any. Rows that are missing in [rows] keep their place, they
     * can be from a newer version or another device.
     *
     * @return what is stored.
     */
    suspend fun save(
        userId: UserId,
        rows: List<HomeRow>,
    ): List<HomeRow> =
        change(userId) { stored ->
            val storedById = stored.associateBy(HomeRow::id)
            rows
                .distinctBy(HomeRow::id)
                .mapNotNull { row -> storedById[row.id]?.copy(isHidden = row.isHidden) }
                .withMissing(stored)
        }

    /**
     * Adds a row after those that the user has added already, or shows it again.
     *
     * @return false when there are too many.
     */
    suspend fun pin(
        userId: UserId,
        id: PinnedRowId,
    ): Boolean {
        val rowId = id.toString()
        val rows = change(userId) { stored ->
            when {
                stored.any { it.id == rowId } -> {
                    stored.map { if (it.id == rowId) it.copy(isHidden = false) else it }
                }

                stored.count(HomeRow::isPinned) >= PinnedRowId.MAX_COUNT -> {
                    stored
                }

                else -> {
                    val place = stored.indexOfLast { it.isPinned || it.id in PERSONAL_ROW_IDS } + 1
                    stored.take(place) + HomeRow(rowId) + stored.drop(place)
                }
            }
        }
        return rows.any { it.id == rowId }
    }

    suspend fun unpin(
        userId: UserId,
        ids: Set<PinnedRowId>,
    ) {
        val rowIds = ids.map(PinnedRowId::toString)
        change(userId) { stored -> stored.filterNot { it.id in rowIds } }
    }

    private suspend fun change(
        userId: UserId,
        transform: (List<HomeRow>) -> List<HomeRow>,
    ): List<HomeRow> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val rows = transform(tx.findRows(userId))
            val value = json.encodeToString(rows.map { StoredRow(it.id, it.isHidden) })
            tx
                .insertInto(USER_HOME_LAYOUT)
                .set(USER_HOME_LAYOUT.USER_ID, userId)
                .set(USER_HOME_LAYOUT.ROWS, value)
                .onConflict(USER_HOME_LAYOUT.USER_ID)
                .doUpdate()
                .set(USER_HOME_LAYOUT.ROWS, value)
                .awaitFirstOrNull()
            rows
        }

    private suspend fun DSLContext.findRows(userId: UserId): List<HomeRow> {
        val value = select(USER_HOME_LAYOUT.ROWS)
            .from(USER_HOME_LAYOUT)
            .where(USER_HOME_LAYOUT.USER_ID.eq(userId))
            .awaitFirstOrNull()
            ?.value1()
            ?: return USUAL_ROWS
        val stored = try {
            json.decodeFromString<List<StoredRow>>(value)
        } catch (e: SerializationException) {
            logger.error("The home layout of {} can't be read", userId, e)
            return USUAL_ROWS
        }
        // Who has hidden everything that was added recently doesn't want to see new kinds of it either.
        val recentRows = stored.filter { it.id in RECENT_ROW_IDS }
        val hidesRecent = recentRows.isNotEmpty() && recentRows.all(StoredRow::isHidden)
        return stored
            .map { row -> HomeRow(row.id, USUAL_ROWS.find { it.id == row.id }?.title.orEmpty(), row.isHidden) }
            .filter { it.title.isNotEmpty() || it.isPinned }
            .withListening()
            .withMissing(USUAL_ROWS.map { it.copy(isHidden = hidesRecent && it.id in RECENT_ROW_IDS) })
    }

    /** Orders that were changed usually have the watchlist further below, but this row belongs next to what else is continued. */
    private fun List<HomeRow>.withListening(): List<HomeRow> {
        val place = indexOfFirst { it.id == HomeRowType.CONTINUE_WATCHING.id } + 1
        val isKnown = any { it.id == HomeRowType.CONTINUE_LISTENING.id }
        if (isKnown || place == 0 || getOrNull(place)?.id == HomeRowType.WATCHLIST.id) return this
        return take(place) + USUAL_ROWS.single { it.id == HomeRowType.CONTINUE_LISTENING.id } + drop(place)
    }

    /** Those of [others] that are missing come after the one that they follow there. */
    private fun List<HomeRow>.withMissing(others: List<HomeRow>): List<HomeRow> {
        val rows = toMutableList()
        others.forEachIndexed { index, row ->
            if (rows.any { it.id == row.id }) return@forEachIndexed
            val previousId = others.getOrNull(index - 1)?.id
            rows.add(rows.indexOfFirst { it.id == previousId } + 1, row)
        }
        return rows
    }
}
