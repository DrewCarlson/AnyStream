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
package anystream.acquisition.decision

import anystream.acquisition.importing.FileOperations
import anystream.acquisition.importing.resolveBelow
import anystream.db.AcquisitionDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.SettingsDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.library.files.LibraryFiles
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.DownloadProtocol
import anystream.models.LibraryId
import anystream.models.LibraryImportRow
import anystream.models.WantedVersionRow
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory

private const val GB = 1_000_000_000L

/** The data is still coming, or a person has to look at it first. */
private val UNFINISHED_STATES = setOf(
    AcquisitionState.SENDING,
    AcquisitionState.CHECKING,
    AcquisitionState.DOWNLOADING,
    AcquisitionState.NEEDS_ATTENTION,
)

class DiskSpace(
    /** The folder of the library. */
    val folder: String,
    /** The same for all folders on this disk, so that its space isn't counted twice. */
    val diskId: String,
    val freeBytes: Long,
    /** What running downloads still need of it. */
    val reservedBytes: Long,
)

/**
 * @property state also disconnected when only the disk with a file of the title is.
 * @property space null when the library isn't connected, or when its disk doesn't say it.
 */
internal class LibrarySpace(
    val state: LibraryState,
    val space: DiskSpace?,
)

/** The downloads and disks as they were when somebody started to look. Not for several coroutines at once. */
internal class SpaceSnapshot(
    val downloads: List<AcquisitionRow>,
    /** What has to stay free on each disk. */
    val keptBytes: Long,
) {
    class Disk(
        val id: String,
        val freeBytes: Long?,
    )

    /** Null for folders that aren't connected. */
    val disks = HashMap<Path, Disk?>()

    /** What still comes to each disk with a library. */
    var importedBytes: Map<String, Long>? = null
}

/**
 * Whether the disks have room for something that nobody has picked. Downloads that a person chose don't wait for others, so these
 * have to leave room for everything that is still coming.
 */
