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
package anystream.acquisition.importing

import anystream.db.AcquisitionDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.di.ServerScope
import anystream.library.files.LibraryFiles
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.DownloadProtocol
import anystream.models.ImportStep
import anystream.models.MediaLink
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile

/** Nobody would miss these videos. */
private val UNNEEDED_VIDEOS = setOf(AcquisitionReason.SAMPLE, AcquisitionReason.EXTRA)

/** The library has these subtitles already. */
private val UNNEEDED_SUBTITLES = setOf(AcquisitionReason.FILE_EXISTS)

/** Tells whether the files of a download can be deleted, since the library has everything that is worth keeping. */
@SingleIn(ServerScope::class)
@Inject
class RemovalCheck(
    private val dao: AcquisitionDao,
    private val mediaLinkDao: MediaLinkDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val library: LibraryFiles,
    private val downloadFiles: DownloadFiles,
    private val fs: FileSystem,
) {
    sealed interface Result {
        data object Removable : Result

        class Kept(
            val reason: AcquisitionKeptReason,
        ) : Result

        /** The disk of the library or the files of the download are away. */
        data object Unknown : Result
    }

    /** Looks at the files in the library again, whatever was stored about them. */
    suspend fun check(acquisition: AcquisitionRow): Result {
        val files = dao.findFiles(acquisition.id)
        if (!isCompletelyImported(files)) return Result.Kept(AcquisitionKeptReason.PARTLY_IMPORTED)
        val own = downloadFiles.find(acquisition)
        val results = files.mapNotNull { file ->
            when {
                file.step == ImportStep.DONE -> find(acquisition, file, own)
                file.isAsGoodInLibrary -> findOther(acquisition, file, own)
                else -> null
            }
        }
        // Without its files, one in the library could be the same. Only those of Usenet were moved.
        val isUnclear = own.isEmpty() && acquisition.protocol == DownloadProtocol.TORRENT
        return results.find { it is Result.Kept }
            ?: results.find { it == Result.Unknown }
            ?: if (isUnclear) Result.Unknown else Result.Removable
    }

    /** Without looking at the disk. */
    suspend fun isCompletelyImported(id: AcquisitionId): Boolean = isCompletelyImported(dao.findFiles(id))

    private fun isCompletelyImported(files: List<AcquisitionFileRow>): Boolean {
        val videos = files.filter { it.kind == AcquisitionFileKind.VIDEO }
        val present = videos.filter { it.step == ImportStep.DONE || it.isAsGoodInLibrary }.flatMap { it.metadataIds }.toSet()
        return videos.any { it.step == ImportStep.DONE } && files.all { it.isSettled(present) }
    }

    private suspend fun find(
        acquisition: AcquisitionRow,
        file: AcquisitionFileRow,
        own: List<Path>,
    ): Result {
        val result = findImported(file, own)
        if (result !is Result.Kept) return result
        // Subtitles go together with their video.
        val videos = if (file.kind == AcquisitionFileKind.VIDEO) {
            listOf(file)
        } else {
            dao.findFiles(acquisition.id).filter { it.kind == AcquisitionFileKind.VIDEO && it.metadataIds == file.metadataIds }
        }
        return videos.firstNotNullOfOrNull { findReplacement(it, own) } ?: result
    }

    private suspend fun findImported(
        file: AcquisitionFileRow,
        own: List<Path>,
    ): Result {
        val link = file.mediaLinkId?.let { mediaLinkDao.findById(it) }
        return link?.let { find(it, own, file.sizeBytes) } ?: Result.Kept(AcquisitionKeptReason.LIBRARY_FILE_MISSING)
    }

    /** A later download that has replaced the file. Null without one that is still there. */
    private suspend fun findReplacement(
        file: AcquisitionFileRow,
        own: List<Path>,
    ): Result? {
        val seen = mutableSetOf(file.acquisitionId)
        var replaced = listOf(file)
        while (replaced.isNotEmpty()) {
            replaced = replaced
                .flatMap { old -> old.mediaLinkId?.let { dao.findReplacements(it, old.acquisitionId) }.orEmpty() }
                .filter { it.step == ImportStep.DONE && it.metadataIds.containsAll(file.metadataIds) && seen.add(it.acquisitionId) }
            replaced.map { findImported(it, own) }.find { it !is Result.Kept }?.let { return it }
        }
        return null
    }

    private suspend fun findOther(
        acquisition: AcquisitionRow,
        file: AcquisitionFileRow,
        own: List<Path>,
    ): Result {
        val videos = acquisition.libraryId?.let { releaseDao.findVideos(it, file.metadataIds) }.orEmpty()
        val results = file.metadataIds.map { id ->
            val found = videos.filter { id in it.titleIds }.map { find(it.link, own, it.link.sizeBytes) }
            found.find { it == Result.Removable } ?: found.find { it == Result.Unknown }
        }
        return when {
            null in results -> Result.Kept(AcquisitionKeptReason.LIBRARY_FILE_MISSING)
            Result.Unknown in results -> Result.Unknown
            else -> Result.Removable
        }
    }

    private suspend fun find(
        link: MediaLink,
        own: List<Path>,
        size: Long?,
    ): Result {
        val path = link.filePath?.let(fs::getPath) ?: return Result.Kept(AcquisitionKeptReason.LIBRARY_FILE_MISSING)
        if (!library.isConnected(path)) return Result.Unknown
        val isThere = path.isFileOfSize(size)
        // It would go away together with the download.
        val isOwn = isThere && downloadFiles.isOneOf(own, path)
        return if (isThere && !isOwn) Result.Removable else Result.Kept(AcquisitionKeptReason.LIBRARY_FILE_MISSING)
    }
}

internal suspend fun Path.isFileOfSize(size: Long?): Boolean =
    runInterruptible(Dispatchers.IO) {
        try {
            isRegularFile(NOFOLLOW_LINKS) && fileSize() == size
        } catch (_: IOException) {
            false
        }
    }

/** It wasn't needed, as the library had others of the same titles. */
private val AcquisitionFileRow.isAsGoodInLibrary: Boolean
    get() = kind == AcquisitionFileKind.VIDEO && step == ImportStep.SKIPPED && problem == null && metadataIds.isNotEmpty()

/**
 * Whether nothing of it is lost with the download. What isn't known to be superfluous counts as lost.
 *
 * @param present the titles of the other videos.
 */
private fun AcquisitionFileRow.isSettled(present: Set<MetadataId>): Boolean =
    when {
        step == ImportStep.DONE -> true
        step != ImportStep.SKIPPED -> false
        problem == AcquisitionReason.DUPLICATE -> metadataIds.isNotEmpty() && present.containsAll(metadataIds)
        kind == AcquisitionFileKind.VIDEO -> isAsGoodInLibrary || problem in UNNEEDED_VIDEOS
        kind == AcquisitionFileKind.SUBTITLE -> problem in UNNEEDED_SUBTITLES
        else -> problem == null
    }
