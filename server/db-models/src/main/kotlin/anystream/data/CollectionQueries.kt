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
package anystream.data

import anystream.db.CollectionDao
import anystream.db.LibraryTitle
import anystream.db.MetadataDao
import anystream.db.PlaylistDao
import anystream.db.SmartCollection
import anystream.db.TitleCollection
import anystream.db.sortedByName
import anystream.db.tables.references.METADATA_COLLECTION
import anystream.db.tables.references.TITLE_COLLECTION
import anystream.di.ServerScope
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaCollection
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.CollectionItem
import anystream.models.api.CollectionResponse
import anystream.models.api.Playlist
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import anystream.models.toMovieModel
import anystream.models.toTvShowModel
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.Condition
import org.jooq.Field
import org.jooq.impl.DSL.and
import org.jooq.impl.DSL.noCondition

private const val POSTER_COUNT = 4

/** An automatic collection isn't worth more than its movie before the second one. */
private const val MIN_AUTOMATIC_SIZE = 2

/** Titles beyond these aren't played, nobody would notice. */
private const val MAX_PLAYED_TITLES = 500

/**
 * Collections as users see them. Without the right to edit them, those that have nothing for the user are missing.
 *
 * @see CollectionDao for the kinds of collections.
 */
@SingleIn(ServerScope::class)
@Inject
class CollectionQueries(
    private val collectionDao: CollectionDao,
    private val metadataDao: MetadataDao,
    private val playlistDao: PlaylistDao,
    private val queries: MetadataDbQueries,
    private val userMediaStateQueries: UserMediaStateQueries,
) {
    /**
     * By their names.
     *
     * @param libraryId only those with titles in this library, null for all.
     * @param type null for all types.
     */
    suspend fun findAll(
        userId: UserId,
        access: ContentAccess,
        canEdit: Boolean,
        libraryId: LibraryId? = null,
        type: CollectionType? = null,
    ): List<MediaCollection> = findAll(userId, access, canEdit, libraryId, type) { noCondition() }

    /** Those whose name contains every one of [words]. */
    suspend fun search(
        words: List<String>,
        userId: UserId,
        access: ContentAccess,
        limit: Int,
    ): List<MediaCollection> {
        if (words.isEmpty()) return emptyList()
        return findAll(userId, access, canEdit = false) { name -> and(words.map(name::containsIgnoreCase)) }.take(limit)
    }

    private suspend fun findAll(
        userId: UserId,
        access: ContentAccess,
        canEdit: Boolean,
        libraryId: LibraryId? = null,
        type: CollectionType? = null,
        condition: (name: Field<String?>) -> Condition,
    ): List<MediaCollection> {
        fun includes(other: CollectionType) = type == null || type == other
        return buildList {
            if (includes(CollectionType.AUTOMATIC)) {
                collectionDao
                    .findAutomatic(access, libraryId, condition(METADATA_COLLECTION.NAME))
                    .filter { it.sizeInLibrary >= MIN_AUTOMATIC_SIZE }
                    .mapTo(this, TitleCollection::toModel)
            }
            if (includes(CollectionType.CUSTOM)) {
                collectionDao
                    .findCustom(access, libraryId, condition(TITLE_COLLECTION.NAME))
                    .filter { it.sizeInLibrary > 0 || (canEdit && it.titleIds.isEmpty()) }
                    .mapTo(this, TitleCollection::toModel)
            }
            if (includes(CollectionType.SMART)) {
                collectionDao
                    .findSmart(access, libraryId, condition(TITLE_COLLECTION.NAME))
                    .mapNotNullTo(this) { it.toModel(userId, access, canEdit) }
            }
        }.sortedByName()
    }

    /** Null when nothing in it is meant for the user. */
    private suspend fun SmartCollection.toModel(
        userId: UserId,
        access: ContentAccess,
        canEdit: Boolean,
    ): MediaCollection? {
        val posterIds = metadataDao.findNewestTitles(titleType, libraryId, access, query, userId, limit = POSTER_COUNT)
        return if (posterIds.isNotEmpty() || canEdit || hasTitles(access)) toModel(posterIds) else null
    }

    /** Whether there are titles for the user. It stays when all of them were watched. */
    private suspend fun SmartCollection.hasTitles(access: ContentAccess): Boolean =
        metadataDao.findNewestTitles(titleType, libraryId, access, query.copy(watched = null), userId = null, limit = 1).isNotEmpty()

    /** @param limit 0 for all titles after [offset]. */
    suspend fun find(
        id: CollectionId,
        userId: UserId,
        access: ContentAccess,
        canEdit: Boolean,
        offset: Int = 0,
        limit: Int = 0,
    ): CollectionResponse? {
        val (collection, titleIds) = findTitles(id, userId, access, canEdit) ?: return null
        val ids = titleIds.drop(offset).take(if (limit == 0) titleIds.size else limit)
        val titles = metadataDao.findAllByIds(ids).associateBy(Metadata::id)
        val movieIds = ids.filter { titles[it]?.mediaType == MediaType.MOVIE }
        val files = queries.findFirstFiles(movieIds, access, userId)
        val items = ids.mapNotNull(titles::get).map { title ->
            if (title.mediaType == MediaType.MOVIE) {
                CollectionItem(movie = title.toMovieModel(), mediaLinkId = files[title.id]?.id)
            } else {
                CollectionItem(tvShow = title.toTvShowModel())
            }
        }
        return CollectionResponse(
            collection = collection,
            items = items,
            total = titleIds.size,
            userStates = userMediaStateQueries.findStates(userId, access, titles = movieIds, shows = ids - movieIds.toSet()),
        )
    }

    /** The collection like a playlist, with the episodes of its shows. */
    suspend fun findPlaylist(
        id: CollectionId,
        userId: UserId,
        access: ContentAccess,
    ): PlaylistResponse? {
        val (collection, titleIds) = findTitles(id, userId, access, canEdit = false) ?: return null
        val items = playlistDao.findItemsOf(titleIds.take(MAX_PLAYED_TITLES), access)
        val ids = items.map(PlaylistItem::metadataId)
        val files = queries.findFirstFiles(ids, access, userId)
        return PlaylistResponse(
            playlist = Playlist(UserListId(id.value), collection.name, items.size),
            items = items.map { PlaylistItem(it.metadataId, it.title, it.episode, it.year, files[it.metadataId]?.id) },
            userStates = userMediaStateQueries.findStates(userId, access, titles = ids),
        )
    }

    private suspend fun findTitles(
        id: CollectionId,
        userId: UserId,
        access: ContentAccess,
        canEdit: Boolean,
    ): Pair<MediaCollection, List<MetadataId>>? {
        val smart = collectionDao.findSmart(access, condition = TITLE_COLLECTION.ID.eq(id)).singleOrNull()
        if (smart != null) {
            val titleIds = metadataDao
                .findLibraryTitles(smart.titleType, smart.libraryId, access, smart.query, userId)
                .map(LibraryTitle::id)
            if (titleIds.isEmpty() && !canEdit && !smart.hasTitles(access)) return null
            return smart.toModel(titleIds) to titleIds
        }
        val collection = collectionDao.findCustom(access, condition = TITLE_COLLECTION.ID.eq(id)).singleOrNull()
            ?: collectionDao.findAutomatic(access, condition = METADATA_COLLECTION.ID.eq(id)).singleOrNull()
            ?: return null
        if (collection.titleIds.isEmpty() && !canEdit) return null
        return collection.toModel() to collection.titleIds
    }
}
