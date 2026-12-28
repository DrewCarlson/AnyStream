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

import anystream.db.tables.records.ReleaseSearchRecord
import anystream.db.tables.records.ReleaseSearchResultRecord
import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.db.tables.references.RELEASE_SEARCH_RESULT
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchResultRow
import anystream.models.ReleaseSearchRow
import anystream.models.StoredSearchPurpose
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

/** After these, no other release is needed. */
private val ENDED_STATES = listOf(AcquisitionState.SEEDING, AcquisitionState.FINISHED, AcquisitionState.CANCELLED)
private val UNFINISHED_STATES = AcquisitionState.entries.filter { !it.isFinal && it !in ENDED_STATES }

/** What is left of the searches that downloads were chosen from, to go on with the next release. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseSearchDao(
    private val db: DSLContext,
) {
    /**
     * Has to be saved before the first download of the search, which refers to it.
     *
     * @param results those that can be tried, the best one first.
     * @param replaced the suggestion or the waiting releases that it was chosen from. They are gone from the items of the [search]
     *   with it, and stay for others that they were found for as well.
     */
    suspend fun save(
        search: ReleaseSearchRow,
        results: List<ReleaseSearchResultRow>,
        replaced: ReleaseSearchId? = null,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (replaced != null) tx.takeStored(replaced, search)
            tx.insertInto(RELEASE_SEARCH).set(ReleaseSearchRecord(search)).awaitFirstOrNull()
            results.forEach { tx.insertInto(RELEASE_SEARCH_RESULT).set(ReleaseSearchResultRecord(it)).awaitFirstOrNull() }
        }
    }

    private suspend fun DSLContext.takeStored(
        id: ReleaseSearchId,
        search: ReleaseSearchRow,
    ) {
        val keys = search.itemIds.map { WantedKey(search.versionId, it) }
        leaveStoredSearches(findItems(keys).filter { it.storedSearchId == id })
        // Nothing else has it when the title was removed and added again.
        val hasOthers = fetchCountAsync(WANTED_ITEM, WANTED_ITEM.STORED_SEARCH_ID.eq(id)) > 0
        if (!hasOthers) deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(id)).awaitFirstOrNull()
    }

    suspend fun find(id: ReleaseSearchId): ReleaseSearchRow? =
        db.selectFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(id)).awaitFirstOrNullInto()

    /** The best one first. */
    suspend fun findResults(id: ReleaseSearchId): List<ReleaseSearchResultRow> =
        db
            .selectFrom(RELEASE_SEARCH_RESULT)
            .where(RELEASE_SEARCH_RESULT.SEARCH_ID.eq(id))
            .orderBy(RELEASE_SEARCH_RESULT.POSITION)
            .awaitInto()

    /** After a new search. */
    suspend fun replaceResults(
        id: ReleaseSearchId,
        results: List<ReleaseSearchResultRow>,
        searchedAt: Instant,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.deleteFrom(RELEASE_SEARCH_RESULT).where(RELEASE_SEARCH_RESULT.SEARCH_ID.eq(id)).awaitFirstOrNull()
            val updated = tx
                .update(RELEASE_SEARCH)
                .set(RELEASE_SEARCH.SEARCHED_AT, searchedAt)
                .where(RELEASE_SEARCH.ID.eq(id))
                .awaitFirstOrNull()
            if (updated != 1) return@transactionCoroutine
            results.forEach { tx.insertInto(RELEASE_SEARCH_RESULT).set(ReleaseSearchResultRecord(it)).awaitFirstOrNull() }
        }
    }

    /** It isn't tried again. Returns false when it was taken already. */
    suspend fun takeResult(
        id: ReleaseSearchId,
        position: Int,
    ): Boolean =
        db
            .deleteFrom(RELEASE_SEARCH_RESULT)
            .where(RELEASE_SEARCH_RESULT.SEARCH_ID.eq(id), RELEASE_SEARCH_RESULT.POSITION.eq(position))
            .awaitFirstOrNull() == 1

    /** How many of its results were sent to a client, or tried to. */
    suspend fun countDownloads(id: ReleaseSearchId): Int = db.fetchCountAsync(ACQUISITION, ACQUISITION.SEARCH_ID.eq(id))

    /** How many of its downloads failed, but still take up space in their client. */
    suspend fun countKept(id: ReleaseSearchId): Int =
        db.fetchCountAsync(
            ACQUISITION,
            ACQUISITION.SEARCH_ID.eq(id),
            ACQUISITION.CLIENT_REMOVAL.isNull,
            ACQUISITION.STATE
                .eq(AcquisitionState.FAILED)
                .and(ACQUISITION.KEPT_REASON.isNotNull)
                .or(isSuperseded()),
        )

    /** How many of its downloads failed and are about to be removed from their client. */
    suspend fun countRemoved(id: ReleaseSearchId): Int =
        db.fetchCountAsync(
            ACQUISITION,
            ACQUISITION.SEARCH_ID.eq(id),
            ACQUISITION.STATE.eq(AcquisitionState.FAILED),
            ACQUISITION.CLIENT_REMOVAL.eq(AcquisitionRemoval.WITH_REFUSED_FILES),
        )

    /**
     * The downloads that failed or have no sources anymore, and nothing has taken their place yet. The oldest first. The caller
     * has to check the reason, it can also be a problem of the client.
     */
    suspend fun findWithoutNext(): List<AcquisitionRow> =
        db
            .selectFrom(ACQUISITION)
            .where(isWithoutNext())
            .orderBy(ACQUISITION.CREATED_AT)
            .awaitInto()

    suspend fun isWithoutNext(id: AcquisitionId): Boolean = db.fetchCountAsync(ACQUISITION, ACQUISITION.ID.eq(id), isWithoutNext()) > 0

    /** Nothing else is tried for it. Its downloads stay. */
    suspend fun delete(id: ReleaseSearchId) {
        db.deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(id)).awaitFirstOrNull()
    }

    /** The same after nothing has worked. The title still needs a release, which people can see with the [last] download. */
    suspend fun giveUp(
        id: ReleaseSearchId,
        last: AcquisitionId,
        at: Instant,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            // A person can have ended it meanwhile.
            if (tx.fetchCountAsync(ACQUISITION, ACQUISITION.ID.eq(last), isWithoutNext()) == 0) return@transactionCoroutine
            tx.deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(id)).awaitFirstOrNull()
            tx
                .update(ACQUISITION)
                .set(ACQUISITION.GAVE_UP_AT, at)
                .where(ACQUISITION.ID.eq(last))
                .awaitFirstOrNull()
        }
    }

    /**
     * Removes those whose last download needs no other release, and those from [before] that have none at all. Suggestions and
     * releases that wait never have one, and stay.
     */
    suspend fun deleteEnded(before: Instant) {
        val isEnded = RELEASE_SEARCH.ID.`in`(
            select(ACQUISITION.SEARCH_ID)
                .from(ACQUISITION)
                .where(ACQUISITION.SEARCH_ID.isNotNull, ACQUISITION.STATE.`in`(ENDED_STATES), hasNoNext()),
        )
        val isUnused = RELEASE_SEARCH.SEARCHED_AT
            .lt(before)
            .and(notExists(selectOne().from(ACQUISITION).where(ACQUISITION.SEARCH_ID.eq(RELEASE_SEARCH.ID))))
        db.deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.PURPOSE.eq(StoredSearchPurpose.USED), isEnded.or(isUnused)).awaitFirstOrNull()
    }
}

private fun hasNoNext(): Condition {
    val next = ACQUISITION.`as`("next")
    return notExists(selectOne().from(next).where(next.PREVIOUS_ID.eq(ACQUISITION.ID)))
}

private fun isSuperseded(): Condition = ACQUISITION.IS_SUPERSEDED.isTrue.and(ACQUISITION.STATE.`in`(UNFINISHED_STATES))

/** Whether the search of a download still has to find another release for it. */
internal fun isWithoutNext(): Condition =
    ACQUISITION.STATE
        .eq(AcquisitionState.FAILED)
        .or(isSuperseded())
        .and(exists(selectOne().from(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(ACQUISITION.SEARCH_ID))))
        .and(hasNoNext())
