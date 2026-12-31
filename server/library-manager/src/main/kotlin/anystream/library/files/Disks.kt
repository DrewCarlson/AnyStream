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
package anystream.library.files

import java.nio.file.FileStore
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs

private const val ZFS = "zfs"

/** What a container has of the disk below it. */
private const val OVERLAY = "overlay"

/** Their file systems can have a name for each folder that is shared, although all of them are on the same disk. */
private val SHARED_TYPES = setOf("nfs", "nfs4", "cifs", "smb3", "smbfs", "9p", "virtiofs", "btrfs", "apfs")

/** The disk is asked once for each of its folders, and something can be written in between. */
private const val FREE_BYTES_TOLERANCE = 100_000_000L

/** A disk, or everything that shares its space with others. */
class DiskUsage(
    /** Those that were looked for. */
    val folders: List<Path>,
    /** Only what the server can see of a pool: other parts of it can use some space as well. */
    val totalBytes: Long,
    val freeBytes: Long,
)

/**
 * The same for all folders of a disk or a pool, also when they are mounted one by one, like those of a container. Java only calls
 * those file systems equal that are mounted at the same place.
 */
fun findDiskId(folder: Path): String = Files.getFileStore(folder).findDiskId(folder)

private fun FileStore.findDiskId(folder: Path): String {
    // All file systems of a pool share its space.
    val name = if (type() == ZFS) name().substringBefore('/') else name()
    // On Windows, two disks can have the same name.
    return "${folder.toAbsolutePath().root}$name"
}

/** The disks of the [folders], each one once. Folders that are missing or can't be read are left out. */
fun findDisks(folders: Collection<Path>): List<DiskUsage> =
    groupByDisk(folders.distinct().mapNotNull { folder -> runCatching { Files.getFileStore(folder) }.getOrNull()?.let { folder to it } })

private class MeasuredStore(
    val folder: Path,
    val diskId: String,
    val name: String,
    val type: String,
    val totalBytes: Long,
    val freeBytes: Long,
) {
    fun sharesSpaceWith(other: MeasuredStore): Boolean = diskId == other.diskId || (canHaveOtherName(other) && hasSameSpace(other))

    private fun canHaveOtherName(other: MeasuredStore): Boolean =
        type == OVERLAY || other.type == OVERLAY ||
            (type == other.type && (type in SHARED_TYPES || (isWindowsShare && other.isWindowsShare)))

    /** Windows only tells the type of the disk behind it. */
    private val isWindowsShare: Boolean get() = "${folder.toAbsolutePath().root}".startsWith("""\\""")

    /** Two that are full aren't the same for that. */
    private fun hasSameSpace(other: MeasuredStore): Boolean =
        freeBytes > FREE_BYTES_TOLERANCE && abs(freeBytes - other.freeBytes) <= FREE_BYTES_TOLERANCE
}

internal fun groupByDisk(stores: List<Pair<Path, FileStore>>): List<DiskUsage> {
    val measured = stores.mapNotNull { (folder, store) ->
        runCatching {
            MeasuredStore(folder, store.findDiskId(folder), store.name(), store.type(), store.totalSpace, store.usableSpace)
        }.getOrNull()
    }
    val disks = mutableListOf<MutableList<MeasuredStore>>()
    for (store in measured) {
        val disk = disks.find { disk -> disk.any(store::sharesSpaceWith) }
        if (disk != null) disk += store else disks += mutableListOf(store)
    }
    return disks.map { disk ->
        // A file system of a pool can have a limit of its own, and less left than the pool.
        val freeBytes = disk.maxOf { it.freeBytes }
        // Each file system of a pool only counts its own files, and what is free for all of them.
        val parts = disk.distinctBy { if (it.type == ZFS) it.name else it.totalBytes }
        DiskUsage(
            folders = disk.map { it.folder },
            totalBytes = freeBytes + parts.sumOf { it.totalBytes - it.freeBytes },
            freeBytes = freeBytes,
        )
    }
}
