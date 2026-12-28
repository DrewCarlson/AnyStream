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

import anystream.db.tables.records.MediaLinkReleaseRecord
import anystream.db.tables.records.WantedItemRecord
import anystream.db.tables.references.MEDIA_LINK_RELEASE
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.AvailabilityBasis
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseSearchId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Instant

/** What is searched for each wanted version. The items go with their version. */
@SingleIn(ServerScope::class)
@Inject
class WantedItemDao(
    private val db: DSLContext,
) {
    suspend fun find(
        versionId: WantedVersionId,
        metadataId: MetadataId,
    ): WantedItemRow? = db.selectFrom(WANTED_ITEM).where(isItem(versionId, metadataId)).awaitFirstOrNullInto()

    suspend fun findAll(): List<WantedItemRow> = db.selectFrom(WANTED_ITEM).awaitInto()

    /** Of all versions. */
    suspend fun findAll(metadataIds: Collection<MetadataId>): List<WantedItemRow> =
        db.selectFrom(WANTED_ITEM).where(WANTED_ITEM.METADATA_ID.`in`(metadataIds)).awaitInto()

    /** The one that has these releases, null when they aren't stored for any. */
    suspend fun findByStoredSearch(id: ReleaseSearchId): WantedItemRow? =
        db.selectFrom(WANTED_ITEM).where(WANTED_ITEM.STORED_SEARCH_ID.eq(id)).awaitFirstOrNullInto()

    /**
     * Those that a person wants to be searched, and monitored ones whose next search is due. The ones that weren't searched for
     * the longest time come first.
     */
    suspend fun findDue(now: Instant): List<WantedItemRow> {
        // One query for both would read all items.
        val requested = db.selectFrom(WANTED_ITEM).where(WANTED_ITEM.SEARCH_REQUESTED_AT.isNotNull).awaitInto<WantedItemRow>()
        val planned = db
            .select(WANTED_ITEM.asterisk())
            .from(WANTED_ITEM)
            .join(WANTED_VERSION)
            .on(WANTED_VERSION.ID.eq(WANTED_ITEM.VERSION_ID))
            .where(isPlanned(), WANTED_ITEM.NEXT_SEARCH_AT.le(now))
            .awaitInto<WantedItemRow>()
        return (requested + planned)
            .distinctBy { it.versionId to it.metadataId }
            .sortedWith(compareBy({ it.lastSearchAt }, { it.nextSearchAt }, { it.metadataId.value }))
    }

    /** When the next one is due that nobody has asked for. */
    suspend fun findNextSearchTime(): Instant? =
        db
            .select(WANTED_ITEM.NEXT_SEARCH_AT)
            .from(WANTED_ITEM)
            .join(WANTED_VERSION)
            .on(WANTED_VERSION.ID.eq(WANTED_ITEM.VERSION_ID))
            .where(isPlanned(), WANTED_ITEM.NEXT_SEARCH_AT.isNotNull)
            .orderBy(WANTED_ITEM.NEXT_SEARCH_AT)
            .limit(1)
            .awaitFirstOrNull()
            ?.value1()

    /** Those that are there already stay as they are. */
    suspend fun add(items: Collection<WantedItemRow>) {
        db.transactionCoroutine { configuration -> items.forEach { configuration.dsl().addItem(it) } }
    }

    /** Adds or replaces them, in one transaction. */
    suspend fun save(items: Collection<WantedItemRow>) {
        db.transactionCoroutine { configuration -> items.forEach { configuration.dsl().saveItem(it) } }
    }

    /**
     * Changes an item with its present values.
     *
     * @return null when it doesn't exist.
     */
    suspend fun update(
        versionId: WantedVersionId,
        metadataId: MetadataId,
        change: (WantedItemRow) -> WantedItemRow,
    ): WantedItemRow? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx.selectFrom(WANTED_ITEM).where(isItem(versionId, metadataId)).awaitFirstOrNullInto<WantedItemRow>()
                ?: return@transactionCoroutine null
            val changed = change(present).copy(versionId = versionId, metadataId = metadataId)
            if (changed != present) tx.saveItem(changed)
            changed
        }

    /**
     * A file belongs to the version of [release] from then on, unless it has another one that still exists. What is known about
     * the file stays.
     */
    suspend fun bindFile(release: MediaLinkReleaseRow) =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val versionId = tx.findFileVersion(release.mediaLinkId)
            val hasVersion = versionId != null && tx.fetchCountAsync(WANTED_VERSION, WANTED_VERSION.ID.eq(versionId)) > 0
            if (!hasVersion) tx.saveFileVersion(release)
        }

    /** The same for the file that a person has chosen. It's the only one of the version then, and isn't replaced by itself. */
    suspend fun chooseFile(
        metadataId: MetadataId,
        release: MediaLinkReleaseRow,
    ) {
        val versionId = requireNotNull(release.versionId)
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .update(MEDIA_LINK_RELEASE)
                .setNull(MEDIA_LINK_RELEASE.VERSION_ID)
                .where(MEDIA_LINK_RELEASE.VERSION_ID.eq(versionId), MEDIA_LINK_RELEASE.MEDIA_LINK_ID.ne(release.mediaLinkId))
                .awaitFirstOrNull()
            tx.saveFileVersion(release)
            tx.keepFile(versionId, metadataId)
        }
    }

    /**
     * The present file of these versions isn't replaced by itself anymore.
     *
     * @return those that have changed.
     */
    suspend fun keepFiles(
        versionIds: Collection<WantedVersionId>,
        metadataId: MetadataId,
    ): List<WantedVersionId> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            versionIds
                .filterNot { id ->
                    val present = tx.selectFrom(WANTED_ITEM).where(isItem(id, metadataId)).awaitFirstOrNullInto<WantedItemRow>()
                    present?.keepsFile == true
                }.onEach { tx.keepFile(it, metadataId) }
        }

    private suspend fun DSLContext.keepFile(
        versionId: WantedVersionId,
        metadataId: MetadataId,
    ) {
        // The rest is found out later, nothing is searched without a date.
        addItem(
            WantedItemRow(
                versionId = versionId,
                metadataId = metadataId,
                availabilityBasis = AvailabilityBasis.NO_DATE,
                fileState = WantedFileState.NONE,
                keepsFile = true,
            ),
        )
        update(WANTED_ITEM).set(WANTED_ITEM.KEEPS_FILE, true).where(isItem(versionId, metadataId)).awaitFirstOrNull()
    }

    private suspend fun DSLContext.findFileVersion(id: MediaLinkId): WantedVersionId? =
        select(MEDIA_LINK_RELEASE.VERSION_ID)
            .from(MEDIA_LINK_RELEASE)
            .where(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.eq(id))
            .awaitFirstOrNull()
            ?.value1()

    private suspend fun DSLContext.saveFileVersion(release: MediaLinkReleaseRow) {
        insertInto(MEDIA_LINK_RELEASE)
            .set(MediaLinkReleaseRecord(release))
            .onConflict(MEDIA_LINK_RELEASE.MEDIA_LINK_ID)
            .doUpdate()
            .set(MEDIA_LINK_RELEASE.VERSION_ID, release.versionId)
            .awaitFirstOrNull()
    }

    private fun isItem(
        versionId: WantedVersionId,
        metadataId: MetadataId,
    ): Condition = WANTED_ITEM.VERSION_ID.eq(versionId).and(WANTED_ITEM.METADATA_ID.eq(metadataId))

    private fun isPlanned(): Condition = WANTED_VERSION.IS_MONITORED.isTrue.and(WANTED_VERSION.MANAGED_BY.isNull)
}

private suspend fun DSLContext.addItem(item: WantedItemRow) {
    insertInto(WANTED_ITEM).set(WantedItemRecord(item)).onConflictDoNothing().awaitFirstOrNull()
}

internal suspend fun DSLContext.saveItem(item: WantedItemRow) {
    val record = WantedItemRecord(item)
    insertInto(WANTED_ITEM)
        .set(record)
        .onConflict(WANTED_ITEM.VERSION_ID, WANTED_ITEM.METADATA_ID)
        .doUpdate()
        .set(record)
        .awaitFirstOrNull()
}
