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
import anystream.db.tables.references.RELEASE_PROVIDER
import anystream.db.tables.references.RELEASE_PROVIDER_REQUEST
import anystream.db.tables.references.RELEASE_PROVIDER_STATUS
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.ReleaseProviderStatusRow
import anystream.models.RequestPurpose
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import kotlin.time.Instant

/** The settings of the sites that are searched, and how their last requests went. Their keys are encrypted here. */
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
}
