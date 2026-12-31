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

import anystream.db.tables.records.ReleaseProviderRecord
import anystream.db.tables.records.ReleaseProviderStatusRecord
import anystream.db.tables.references.RELEASE_FEED
import anystream.db.tables.references.RELEASE_PROVIDER
import anystream.db.tables.references.RELEASE_PROVIDER_REQUEST
import anystream.db.tables.references.RELEASE_PROVIDER_STATUS
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.db.tables.references.RELEASE_SEARCH_RESULT
import anystream.db.tables.references.RELEASE_THANKS
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ChosenBy
import anystream.models.MetadataId
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.ReleaseProviderStatusRow
import anystream.models.ReleaseSearchRow
import anystream.models.RequestPurpose
import anystream.models.StoredSearchPurpose
import anystream.models.WantedItemRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext
import org.jooq.impl.DSL.select
import kotlin.time.Instant

/** The accounts at the sites that are searched, and how their last requests went. Their keys are encrypted here. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseProviderDao(
    private val db: DSLContext,
) {
    /** Only those that somebody has set up. */
    suspend fun findAll(): List<ReleaseProviderRow> = db.selectFrom(RELEASE_PROVIDER).orderBy(RELEASE_PROVIDER.ID).awaitInto()

    suspend fun find(id: ReleaseProviderId): ReleaseProviderRow? =
        db.selectFrom(RELEASE_PROVIDER).where(RELEASE_PROVIDER.ID.eq(id)).awaitFirstOrNullInto()

    /** Adds or replaces it. */
    suspend fun save(provider: ReleaseProviderRow) {
        val record = ReleaseProviderRecord(provider)
        db
            .insertInto(RELEASE_PROVIDER)
            .set(record)
            .onConflict(RELEASE_PROVIDER.ID)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /** False when it was removed meanwhile, which stays so. */
    suspend fun update(provider: ReleaseProviderRow): Boolean =
        db
            .update(RELEASE_PROVIDER)
            .set(ReleaseProviderRecord(provider))
            .where(RELEASE_PROVIDER.ID.eq(provider.id))
            .awaitFirstOrNull() == 1

    /**
     * Removes the account with everything that is known about it and all releases that were found with it. Titles that have no other
     * stored release are searched again.
     *
     * @return the titles whose stored releases have changed.
     */
    suspend fun delete(
        id: ReleaseProviderId,
        now: Instant,
    ): Set<MetadataId> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val searches = tx
                .selectFrom(RELEASE_SEARCH)
                .where(
                    RELEASE_SEARCH.ID.`in`(
                        select(RELEASE_SEARCH_RESULT.SEARCH_ID).from(RELEASE_SEARCH_RESULT).where(RELEASE_SEARCH_RESULT.PROVIDER_ID.eq(id)),
                    ),
                ).awaitInto<ReleaseSearchRow>()
            tx.deleteFrom(RELEASE_SEARCH_RESULT).where(RELEASE_SEARCH_RESULT.PROVIDER_ID.eq(id)).awaitFirstOrNull()
            // The others belong to downloads, which stay.
            val stored = searches.filter { it.purpose == StoredSearchPurpose.WAITING || it.purpose == StoredSearchPurpose.SUGGESTED }
            for (search in stored) {
                val left = tx.fetchCountAsync(RELEASE_SEARCH_RESULT, RELEASE_SEARCH_RESULT.SEARCH_ID.eq(search.id))
                if (left == 0) tx.searchAgain(search, now)
            }
            tx.deleteFrom(RELEASE_FEED).where(RELEASE_FEED.PROVIDER_ID.eq(id)).awaitFirstOrNull()
            tx.deleteFrom(RELEASE_PROVIDER_REQUEST).where(RELEASE_PROVIDER_REQUEST.PROVIDER_ID.eq(id)).awaitFirstOrNull()
            tx.deleteFrom(RELEASE_THANKS).where(RELEASE_THANKS.PROVIDER_ID.eq(id)).awaitFirstOrNull()
            tx.deleteFrom(RELEASE_PROVIDER_STATUS).where(RELEASE_PROVIDER_STATUS.PROVIDER_ID.eq(id)).awaitFirstOrNull()
            tx.deleteFrom(RELEASE_PROVIDER).where(RELEASE_PROVIDER.ID.eq(id)).awaitFirstOrNull()
            stored.mapTo(mutableSetOf()) { it.metadataId }
        }

    private suspend fun DSLContext.searchAgain(
        search: ReleaseSearchRow,
        now: Instant,
    ) {
        val items = selectFrom(WANTED_ITEM).where(WANTED_ITEM.STORED_SEARCH_ID.eq(search.id)).awaitInto<WantedItemRow>()
        leaveStoredSearches(items)
        deleteFrom(RELEASE_SEARCH).where(RELEASE_SEARCH.ID.eq(search.id)).awaitFirstOrNull()
        for (item in items) {
            val update = if (search.chosenBy == ChosenBy.SEARCH_NOW) {
                update(WANTED_ITEM)
                    .set(WANTED_ITEM.SEARCH_REQUESTED_AT, item.searchRequestedAt ?: minOf(search.foundAt ?: search.searchedAt, now))
                    .set(WANTED_ITEM.SEARCH_REQUESTED_BY, item.searchRequestedBy ?: search.userId)
            } else {
                update(WANTED_ITEM).set(WANTED_ITEM.NEXT_SEARCH_AT, minOf(item.nextSearchAt ?: now, now))
            }
            update
                .where(WANTED_ITEM.VERSION_ID.eq(item.versionId), WANTED_ITEM.METADATA_ID.eq(item.metadataId))
                .awaitFirstOrNull()
        }
    }

    suspend fun findStatuses(): List<ReleaseProviderStatusRow> = db.selectFrom(RELEASE_PROVIDER_STATUS).awaitInto()

    /** Null when nothing was asked yet. */
    suspend fun findStatus(id: ReleaseProviderId): ReleaseProviderStatusRow? =
        db.selectFrom(RELEASE_PROVIDER_STATUS).where(RELEASE_PROVIDER_STATUS.PROVIDER_ID.eq(id)).awaitFirstOrNullInto()

    suspend fun saveStatus(status: ReleaseProviderStatusRow) {
        val record = ReleaseProviderStatusRecord(status)
        db
            .insertInto(RELEASE_PROVIDER_STATUS)
            .set(record)
            .onConflict(RELEASE_PROVIDER_STATUS.PROVIDER_ID)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }

    /** It can be asked at once, like after its settings were changed. */
    suspend fun deleteStatus(id: ReleaseProviderId) {
        db.deleteFrom(RELEASE_PROVIDER_STATUS).where(RELEASE_PROVIDER_STATUS.PROVIDER_ID.eq(id)).awaitFirstOrNull()
    }

    suspend fun addRequest(
        id: ReleaseProviderId,
        isDownload: Boolean,
        at: Instant,
        purpose: RequestPurpose = RequestPurpose.PERSON,
    ) {
        db
            .insertInto(RELEASE_PROVIDER_REQUEST)
            .set(RELEASE_PROVIDER_REQUEST.PROVIDER_ID, id)
            .set(RELEASE_PROVIDER_REQUEST.IS_DOWNLOAD, isDownload)
            .set(RELEASE_PROVIDER_REQUEST.REQUESTED_AT, at)
            .set(RELEASE_PROVIDER_REQUEST.PURPOSE, purpose)
            .awaitFirstOrNull()
    }

    /** How many requests there were since then. */
    suspend fun countRequests(
        id: ReleaseProviderId,
        isDownload: Boolean,
        since: Instant,
    ): Int =
        db.fetchCountAsync(
            RELEASE_PROVIDER_REQUEST,
            RELEASE_PROVIDER_REQUEST.PROVIDER_ID
                .eq(id)
                .and(RELEASE_PROVIDER_REQUEST.IS_DOWNLOAD.eq(isDownload))
                .and(RELEASE_PROVIDER_REQUEST.REQUESTED_AT.gt(since)),
        )

    /**
     * When the newest request at that [position] was, which starts with 1. Null when there were fewer since then.
     *
     * @param purposes only counts these.
     */
    suspend fun findRequestTime(
        id: ReleaseProviderId,
        isDownload: Boolean,
        since: Instant,
        position: Int,
        purposes: Set<RequestPurpose> = RequestPurpose.entries.toSet(),
    ): Instant? =
        db
            .select(RELEASE_PROVIDER_REQUEST.REQUESTED_AT)
            .from(RELEASE_PROVIDER_REQUEST)
            .where(RELEASE_PROVIDER_REQUEST.PROVIDER_ID.eq(id))
            .and(RELEASE_PROVIDER_REQUEST.IS_DOWNLOAD.eq(isDownload))
            .and(RELEASE_PROVIDER_REQUEST.REQUESTED_AT.gt(since))
            .and(RELEASE_PROVIDER_REQUEST.PURPOSE.`in`(purposes))
            .orderBy(RELEASE_PROVIDER_REQUEST.REQUESTED_AT.desc())
            .limit(1)
            .offset(position - 1)
            .awaitFirstOrNull()
            ?.value1()

    suspend fun deleteRequests(before: Instant) {
        db.deleteFrom(RELEASE_PROVIDER_REQUEST).where(RELEASE_PROVIDER_REQUEST.REQUESTED_AT.le(before)).awaitFirstOrNull()
    }

    /** Thanks could be posted for the release from now on. */
    suspend fun addThanks(
        id: ReleaseProviderId,
        releaseKey: String,
        at: Instant,
    ) {
        db
            .insertInto(RELEASE_THANKS)
            .set(RELEASE_THANKS.PROVIDER_ID, id)
            .set(RELEASE_THANKS.RELEASE_KEY, releaseKey)
            .set(RELEASE_THANKS.TRIED_AT, at)
            .onConflict(RELEASE_THANKS.PROVIDER_ID, RELEASE_THANKS.RELEASE_KEY)
            .doUpdate()
            .set(RELEASE_THANKS.TRIED_AT, at)
            .awaitFirstOrNull()
    }

    /** Whether thanks could have been posted for the release. */
    suspend fun hasThanked(
        id: ReleaseProviderId,
        releaseKey: String,
    ): Boolean = db.fetchCountAsync(RELEASE_THANKS, RELEASE_THANKS.PROVIDER_ID.eq(id).and(RELEASE_THANKS.RELEASE_KEY.eq(releaseKey))) > 0

    suspend fun deleteThanks(before: Instant) {
        db.deleteFrom(RELEASE_THANKS).where(RELEASE_THANKS.TRIED_AT.le(before)).awaitFirstOrNull()
    }
}
