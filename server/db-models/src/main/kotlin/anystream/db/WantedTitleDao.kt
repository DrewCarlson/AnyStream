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

import anystream.db.tables.records.WantedTitleRecord
import anystream.db.tables.records.WantedVersionRecord
import anystream.db.tables.references.WANTED_TITLE
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.noCondition
import org.jooq.kotlin.coroutines.transactionCoroutine

/** @property versions the oldest first, never empty. */
data class WantedTitle(
    val title: WantedTitleRow,
    val versions: List<WantedVersionRow>,
)

/** The movies and shows that the server downloads, and in which versions. */
@SingleIn(ServerScope::class)
@Inject
class WantedTitleDao(
    private val db: DSLContext,
) {
    /** Limited users only get the versions in their libraries, and null when there is none. */
    suspend fun find(
        metadataId: MetadataId,
        access: ContentAccess = ContentAccess.All,
    ): WantedTitle? = findAll(listOf(metadataId), access).firstOrNull()

    suspend fun findAll(
        metadataIds: Collection<MetadataId>,
        access: ContentAccess = ContentAccess.All,
    ): List<WantedTitle> {
        val versions = db
            .selectFrom(WANTED_VERSION)
            .where(
                WANTED_VERSION.METADATA_ID.`in`(metadataIds),
                access.allowsDownload(WANTED_VERSION.LIBRARY_ID, WANTED_VERSION.METADATA_ID),
            ).awaitInto<WantedVersionRow>()
            .sortedBy { it.createdAt }
            .groupBy { it.metadataId }
        return db
            .selectFrom(WANTED_TITLE)
            .where(WANTED_TITLE.METADATA_ID.`in`(versions.keys))
            .awaitInto<WantedTitleRow>()
            .map { WantedTitle(it, versions.getValue(it.metadataId)) }
    }

    suspend fun findVersion(id: WantedVersionId): WantedVersionRow? =
        db.selectFrom(WANTED_VERSION).where(WANTED_VERSION.ID.eq(id)).awaitFirstOrNullInto()

    /**
     * Adds the title when it isn't wanted yet, and the version when the title has none in its library.
     *
     * @return the version of that library.
     */
    suspend fun add(
        title: WantedTitleRow,
        version: WantedVersionRow,
    ): WantedVersionRow =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .insertInto(WANTED_TITLE)
                .set(WantedTitleRecord(title))
                .onConflictDoNothing()
                .awaitFirstOrNull()
            val present = tx
                .selectFrom(WANTED_VERSION)
                .where(WANTED_VERSION.METADATA_ID.eq(title.metadataId), WANTED_VERSION.LIBRARY_ID.eq(version.libraryId))
                .awaitInto<WantedVersionRow>()
                .minByOrNull { it.createdAt }
            if (present != null) return@transactionCoroutine present
            tx.insertInto(WANTED_VERSION).set(WantedVersionRecord(version)).awaitFirstOrNull()
            version
        }

    /** Returns false when it isn't wanted. */
    suspend fun update(title: WantedTitleRow): Boolean =
        db
            .update(WANTED_TITLE)
            .set(WantedTitleRecord(title))
            .where(WANTED_TITLE.METADATA_ID.eq(title.metadataId))
            .awaitFirstOrNull() == 1

    /**
     * The episode order that releases of the show use from now on.
     *
     * @return false when it isn't wanted.
     */
    suspend fun setConfirmedOrder(
        metadataId: MetadataId,
        order: String,
    ): Boolean =
        db
            .update(WANTED_TITLE)
            .set(WANTED_TITLE.CONFIRMED_ORDER, order)
            .where(WANTED_TITLE.METADATA_ID.eq(metadataId))
            .awaitFirstOrNull() == 1

    /**
     * Makes these the only versions of the title. Those that stay keep their time and folder, unless they move into another
     * library or folder.
     */
    suspend fun saveVersions(
        metadataId: MetadataId,
        versions: List<WantedVersionRow>,
    ) {
        require(versions.isNotEmpty())
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx
                .selectFrom(WANTED_VERSION)
                .where(WANTED_VERSION.METADATA_ID.eq(metadataId))
                .awaitInto<WantedVersionRow>()
                .associateBy { it.id }
            tx
                .deleteFrom(WANTED_VERSION)
                .where(WANTED_VERSION.METADATA_ID.eq(metadataId), WANTED_VERSION.ID.notIn(versions.map { it.id }))
                .awaitFirstOrNull()
            versions.forEach { version ->
                val old = present[version.id]
                if (old == null) {
                    tx.insertInto(WANTED_VERSION).set(WantedVersionRecord(version.copy(metadataId = metadataId))).awaitFirstOrNull()
                } else {
                    val hasMoved = old.libraryId != version.libraryId || old.directoryId != version.directoryId
                    val changed = version.copy(
                        metadataId = metadataId,
                        createdAt = old.createdAt,
                        folder = if (hasMoved) version.folder else version.folder ?: old.folder,
                    )
                    tx
                        .update(WANTED_VERSION)
                        .set(WantedVersionRecord(changed))
                        .where(WANTED_VERSION.ID.eq(version.id))
                        .awaitFirstOrNull()
                }
            }
        }
    }

    /** The folder of the title was named. Doesn't change one that has a name. */
    suspend fun setFolder(
        id: WantedVersionId,
        folder: String,
    ) {
        db
            .update(WANTED_VERSION)
            .set(WANTED_VERSION.FOLDER, folder)
            .where(WANTED_VERSION.ID.eq(id), WANTED_VERSION.FOLDER.isNull)
            .awaitFirstOrNull()
    }

    /**
     * Its files and downloads stay.
     *
     * @param libraryIds only the versions in these libraries, null for all of them. The title goes with its last one.
     * @return false when it isn't wanted.
     */
    suspend fun delete(
        metadataId: MetadataId,
        libraryIds: Set<LibraryId>? = null,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isInLibrary = libraryIds?.let(WANTED_VERSION.LIBRARY_ID::`in`) ?: noCondition()
            val deleted = tx.deleteFrom(WANTED_VERSION).where(WANTED_VERSION.METADATA_ID.eq(metadataId), isInLibrary).awaitFirstOrNull()
            if (tx.fetchCountAsync(WANTED_VERSION, WANTED_VERSION.METADATA_ID.eq(metadataId)) == 0) {
                tx.deleteFrom(WANTED_TITLE).where(WANTED_TITLE.METADATA_ID.eq(metadataId)).awaitFirstOrNull()
            }
            (deleted ?: 0) > 0
        }
}
