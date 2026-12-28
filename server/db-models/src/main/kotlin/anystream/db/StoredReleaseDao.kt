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
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.db.tables.references.RELEASE_SEARCH_RESULT
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.BlockedReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchResultRow
import anystream.models.ReleaseSearchRow
import anystream.models.StoredSearchPurpose
import anystream.models.WantedItemRow
import anystream.models.api.WantedKey
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

/** Releases that were found for wanted titles and not downloaded: suggestions, and those that wait. */
@SingleIn(ServerScope::class)
@Inject
class StoredReleaseDao(
    private val db: DSLContext,
) {
    /** Without the releases, see [ReleaseSearchDao.findResults]. */
    suspend fun findAll(): List<ReleaseSearchRow> =
        db
            .selectFrom(RELEASE_SEARCH)
            .where(isStored())
            .awaitInto()

    /** Those that have waited long enough, the longest first. */
    suspend fun findDue(now: Instant): List<ReleaseSearchRow> =
        db
            .selectFrom(RELEASE_SEARCH)
            .where(RELEASE_SEARCH.PURPOSE.eq(StoredSearchPurpose.WAITING), RELEASE_SEARCH.DECIDE_AT.le(now))
            .orderBy(RELEASE_SEARCH.DECIDE_AT)
            .awaitInto()

    /** When the next one has waited long enough, null when none waits. */
    suspend fun findNextDecision(): Instant? =
        db
            .select(RELEASE_SEARCH.DECIDE_AT)
            .from(RELEASE_SEARCH)
            .where(RELEASE_SEARCH.PURPOSE.eq(StoredSearchPurpose.WAITING), RELEASE_SEARCH.DECIDE_AT.isNotNull)
            .orderBy(RELEASE_SEARCH.DECIDE_AT)
            .limit(1)
            .awaitFirstOrNull()
            ?.value1()

    /** The titles that got their first suggestion after [after] and not later than [until], without those of other programs. */
    suspend fun findSuggested(
        after: Instant,
        until: Instant,
    ): List<MetadataId> =
        db
            .selectDistinct(RELEASE_SEARCH.METADATA_ID)
            .from(RELEASE_SEARCH)
            .join(WANTED_VERSION)
            .on(WANTED_VERSION.ID.eq(RELEASE_SEARCH.VERSION_ID))
            .where(
                RELEASE_SEARCH.PURPOSE.eq(StoredSearchPurpose.SUGGESTED),
                RELEASE_SEARCH.FOUND_AT.gt(after),
                RELEASE_SEARCH.FOUND_AT.le(until),
                WANTED_VERSION.MANAGED_BY.isNull,
            ).awaitInto()

    /**
     * Changes what the releases are kept for. Not for one that a download was started from.
     *
     * @param decideAt null for [StoredSearchPurpose.SUGGESTED].
     */
    suspend fun setPurpose(
        id: ReleaseSearchId,
        purpose: StoredSearchPurpose,
        decideAt: Instant?,
    ) {
        db
            .update(RELEASE_SEARCH)
            .set(RELEASE_SEARCH.PURPOSE, purpose)
            .set(RELEASE_SEARCH.DECIDE_AT, decideAt)
            .where(RELEASE_SEARCH.ID.eq(id), isStored())
            .awaitFirstOrNull()
    }

    /** Forgets the releases. Not those that a download was started from. */
    suspend fun delete(id: ReleaseSearchId) {
        db.deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(id), isStored()).awaitFirstOrNull()
    }

    private fun isStored(): Condition = RELEASE_SEARCH.PURPOSE.`in`(StoredSearchPurpose.WAITING, StoredSearchPurpose.SUGGESTED)

    /**
     * Stores releases for these items of one version. They leave the searches that were stored for them before.
     *
     * @param search replaces the one with the same id. When others that aren't in [items] still have that one, it stays for them and
     *   this one gets another id.
     * @param blocked a release that a person doesn't want for the title. When no other is left, nothing is stored anymore.
     * @return false when none of the items exists anymore. Nothing is stored then.
     */
    suspend fun save(
        items: Collection<WantedKey>,
        search: ReleaseSearchRow,
        results: List<ReleaseSearchResultRow>,
        blocked: BlockedReleaseRow? = null,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx.findItems(items)
            if (present.isEmpty()) return@transactionCoroutine false
            tx.leaveStoredSearches(present)
            val hasOthers = tx.fetchCountAsync(WANTED_ITEM, WANTED_ITEM.STORED_SEARCH_ID.eq(search.id)) > 0
            val id = if (hasOthers) ReleaseSearchId(ObjectId.next()) else search.id
            if (blocked != null) tx.addBlocked(blocked)
            if (blocked != null && results.isEmpty()) return@transactionCoroutine true
            if (!hasOthers) tx.deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(id)).awaitFirstOrNull()
            val stored = search.copy(id = id, itemIds = present.map { it.metadataId })
            tx.insertInto(RELEASE_SEARCH).set(ReleaseSearchRecord(stored)).awaitFirstOrNull()
            results.forEach {
                tx.insertInto(RELEASE_SEARCH_RESULT).set(ReleaseSearchResultRecord(it.copy(searchId = id))).awaitFirstOrNull()
            }
            present.forEach { tx.setStoredSearch(it, id) }
            true
        }

    /** The releases stay for the others that they were found for. Without any, they are forgotten. */
    suspend fun leave(items: Collection<WantedKey>) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.leaveStoredSearches(tx.findItems(items))
        }
    }
}

