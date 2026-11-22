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
package anystream.library

import anystream.commands.LibraryCommand
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.media.scanner.MediaFileScanner
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaLink
import anystream.models.Metadata
import anystream.models.RunCause
import anystream.models.api.MissingFile
import anystream.models.api.MissingFilesResponse
import anystream.models.api.RemoveMissingFilesResponse
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private const val MAX_LISTED_FILES = 200
private const val DEFAULT_KEPT_DAYS = 30

/** Scans the library folders regularly, and removes the entries of files that are missing for a long time. */
@SingleIn(ServerScope::class)
@Inject
class LibraryMaintenance(
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val settings: SettingsDao,
    private val scanner: MediaFileScanner,
    private val coordinator: LibraryCoordinator,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** When the library folders were scanned as a whole, scans of folders in them don't count. */
    private val scannedAt = HashMap<DirectoryId, Long>()

    suspend fun run() {
        while (true) {
            try {
                tick(System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("Failed to check the libraries", e)
            }
            delay(1.hours)
        }
    }

    internal suspend fun tick(now: Long) {
        val missing = mediaLinkDao.findMissing()
        val keptDays = settings.getInt("libraries.trash_days", DEFAULT_KEPT_DAYS)
        if (keptDays > 0) {
            // Without a time the file was never seen since disconnected disks are recognized.
            val expired = missing.filter { it.modifiedAt != null && it.missingSince!! <= now - keptDays.days.inWholeMilliseconds }
            val removed = scanner.removeMissing(expired, force = false)
            if (removed > 0) logger.info("Removed {} files that were missing for {} days", removed, keptDays)
        }

        val interval = settings.getDuration("libraries.scan_interval", 24.hours)
        for (root in libraryDao.fetchLibraryRootDirectories()) {
            // Renamed files are only recognized by a stored version, so don't wait for it after an update.
            val isVersionMissing = root.id !in scannedAt && mediaLinkDao.hasUnknownVersion(root.filePath)
            val lastScan = scannedAt.getOrPut(root.id) { root.lastScannedAt ?: now }
            val isDue = interval.isPositive() && now - lastScan >= interval.inWholeMilliseconds
            if (!isDue && !isVersionMissing && missing.none { it.isBackIn(fs.getPath(root.filePath)) }) continue
            scannedAt[root.id] = now
            coordinator.submit(LibraryCommand.RescanDirectory(root.id), cause = RunCause.SCHEDULE)
        }
    }

    /** Connecting a disk again isn't always noticed. */
    private fun MediaLink.isBackIn(root: Path): Boolean {
        val path = fs.getPath(filePath ?: return false)
        if (!path.startsWith(root)) return false
        // Other files are found when the case is ignored, their real path ends differently.
        return runCatching { path.toRealPath().endsWith(root.relativize(path)) }.getOrDefault(false)
    }

    suspend fun findMissingFiles(libraryId: LibraryId): MissingFilesResponse {
        val missing = mediaLinkDao.findMissing(libraryId)
        val listed = missing.take(MAX_LISTED_FILES)
        val titles = metadataDao
            .findAllByIds(listed.mapNotNull { it.rootMetadataId ?: it.metadataId }.distinct())
            .associateBy(Metadata::id)
        return MissingFilesResponse(
            files = listed.map { link ->
                MissingFile(link.id, link.filePath.orEmpty(), link.missingSince!!, titles[link.rootMetadataId ?: link.metadataId]?.title)
            },
            total = missing.size,
            keptDays = settings.getInt("libraries.trash_days", DEFAULT_KEPT_DAYS),
        )
    }

    /** Remove all missing files of a library now, only files of library folders that can't be read are kept. */
    suspend fun removeMissingFiles(libraryId: LibraryId): RemoveMissingFilesResponse =
        withContext(Dispatchers.IO) {
            val missing = mediaLinkDao.findMissing(libraryId)
            val removed = scanner.removeMissing(missing, force = true)
            RemoveMissingFilesResponse(removed, kept = missing.size - removed)
        }
}