@SingleIn(ServerScope::class)
@Inject
class SpaceCheck(
    private val acquisitionDao: AcquisitionDao,
    private val libraryDao: LibraryDao,
    private val importDao: LibraryImportDao,
    private val wantedDao: WantedTitleDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val settingsDao: SettingsDao,
    private val files: LibraryFiles,
    private val operations: FileOperations,
    private val fs: FileSystem,
) {
    /** Where files of the version go. Null when the disk isn't connected or can't be asked. */
    suspend fun find(version: WantedVersionRow): DiskSpace? = findOfLibrary(version.libraryId, version, openSnapshot()).space

    /** @param before the download that wants to know. Those of the server that wait behind it don't count, or none could ever go on. */
    internal suspend fun openSnapshot(before: AcquisitionRow? = null): SpaceSnapshot =
        SpaceSnapshot(
            downloads = acquisitionDao.findOpen().filter { before == null || (it.id != before.id && !it.isWaitingBehind(before)) },
            keptBytes = (settingsDao.get(ServerSettings.KeptFreeSpace) * GB).toLong(),
        )

    private fun AcquisitionRow.isWaitingBehind(other: AcquisitionRow): Boolean =
        chosenBy == ChosenBy.SERVER &&
            (state == AcquisitionState.SENDING || state == AcquisitionState.CHECKING) &&
            compareValuesBy(this, other, { it.createdAt }, { it.id.value }) > 0

    /** What all running downloads still need on the disk of the clients, which is taken for the same one. */
    internal fun countComingBytes(snapshot: SpaceSnapshot): Long =
        snapshot.downloads
            .filter { it.state in UNFINISHED_STATES && it.completedAt == null }
            .sumOf { download ->
                val left = download.leftBytes ?: download.sizeBytes ?: 0L
                // The archives stay until everything is unpacked.
                if (download.protocol == DownloadProtocol.USENET) left + (download.sizeBytes ?: left) else left
            }

    /** @param version null when the title has none yet. */
    internal suspend fun findOfLibrary(
        libraryId: LibraryId,
        version: WantedVersionRow?,
        snapshot: SpaceSnapshot,
    ): LibrarySpace {
        val settings = importDao.find(libraryId)
        val place = findPlace(libraryId, version, settings)
        val disk = place?.let { findDisk(it, snapshot) } ?: return LibrarySpace(LibraryState.DISCONNECTED, null)
        val space = disk.freeBytes?.let { DiskSpace(place.root.toString(), disk.id, it, countImportedBytes(disk.id, snapshot)) }
        val state = when {
            version != null && hasUnseenFile(version) -> LibraryState.DISCONNECTED
            settings == null -> LibraryState.NOT_SET_UP
            else -> LibraryState.READY
        }
        return LibrarySpace(state, space)
    }

    /** A folder of the library can be a disk of its own, and then the file isn't deleted. */
    private suspend fun hasUnseenFile(version: WantedVersionRow): Boolean =
        releaseDao.findMissingVideos(version.libraryId, listOf(version.metadataId)).any { link ->
            link.filePath?.let { !files.isConnected(fs.getPath(it)) } == true
        }

    /** The files of everything that isn't in its library yet. */
    private suspend fun countImportedBytes(
        diskId: String,
        snapshot: SpaceSnapshot,
    ): Long {
        val known = snapshot.importedBytes ?: findImportedBytes(snapshot).also { snapshot.importedBytes = it }
        return known[diskId] ?: 0
    }

    private suspend fun findImportedBytes(snapshot: SpaceSnapshot): Map<String, Long> {
        val waiting = snapshot.downloads.filter { it.metadataId != null && it.libraryId != null && it.importedAt == null }
        val versions = wantedDao
            .findAll(waiting.mapNotNull { it.metadataId }.distinct())
            .flatMap { it.versions }
            .associateBy { it.id }
        val settings = importDao.findAll().associateBy { it.libraryId }
        return waiting
            .groupBy { it.libraryId!! to it.versionId }
            .mapNotNull { (key, downloads) ->
                val (libraryId, versionId) = key
                val place = findPlace(libraryId, versionId?.let(versions::get), settings[libraryId])
                place?.let { findDisk(it, snapshot) }?.let { disk -> disk.id to downloads.sumOf { it.sizeBytes ?: 0L } }
            }.groupBy({ it.first }, { it.second })
            .mapValues { (_, sizes) -> sizes.sum() }
    }

    private class Place(
        val root: Path,
        /** Doesn't have to exist. */
        val folder: Path,
    )

    /** The same place that the import finds, see [anystream.acquisition.importing.ImportTargets.findLocation]. */
    private suspend fun findPlace(
        libraryId: LibraryId,
        version: WantedVersionRow?,
        settings: LibraryImportRow?,
    ): Place? {
        val directories = libraryDao.fetchLibraryRootDirectories(libraryId)
        val roots = directories.map { fs.getPath(it.filePath) }.sorted()
        val chosenId = version?.directoryId ?: settings?.directoryId
        val chosen = directories.find { it.id == chosenId }?.let { fs.getPath(it.filePath) }
        val default = chosen ?: roots.firstOrNull() ?: return null
        val choices = if (version?.directoryId != null) listOf(default) else (listOf(default) + roots).distinct()

        val named = version?.folder?.ifBlank { null }
        if (named != null) {
            val places = choices.mapNotNull { root -> root.resolveBelow(named)?.let { Place(root, it) } }
            return runInterruptible(Dispatchers.IO) { places.firstOrNull { it.folder.isDirectory() } } ?: places.firstOrNull()
        }
        val videos = version?.let { releaseDao.findVideos(libraryId, listOf(it.metadataId)) }.orEmpty()
        val present = videos.filter { it.release?.versionId == version?.id }.ifEmpty { videos }
        return present.firstNotNullOfOrNull { file ->
            val folder = file.link.filePath
                ?.let(fs::getPath)
                ?.parent ?: return@firstNotNullOfOrNull null
            choices.filter(folder::startsWith).maxByOrNull { it.nameCount }?.let { Place(it, folder) }
        } ?: Place(default, default)
    }

    /** Null when it isn't connected. An empty mount point has the space of another disk. */
    private suspend fun findDisk(
        place: Place,
        snapshot: SpaceSnapshot,
    ): SpaceSnapshot.Disk? {
        if (place.folder in snapshot.disks) return snapshot.disks[place.folder]
        val folder = runInterruptible(Dispatchers.IO) {
            generateSequence(place.folder) { it.parent }.takeWhile { it.startsWith(place.root) }.firstOrNull { it.isDirectory() }
        }
        val disk = folder?.takeIf { files.isConnected(it) }?.let { connected ->
            try {
                SpaceSnapshot.Disk(findDiskId(connected), operations.findFreeBytes(connected))
            } catch (_: IOException) {
                SpaceSnapshot.Disk(connected.toString(), freeBytes = null)
            }
        }
        snapshot.disks[place.folder] = disk
        return disk
    }

    private suspend fun findDiskId(folder: Path): String =
        runInterruptible(Dispatchers.IO) {
            val store = Files.getFileStore(folder)
            // All file systems of a pool share its space.
            val name = if (store.type() == "zfs") store.name().substringBefore('/') else store.name()
            // On Windows, two disks can have the same name.
            "${folder.toAbsolutePath().root}$name"
        }
}
