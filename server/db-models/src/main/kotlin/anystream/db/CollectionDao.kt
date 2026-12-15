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

import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_COLLECTION
import anystream.db.tables.references.METADATA_COLLECTION_ITEM
import anystream.db.tables.references.TITLE_COLLECTION
import anystream.db.tables.references.TITLE_COLLECTION_ITEM
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaCollection
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.CollectionFilter
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.inline
import org.jooq.impl.DSL.max
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock

private const val POSTER_COUNT = 4

/** An [automatic][CollectionType.AUTOMATIC] or [custom][CollectionType.CUSTOM] collection. */
internal class TitleCollection(
    val id: CollectionId,
    val type: CollectionType,
    val name: String,
    val description: String?,
    /** What the user can see and play, in order. */
    val titleIds: List<MetadataId>,
    /** Those of them in the requested library. */
    val sizeInLibrary: Int,
) {
    fun toModel() = MediaCollection(id, name, type, description, titleIds.size, titleIds.take(POSTER_COUNT))
}

/** What it contains depends on the user, so it is searched each time. */
internal class SmartCollection(
    val id: CollectionId,
    val name: String,
    val description: String?,
    val libraryId: LibraryId,
    val titleType: MediaType,
    val query: LibraryQuery,
) {
    fun toModel(posterIds: List<MetadataId>) =
        MediaCollection(id, name, CollectionType.SMART, description, size = null, posterIds.take(POSTER_COUNT))
}