internal suspend fun DSLContext.findItems(keys: Collection<WantedKey>): List<WantedItemRow> =
    keys.groupBy({ it.versionId }, { it.metadataId }).flatMap { (versionId, ids) ->
        ids.distinct().chunked(WANTED_QUERY_IDS).flatMap { chunk ->
            selectFrom(WANTED_ITEM)
                .where(WANTED_ITEM.VERSION_ID.eq(versionId), WANTED_ITEM.METADATA_ID.`in`(chunk))
                .awaitInto<WantedItemRow>()
        }
    }

internal suspend fun DSLContext.leaveStoredSearches(items: Collection<WantedItemRow>) {
    items.groupBy { it.storedSearchId }.forEach { (searchId, leaving) ->
        if (searchId == null) return@forEach
        leaving.forEach { setStoredSearch(it, null) }
        val others = select(WANTED_ITEM.METADATA_ID)
            .from(WANTED_ITEM)
            .where(WANTED_ITEM.STORED_SEARCH_ID.eq(searchId))
            .awaitInto<MetadataId>()
        if (others.isEmpty()) {
            deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(searchId)).awaitFirstOrNull()
        } else {
            update(RELEASE_SEARCH).set(RELEASE_SEARCH.ITEM_IDS, others).where(RELEASE_SEARCH.ID.eq(searchId)).awaitFirstOrNull()
        }
    }
}

/** Before these movies or episodes are deleted, which takes their items away. */
internal suspend fun DSLContext.leaveAllStoredSearches(metadataIds: Collection<MetadataId>) {
    metadataIds.chunked(WANTED_QUERY_IDS).forEach { ids ->
        leaveStoredSearches(
            selectFrom(WANTED_ITEM)
                .where(WANTED_ITEM.METADATA_ID.`in`(ids), WANTED_ITEM.STORED_SEARCH_ID.isNotNull)
                .awaitInto<WantedItemRow>(),
        )
    }
}

private suspend fun DSLContext.setStoredSearch(
    item: WantedItemRow,
    id: ReleaseSearchId?,
) {
    update(WANTED_ITEM)
        .set(WANTED_ITEM.STORED_SEARCH_ID, id)
        .where(WANTED_ITEM.VERSION_ID.eq(item.versionId), WANTED_ITEM.METADATA_ID.eq(item.metadataId))
        .awaitFirstOrNull()
}
