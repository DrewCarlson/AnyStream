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

import anystream.data.isWatched
import anystream.db.tables.records.MetadataRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.TAG
import anystream.db.util.*
import anystream.db.util.awaitFirstOrNullInto
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.Genre
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.Record1
import org.jooq.Select
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.lower
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select

internal val PLAYABLE_DESCRIPTORS = Descriptor.entries.filter { it.isMediaFileLink() }

/** Movies and episodes with a file to play. */
internal fun playableIds(): Select<Record1<MetadataId?>> =
    select(MEDIA_LINK.METADATA_ID)
        .from(MEDIA_LINK)
        .where(MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS), isPresent())
        .unionAll(
            select(MEDIA_LINK_EPISODE.METADATA_ID)
                .from(MEDIA_LINK_EPISODE)
                .join(MEDIA_LINK)
                .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
                .where(isPresent()),
        )

/** Movies and shows with a file to play, in [libraryId] or in any library. */
internal fun playableTitleIds(libraryId: LibraryId? = null): Select<Record1<MetadataId?>> {
    val directories = select(DIRECTORY.ID).from(DIRECTORY).where(DIRECTORY.LIBRARY_ID.eq(libraryId))
    return select(coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID))
        .from(MEDIA_LINK)
        .where(
            MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
            isPresent(),
            if (libraryId == null) noCondition() else MEDIA_LINK.DIRECTORY_ID.`in`(directories),
        )
}

