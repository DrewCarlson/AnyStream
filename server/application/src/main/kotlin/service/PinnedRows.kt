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
package anystream.service

import anystream.data.CollectionQueries
import anystream.data.MetadataDbQueries
import anystream.db.HomeLayoutDao
import anystream.db.MetadataDao
import anystream.db.PlaylistDao
import anystream.di.ServerScope
import anystream.library.LibraryReader
import anystream.models.CollectionId
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeRow
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.models.api.WatchlistItem
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

private const val ROW_SIZE = 20

/** Collections, playlists and libraries that users have added to their home screen. */
@SingleIn(ServerScope::class)
@Inject
class PinnedRows(
    private val homeLayoutDao: HomeLayoutDao,
    private val collectionQueries: CollectionQueries,
    private val playlistDao: PlaylistDao,
    private val metadataDao: MetadataDao,
    private val queries: MetadataDbQueries,
    private val libraryReader: LibraryReader,
) {
    /** What the user has added to [layout], without what is gone or not meant for them. A row can be empty. */
    suspend fun findRows(
        userId: UserId,
        access: ContentAccess,
        layout: List<HomeRow>,
    ): List<DiscoveryRow> = layout.mapNotNull { row -> PinnedRowId.parse(row.id)?.let { findRow(userId, access, it) } }

    /** The [layout] with the titles of [rows], and without the rows that the user has added but can't see. */
    fun nameRows(
        layout: List<HomeRow>,
        rows: List<DiscoveryRow>,
    ): List<HomeRow> {
        val titles = rows.associate { it.id to it.title }
        return layout.mapNotNull { row -> if (row.isPinned) titles[row.id]?.let { row.copy(title = it) } else row }
    }

    /** @return false when the user has too many rows, null when there is nothing to show. */
    suspend fun pin(
        userId: UserId,
        access: ContentAccess,
        id: PinnedRowId,
    ): Boolean? {
        findRow(userId, access, id) ?: return null
        if (homeLayoutDao.pin(userId, id)) return true
        // Nobody can see and remove rows whose target is gone, so they have to make room.
        val layout = homeLayoutDao.find(userId)
        val foundIds = findRows(userId, access, layout).map(DiscoveryRow::id)
        val lostIds = layout.map(HomeRow::id).filterNot(foundIds::contains).mapNotNull { PinnedRowId.parse(it) }
        homeLayoutDao.unpin(userId, lostIds.toSet())
        return homeLayoutDao.pin(userId, id)
    }

    private suspend fun findRow(
        userId: UserId,
        access: ContentAccess,
        id: PinnedRowId,
    ): DiscoveryRow? =
        when (id.type) {
            PinnedRowType.COLLECTION -> findCollection(userId, access, id)
            PinnedRowType.PLAYLIST -> findPlaylist(userId, access, id)
            PinnedRowType.LIBRARY -> findLibrary(userId, access, id)
        }

    private suspend fun findCollection(
        userId: UserId,
        access: ContentAccess,
        id: PinnedRowId,
    ): DiscoveryRow? {
        val response = collectionQueries.find(CollectionId(id.targetId), userId, access, canEdit = false, limit = ROW_SIZE)
            ?: return null
        val items = response.items.map { WatchlistItem(it.movie, it.tvShow, it.mediaLinkId) }
        return DiscoveryRow(id.toString(), response.collection.name, items)
    }

    /** Episodes are represented by their show. */
    private suspend fun findPlaylist(
        userId: UserId,
        access: ContentAccess,
        id: PinnedRowId,
    ): DiscoveryRow? {
        val playlist = playlistDao.find(userId, UserListId(id.targetId), access) ?: return null
        val titleIds = playlistDao.findItems(playlist.id, access).map { it.episode?.showId ?: it.metadataId }
        return DiscoveryRow(id.toString(), playlist.name, findItems(userId, access, titleIds.distinct()))
    }

    private suspend fun findLibrary(
        userId: UserId,
        access: ContentAccess,
        id: PinnedRowId,
    ): DiscoveryRow? {
        val library = libraryReader.getLibrary(LibraryId(id.targetId))?.takeIf { access.allowsLibrary(it.id) } ?: return null
        val type = when (library.mediaKind) {
            MediaKind.MOVIE -> MediaType.MOVIE
            MediaKind.TV -> MediaType.TV_SHOW
            else -> return null
        }
        val titleIds = metadataDao.findNewestTitles(type, library.id, access, LibraryQuery(), userId, ROW_SIZE)
        return DiscoveryRow(id.toString(), "Recently added in ${library.name}", findItems(userId, access, titleIds))
    }

    /** In the order of [titleIds]. */
    private suspend fun findItems(
        userId: UserId,
        access: ContentAccess,
        titleIds: List<MetadataId>,
    ): List<WatchlistItem> {
        val items = queries.findItems(userId, titleIds, access).associateBy(WatchlistItem::metadataId)
        return titleIds.mapNotNull(items::get).take(ROW_SIZE)
    }
}
