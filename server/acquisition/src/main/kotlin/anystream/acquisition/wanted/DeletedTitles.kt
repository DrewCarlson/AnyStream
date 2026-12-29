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
package anystream.acquisition.wanted

import anystream.db.DeletedTitleDao
import anystream.db.LibraryDao
import anystream.db.isGrantedByServer
import anystream.di.ServerScope
import anystream.library.files.LibraryFiles
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.nio.file.FileSystem

/** The only place that decides whether a title counts as deleted. What the server grants by itself never brings it back. */
@SingleIn(ServerScope::class)
@Inject
class DeletedTitles(
    private val dao: DeletedTitleDao,
    private val libraryDao: LibraryDao,
    private val library: LibraryFiles,
    private val fs: FileSystem,
) {
    /**
     * Those of these movies and episodes that have no file in any library because somebody has deleted it. One that was replaced,
     * moved or renamed isn't deleted, and neither is one whose disk is away.
     */
    suspend fun find(ids: Collection<MetadataId>): Set<MetadataId> {
        val lost = dao.find(ids)
        val disks = CheckedDisks(libraryDao, library, fs)
        return lost.deleted + lost.missing.filterValues { paths -> paths.any { disks.isConnected(it) } }.keys
    }

    /** The same as far as it matters for these [requests]. What a person has said yes to comes back. */
    internal suspend fun findOf(
        requests: Collection<MediaRequestRow>,
        ids: Collection<MetadataId>,
    ): Set<MetadataId> = if (requests.any { it.isGrantedByServer }) find(ids) else emptySet()
}