@SingleIn(ServerScope::class)
@Inject
class MetadataDao(
    private val db: DSLContext,
) {
    suspend fun findAllByParentIdAndType(
        parentId: MetadataId,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.PARENT_ID.eq(parentId),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitInto()
    }

    suspend fun findAllByRootIdAndType(
        rootId: MetadataId,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ROOT_ID.eq(rootId),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitInto()
    }

    suspend fun findAllByRootIdAndParentIndexAndType(
        rootId: MetadataId,
        parentIndex: Int,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ROOT_ID.eq(rootId),
                METADATA.PARENT_INDEX.eq(parentIndex),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitInto()
    }

    suspend fun findByIdAndType(
        id: MetadataId,
        type: MediaType,
    ): Metadata? {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ID.eq(id),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitFirstOrNullInto()
    }

    suspend fun findAllByIdsAndType(
        ids: List<MetadataId>,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ID.`in`(ids),
                METADATA.MEDIA_TYPE.eq(type),
            ).awaitInto()
    }

    suspend fun findAllByIds(ids: Collection<MetadataId>): List<Metadata> {
        if (ids.isEmpty()) return emptyList()
        return db
            .selectFrom(METADATA)
            .where(METADATA.ID.`in`(ids))
            .awaitInto()
    }

    /** The movies and shows of [ids] with something to play, newest first. */
    suspend fun findPlayableTitles(ids: List<MetadataId>): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(
                METADATA.ID.`in`(ids),
                METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW),
                METADATA.ID.`in`(playableTitleIds()),
            ).orderBy(METADATA.FIRST_AVAILABLE_AT.desc().nullsLast(), lower(METADATA.TITLE), METADATA.ID)
            .awaitInto()
    }

    suspend fun find(metadataId: MetadataId): Metadata? {
        return db
            .selectFrom(METADATA)
            .where(METADATA.ID.eq(metadataId))
            .awaitFirstOrNullInto()
    }

    suspend fun findRootIdOrSelf(metadataId: MetadataId): MetadataId? {
        return db
            .select(coalesce(METADATA.ROOT_ID, METADATA.ID))
            .from(METADATA)
            .where(METADATA.ID.eq(metadataId))
            .awaitFirstOrNullInto()
    }

    suspend fun findType(metadataId: MetadataId): MediaType? {
        return db
            .select(METADATA.MEDIA_TYPE)
            .from(METADATA)
            .where(METADATA.ID.eq(metadataId))
            .awaitFirstOrNullInto()
    }

    /** The newest titles of [type] with something to play. */
    suspend fun findRecentlyAdded(
        type: MediaType,
        limit: Int,
    ): List<Metadata> {
        return db
            .select(METADATA)
            .from(METADATA)
            .where(METADATA.MEDIA_TYPE.eq(type), METADATA.ID.`in`(playableTitleIds()))
            .orderBy(METADATA.CREATED_AT.desc())
            .limit(limit)
            .awaitInto()
    }

    /**
     * The titles of [type] that match [query], in its order.
     *
     * @param libraryId Only titles with a playable file in this library, null for all.
     * @param userId Whose watched titles [LibraryQuery.watched] refers to.
     */
    suspend fun findLibraryTitles(
        type: MediaType,
        libraryId: LibraryId?,
        query: LibraryQuery = LibraryQuery(),
        userId: UserId? = null,
    ): List<LibraryTitle> {
        val conditions = listOfNotNull(
            METADATA.MEDIA_TYPE.eq(type),
            libraryId?.let { METADATA.ID.`in`(playableTitleIds(it)) },
            query.contentRating?.let(METADATA.CONTENT_RATING::eq),
            query.genre?.let { genre ->
                METADATA.ID.`in`(
                    select(METADATA_GENRE.METADATA_ID).from(METADATA_GENRE).where(METADATA_GENRE.GENRE_ID.eq(genre)),
                )
            },
            query.watched?.let { watched -> userId?.let { isWatched(it, type, watched) } },
        )
        return db
            .select(
                METADATA.ID,
                METADATA.TITLE,
                METADATA.FIRST_AVAILABLE_AT,
                METADATA.CREATED_AT,
                METADATA.RUNTIME,
                METADATA.TMDB_RATING,
                METADATA.CONTENT_RATING,
            ).from(METADATA)
            .where(conditions)
            .fetchAsync()
            .await()
            .map { (id, title, releasedAt, addedAt, runtime, rating, contentRating) ->
                LibraryTitle(id!!, title.orEmpty(), releasedAt, addedAt!!, runtime, rating, contentRating)
            }.filter { query.decade == null || it.decade == query.decade }
            .sortedWith(query.comparator())
    }

    suspend fun findLibraryFilters(
        type: MediaType,
        libraryId: LibraryId,
    ): LibraryFilters {
        val titles = findLibraryTitles(type, libraryId)
        val genres = db
            .selectDistinct(TAG.ID, TAG.NAME, TAG.TMDB_ID)
            .from(METADATA)
            .join(METADATA_GENRE)
            .on(METADATA_GENRE.METADATA_ID.eq(METADATA.ID))
            .join(TAG)
            .on(TAG.ID.eq(METADATA_GENRE.GENRE_ID))
            .where(METADATA.MEDIA_TYPE.eq(type), METADATA.ID.`in`(playableTitleIds(libraryId)))
            .fetchAsync()
            .await()
            .map { (id, name, tmdbId) -> Genre(id!!, name!!, tmdbId) }
        return LibraryFilters(
            genres = genres.sortedBy { it.name.lowercase() },
            decades = titles.mapNotNull(LibraryTitle::decade).distinct().sortedDescending(),
            contentRatings = titles.mapNotNull { it.contentRating?.ifBlank { null } }.distinct().sorted(),
        )
    }

    suspend fun findByTmdbIdAndType(
        tmdbId: Int,
        type: MediaType,
    ): Metadata? {
        return db
            .selectFrom(METADATA)
            .where(METADATA.TMDB_ID.eq(tmdbId))
            .and(METADATA.MEDIA_TYPE.eq(type))
            .awaitFirstOrNullInto()
    }

    suspend fun findAllByTmdbIdsAndType(
        tmdbId: List<Int>,
        type: MediaType,
    ): List<Metadata> {
        return db
            .selectFrom(METADATA)
            .where(METADATA.TMDB_ID.`in`(tmdbId))
            .and(METADATA.MEDIA_TYPE.eq(type))
            .awaitInto()
    }

    suspend fun count(): Long {
        return db.fetchCountAsync(METADATA).toLong()
    }

    suspend fun countByType(type: MediaType): Long {
        return db.fetchCountAsync(METADATA, METADATA.MEDIA_TYPE.eq(type)).toLong()
    }

    suspend fun countSeasonsForTvShow(showId: MetadataId): Int {
        return db.fetchCountAsync(
            METADATA,
            METADATA.PARENT_ID.eq(showId),
            METADATA.INDEX.gt(0),
        )
    }

    suspend fun insertMetadata(metadata: Metadata): MetadataId {
        val newMetadata: Metadata = db.newRecordAsync(METADATA, MetadataRecord(metadata))
        return newMetadata.id
    }

    suspend fun insertMetadata(metadata: List<Metadata>) {
        db
            .batchInsert(metadata.map { MetadataRecord(it) })
            .executeAsync()
            .await()
    }

    /** Find the canonical row by its provider-scoped remote id (e.g. `wire:movie:77`). */
    suspend fun findByRemoteId(remoteId: String): Metadata? {
        return db
            .selectFrom(METADATA)
            .where(METADATA.REMOTE_ID.eq(remoteId))
            .awaitFirstOrNullInto()
    }

    suspend fun deleteById(metadataId: MetadataId) {
        db
            .delete(METADATA)
            .where(METADATA.ID.eq(metadataId))
            .awaitFirstOrNull()
    }

    suspend fun deleteByRootId(rootId: MetadataId) {
        db
            .delete(METADATA)
            .where(METADATA.ROOT_ID.eq(rootId))
            .awaitFirstOrNull()
    }
}