@SingleIn(ServerScope::class)
@Inject
class CollectionDao(
    private val db: DSLContext,
) {
    /** Movies that belong together, without collections of which the user can see nothing. The oldest movie comes first. */
    internal suspend fun findAutomatic(
        access: ContentAccess,
        libraryId: LibraryId? = null,
        condition: Condition = noCondition(),
    ): List<TitleCollection> {
        val isInLibrary = isInLibrary(access, libraryId)
        return db
            .select(METADATA_COLLECTION.ID, METADATA_COLLECTION.NAME, METADATA.ID, isInLibrary)
            .from(METADATA_COLLECTION)
            .join(METADATA_COLLECTION_ITEM)
            .on(METADATA_COLLECTION_ITEM.COLLECTION_ID.eq(METADATA_COLLECTION.ID))
            .join(METADATA)
            .on(METADATA.REMOTE_ID.eq(METADATA_COLLECTION_ITEM.REMOTE_ID))
            // Only movies are in there. Asking for the type makes SQLite read the whole library.
            .where(hasTitleFile(access), condition)
            .orderBy(METADATA.FIRST_AVAILABLE_AT.asc().nullsLast(), METADATA.ID)
            .fetchAsync()
            .await()
            .groupBy { it.value1()!! }
            .map { (id, rows) ->
                TitleCollection(
                    id = id,
                    type = CollectionType.AUTOMATIC,
                    name = rows.first().value2()!!,
                    description = null,
                    titleIds = rows.map { it.value3()!! },
                    sizeInLibrary = rows.count { it.value4() },
                )
            }
    }

    /** Also those of which the user can see nothing. */
    internal suspend fun findCustom(
        access: ContentAccess,
        libraryId: LibraryId? = null,
        condition: Condition = noCondition(),
    ): List<TitleCollection> {
        val isInLibrary = isInLibrary(access, libraryId)
        return db
            .select(TITLE_COLLECTION.ID, TITLE_COLLECTION.NAME, TITLE_COLLECTION.DESCRIPTION, METADATA.ID, isInLibrary)
            .from(TITLE_COLLECTION)
            .leftJoin(TITLE_COLLECTION_ITEM)
            .on(TITLE_COLLECTION_ITEM.COLLECTION_ID.eq(TITLE_COLLECTION.ID))
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(TITLE_COLLECTION_ITEM.METADATA_ID), hasTitleFile(access))
            .where(TITLE_COLLECTION.FILTER.isNull, condition)
            .orderBy(TITLE_COLLECTION_ITEM.POSITION)
            .fetchAsync()
            .await()
            .groupBy { it.value1()!! }
            .map { (id, rows) ->
                TitleCollection(
                    id = id,
                    type = CollectionType.CUSTOM,
                    name = rows.first().value2()!!,
                    description = rows.first().value3(),
                    titleIds = rows.mapNotNull { it.value4() },
                    sizeInLibrary = rows.count { it.value4() != null && it.value5() },
                )
            }
    }

    /** Of the libraries that the user can see. */
    internal suspend fun findSmart(
        access: ContentAccess,
        libraryId: LibraryId? = null,
        condition: Condition = noCondition(),
    ): List<SmartCollection> =
        db
            .select(
                TITLE_COLLECTION.ID,
                TITLE_COLLECTION.NAME,
                TITLE_COLLECTION.DESCRIPTION,
                TITLE_COLLECTION.LIBRARY_ID,
                LIBRARY.MEDIA_KIND,
                TITLE_COLLECTION.FILTER,
            ).from(TITLE_COLLECTION)
            .join(LIBRARY)
            .on(LIBRARY.ID.eq(TITLE_COLLECTION.LIBRARY_ID))
            .where(if (libraryId == null) noCondition() else LIBRARY.ID.eq(libraryId), condition)
            .fetchAsync()
            .await()
            .filter { access.allowsLibrary(it.value4()!!) }
            .map { (id, name, description, library, kind, filter) ->
                val titleType = if (kind == MediaKind.TV) MediaType.TV_SHOW else MediaType.MOVIE
                SmartCollection(id!!, name!!, description, library!!, titleType, filter!!)
            }

    /** The automatic and custom collections with a movie or show, by their names. */
    internal suspend fun findWithTitle(
        metadataId: MetadataId,
        access: ContentAccess,
    ): List<MediaCollection> {
        val automatic = METADATA_COLLECTION.ID.`in`(
            select(METADATA_COLLECTION_ITEM.COLLECTION_ID)
                .from(METADATA_COLLECTION_ITEM)
                .join(METADATA)
                .on(METADATA.REMOTE_ID.eq(METADATA_COLLECTION_ITEM.REMOTE_ID))
                .where(METADATA.ID.eq(metadataId)),
        )
        val custom = TITLE_COLLECTION.ID.`in`(
            select(TITLE_COLLECTION_ITEM.COLLECTION_ID)
                .from(TITLE_COLLECTION_ITEM)
                .where(TITLE_COLLECTION_ITEM.METADATA_ID.eq(metadataId)),
        )
        val collections = findAutomatic(access, condition = automatic).filter { it.titleIds.size > 1 } +
            findCustom(access, condition = custom).filter { it.titleIds.isNotEmpty() }
        return collections.map(TitleCollection::toModel).sortedByName()
    }

    suspend fun create(
        name: String,
        description: String?,
        filter: CollectionFilter?,
    ): CollectionId {
        val id = CollectionId(ObjectId.next())
        db
            .insertInto(TITLE_COLLECTION)
            .set(TITLE_COLLECTION.ID, id)
            .set(TITLE_COLLECTION.NAME, name)
            .set(TITLE_COLLECTION.DESCRIPTION, description)
            .set(TITLE_COLLECTION.LIBRARY_ID, filter?.libraryId)
            .set(TITLE_COLLECTION.FILTER, filter?.query)
            .set(TITLE_COLLECTION.CREATED_AT, Clock.System.now())
            .awaitFirstOrNull()
        return id
    }

    /** Like the others, false for an unknown or automatic collection. */
    suspend fun change(
        id: CollectionId,
        name: String,
        description: String?,
    ): Boolean =
        db
            .update(TITLE_COLLECTION)
            .set(TITLE_COLLECTION.NAME, name)
            .set(TITLE_COLLECTION.DESCRIPTION, description)
            .where(TITLE_COLLECTION.ID.eq(id))
            .awaitFirstOrNull() == 1

    suspend fun delete(id: CollectionId): Boolean =
        db
            .deleteFrom(TITLE_COLLECTION)
            .where(TITLE_COLLECTION.ID.eq(id))
            .awaitFirstOrNull() == 1

    /** Whether it exists and titles can be added to it. */
    suspend fun isCustom(id: CollectionId): Boolean = db.isCustom(id)

    /** Adds a movie or show to the end of a custom collection, unless it is there already. */
    suspend fun add(
        id: CollectionId,
        metadataId: MetadataId,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isTitle = tx.fetchCountAsync(
                METADATA,
                METADATA.ID.eq(metadataId),
                METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW),
            ) > 0
            if (!isTitle || !tx.isCustom(id)) return@transactionCoroutine false
            tx
                .insertInto(TITLE_COLLECTION_ITEM)
                .set(TITLE_COLLECTION_ITEM.COLLECTION_ID, id)
                .set(TITLE_COLLECTION_ITEM.METADATA_ID, metadataId)
                .set(TITLE_COLLECTION_ITEM.POSITION, tx.findEnd(id) + 1)
                .onConflictDoNothing()
                .awaitFirstOrNull()
            true
        }

    suspend fun remove(
        id: CollectionId,
        metadataId: MetadataId,
    ): Boolean =
        db
            .deleteFrom(TITLE_COLLECTION_ITEM)
            .where(isItem(id, metadataId))
            .awaitFirstOrNull() == 1

    /**
     * Moves a title in front of [before], or to the end without it.
     *
     * @return whether both are in the collection.
     */
    suspend fun move(
        id: CollectionId,
        metadataId: MetadataId,
        before: MetadataId?,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()

            suspend fun findPosition(titleId: MetadataId) =
                tx
                    .select(TITLE_COLLECTION_ITEM.POSITION)
                    .from(TITLE_COLLECTION_ITEM)
                    .where(isItem(id, titleId))
                    .awaitInto<Int>()
                    .singleOrNull()

            if (findPosition(metadataId) == null) return@transactionCoroutine false
            if (before == metadataId) return@transactionCoroutine true
            val position = if (before == null) {
                tx.findEnd(id) + 1
            } else {
                val next = findPosition(before) ?: return@transactionCoroutine false
                tx
                    .update(TITLE_COLLECTION_ITEM)
                    .set(TITLE_COLLECTION_ITEM.POSITION, TITLE_COLLECTION_ITEM.POSITION.plus(1))
                    .where(TITLE_COLLECTION_ITEM.COLLECTION_ID.eq(id), TITLE_COLLECTION_ITEM.POSITION.ge(next))
                    .awaitFirstOrNull()
                next
            }
            tx
                .update(TITLE_COLLECTION_ITEM)
                .set(TITLE_COLLECTION_ITEM.POSITION, position)
                .where(isItem(id, metadataId))
                .awaitFirstOrNull()
            true
        }

    private suspend fun DSLContext.isCustom(id: CollectionId): Boolean =
        fetchCountAsync(TITLE_COLLECTION, TITLE_COLLECTION.ID.eq(id), TITLE_COLLECTION.FILTER.isNull) > 0

    /** The position of the last title, 0 without any. */
    private suspend fun DSLContext.findEnd(id: CollectionId): Int =
        select(coalesce(max(TITLE_COLLECTION_ITEM.POSITION), 0))
            .from(TITLE_COLLECTION_ITEM)
            .where(TITLE_COLLECTION_ITEM.COLLECTION_ID.eq(id))
            .awaitInto<Int>()
            .single()

    private fun isItem(
        id: CollectionId,
        metadataId: MetadataId,
    ): Condition = TITLE_COLLECTION_ITEM.COLLECTION_ID.eq(id).and(TITLE_COLLECTION_ITEM.METADATA_ID.eq(metadataId))

    private fun isInLibrary(
        access: ContentAccess,
        libraryId: LibraryId?,
    ) = if (libraryId == null) inline(true) else field(hasTitleFile(access, libraryId))
}

internal fun List<MediaCollection>.sortedByName(): List<MediaCollection> = sortedWith(compareBy({ it.name.toSortText() }, { it.id.value }))
