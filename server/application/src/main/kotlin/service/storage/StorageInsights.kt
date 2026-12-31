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
package anystream.service.storage

import anystream.db.DownloadConversionDao
import anystream.db.FolderSize
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PreparedVersionDao
import anystream.db.SettingsDao
import anystream.db.StorageDao
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.jobs.PreviewStore
import anystream.library.files.findDisks
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.PreparedVersionState
import anystream.models.api.StorageDisk
import anystream.models.api.StorageFiles
import anystream.models.api.StorageFolder
import anystream.models.api.StorageLibrary
import anystream.models.api.StorageOverview
import anystream.models.api.StorageTitle
import anystream.models.api.StorageTitles
import anystream.models.api.StorageVersion
import anystream.models.api.StorageVersions
import anystream.models.api.StorageVersionsResponse
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.time.Instant

/** Tells what takes space on the server, for those who manage the libraries. */
@SingleIn(ServerScope::class)
@Inject
class StorageInsights(
    private val dao: StorageDao,
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val downloadDao: DownloadConversionDao,
    private val preparedDao: PreparedVersionDao,
    private val previewStore: PreviewStore,
    private val settings: SettingsDao,
    @param:Named(DATA_PATH)
    private val dataPath: Path,
    private val fs: FileSystem,
) {
    suspend fun findOverview(access: ContentAccess): StorageOverview {
        val sizes = dao.findFolderSizes(access)
        val sizesByLibrary = sizes.groupBy(FolderSize::libraryId)
        val libraries = libraryDao.fetchLibraries().filter { access.allowsLibrary(it.id) }.map { library ->
            val folders = sizesByLibrary[library.id].orEmpty()
            StorageLibrary(library.id, library.name, library.mediaKind, folders.sumOf { it.sizeBytes }, folders.sumOf { it.files })
        }
        val folders = findLibraryFolders(sizes, access)
        val (disks, previews) = withContext(IO) { groupByDisk(folders) to previewStore.findSizes() }
        return StorageOverview(
            libraries = libraries.sortedByDescending { it.sizeBytes },
            disks = disks,
            downloads = StorageFiles(downloadDao.fetchUsedBytes(), downloadDao.findReadyIds().size),
            preparedVersions = StorageFiles(
                sizeBytes = preparedDao.fetchUsedBytes(),
                files = preparedDao.countByState()[PreparedVersionState.READY] ?: 0,
            ),
            previews = StorageFiles(previews.sum(), previews.size),
            arePreviewsEnabled = settings.get(ServerSettings.CreatePreviews),
        )
    }

    /** What is below each folder that was added to a library, which can contain one of another library. */
    private suspend fun findLibraryFolders(
        sizes: List<FolderSize>,
        access: ContentAccess,
    ): List<StorageFolder> {
        val roots = libraryDao.fetchLibraryRootDirectories().mapNotNull { root ->
            root.libraryId.takeIf(access::allowsLibrary)?.let { it to fs.getPath(root.filePath) }
        }
        val sizeByRoot = sizes
            .groupingBy { size ->
                val path = fs.getPath(size.path)
                roots
                    .filter { (libraryId, root) -> libraryId == size.libraryId && path.startsWith(root) }
                    .maxByOrNull { (_, root) -> root.nameCount }
            }.fold(0L) { sum, size -> sum + size.sizeBytes }
        return roots.map { root -> StorageFolder(root.first, "${root.second}", sizeByRoot[root] ?: 0) }
    }

    private fun groupByDisk(folders: List<StorageFolder>): List<StorageDisk> {
        val paths = folders.groupBy { fs.getPath(it.path) }
        // A path is also a list of its parts, which plus would add.
        val disks = findDisks(paths.keys.plusElement(dataPath))
        val found = disks.map { disk ->
            StorageDisk(
                folders = disk.folders.flatMap { paths[it].orEmpty() },
                hasServerFiles = dataPath in disk.folders,
                totalBytes = disk.totalBytes,
                freeBytes = disk.freeBytes,
            )
        }
        val readable = disks.flatMap { it.folders }.toSet()
        val missing = paths.filterKeys { it !in readable }.values.flatten()
        val isServerMissing = dataPath !in readable
        return if (missing.isEmpty() && !isServerMissing) found else found + StorageDisk(missing, isServerMissing)
    }

    /** @param unusedSince only titles that nobody watched and that got no video since then. */
    suspend fun findTitles(
        libraryId: LibraryId?,
        access: ContentAccess,
        unusedSince: Instant?,
        offset: Int,
        limit: Int,
    ): StorageTitles {
        val all = dao.findTitles(libraryId, access, unusedSince)
        val page = all.drop(offset).take(limit)
        val names = metadataDao.findAllByIds(page.map { it.id }).associate { it.id to it.title }
        return StorageTitles(
            titles = page.map { StorageTitle(it.id, names[it.id].orEmpty(), it.sizeBytes, it.files, it.lastWatchedAt) },
            total = all.size,
        )
    }

    suspend fun findVersions(
        libraryId: LibraryId?,
        access: ContentAccess,
        offset: Int,
        limit: Int,
    ): StorageVersionsResponse {
        val all = dao.findTitlesWithVersions(libraryId, access)
        val page = all.drop(offset).take(limit)
        val files = dao.findVersions(page, libraryId, access)
        val streams = mediaLinkDao.findStreamEncodings(files.map(MediaLink::id))
        val filesByTitle = files.groupBy(MediaLink::metadataId)
        val titles = metadataDao.findAllByIds(page).associateBy { it.id }
        val shows = metadataDao.findAllByIds(titles.values.mapNotNull { it.rootId }.distinct()).associateBy { it.id }
        return StorageVersionsResponse(
            titles = page.mapNotNull { id ->
                val title = titles[id] ?: return@mapNotNull null
                StorageVersions(
                    id = id,
                    title = title.title.orEmpty(),
                    showTitle = title.rootId?.let(shows::get)?.title,
                    season = title.parentIndex,
                    episode = title.index,
                    files = filesByTitle[id].orEmpty().map { StorageVersion(it, streams[it.id].orEmpty()) },
                )
            },
            total = all.size,
        )
    }
}
