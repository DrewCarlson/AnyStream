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

import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.Replacement
import anystream.acquisition.decision.refusalsFor
import anystream.acquisition.files.FileNameValues
import anystream.db.AcquisitionDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.ReplaceableFile
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionRow
import anystream.models.LibraryId
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.time.Clock

/** Where the files of a movie or show go. */
class TitleLocation(
    /** The folder of the library. */
    val root: Path,
    /** Doesn't have to exist. Is the [root] for movies that aren't in folders. */
    val folder: Path,
)

class ImportTarget(
    val path: Path,
    /** The file at the [path], which is replaced. */
    val old: MediaLink?,
    /** Files at other paths that are replaced. */
    val others: List<MediaLinkId>,
    val obstacle: ImportObstacle? = null,
    /** What the file at the [path] has and the download doesn't bring. */
    val lostItems: List<MetadataId> = emptyList(),
)

enum class ImportObstacle {
    /** A file at the path that may not be replaced. */
    FILE_EXISTS,

    /** The client has saved the only file there. */
    SAVED_IN_LIBRARY,

    /** The same as [FILE_EXISTS], but the library doesn't know it, so it has to be added before it can be replaced. */
    UNKNOWN_FILE,

    /** The present file is as good, so the new one isn't needed. */
    AS_GOOD,
}

/** What a video brings, to decide about the files that are there. */
class NewVideo(
    val file: AcquisitionFileRow,
    val source: Path,
    val release: MediaLinkReleaseRow,
    /** Everything that is in the library or will be at the end of the download. */
    val broughtItems: Set<MetadataId>,
    /** What is in the library already. */
    val presentItems: Set<MetadataId>,
    /** Whether a person has allowed it to take any place. */
    val replacesFile: Boolean,
)

/** Finds the paths of new files and the files that they replace. Nothing is written. */
@SingleIn(ServerScope::class)
@Inject
class ImportTargets(
    private val acquisitionDao: AcquisitionDao,
    private val libraryDao: LibraryDao,
    private val wantedTitleDao: WantedTitleDao,
    private val mediaLinkDao: MediaLinkDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val downloadFiles: DownloadFiles,
    private val operations: FileOperations,
    private val fs: FileSystem,
    private val clock: Clock,
) {
    private val parser = TvFileNameParser()

    /** The folder of the library that a path is in. */
    suspend fun findRoot(
        libraryId: LibraryId,
        path: Path,
    ): Path? =
        libraryDao
            .fetchLibraryRootDirectories(libraryId)
            .map { fs.getPath(it.filePath) }
            .filter { path.startsWith(it) }
            .maxByOrNull { it.nameCount }

    /** Null when the library has no folder, or the one of the title leads out of it. */
    internal suspend fun findLocation(
        libraryId: LibraryId,
        version: WantedVersionRow?,
        settings: LibraryImportRow,
        title: ImportTitle,
        names: ImportNames,
    ): TitleLocation? {
        val roots = libraryDao.fetchLibraryRootDirectories(libraryId).map { fs.getPath(it.filePath) }.sorted()
        val chosen = (version?.directoryId ?: settings.directoryId)
            ?.let { libraryDao.fetchDirectory(it) }
            ?.takeIf { it.libraryId == libraryId }
            ?.let { fs.getPath(it.filePath) }
        val default = chosen ?: roots.firstOrNull() ?: return null

        val named = version?.folder?.ifBlank { null }
        if (named != null) {
            val choices = if (version.directoryId != null) listOf(default) else listOf(default) + roots
            val folders = choices.mapNotNull { root -> root.resolveBelow(named)?.let { TitleLocation(root, it) } }
            return runInterruptible(Dispatchers.IO) { folders.firstOrNull { it.folder.isDirectory() } } ?: folders.firstOrNull()
        }
        val location = findPresentFolder(libraryId, title, version, roots, chosen.takeIf { version?.directoryId != null })
            ?: default.resolveBelow(names.nameTitleFolder(title.toValues()))?.let { TitleLocation(default, it) }
            ?: return null
        val folder = location.root.relativize(location.folder).joinToString("/")
        if (version != null && folder.isNotEmpty()) wantedTitleDao.setFolder(version.id, folder)
        return location
    }

    /** The folder that has most files of the version, or else of the title. */
    private suspend fun findPresentFolder(
        libraryId: LibraryId,
        title: ImportTitle,
        version: WantedVersionRow?,
        roots: List<Path>,
        onlyIn: Path?,
    ): TitleLocation? {
        val ids = if (title.kind == MediaKind.MOVIE) listOf(title.id) else title.episodes.map { it.id }
        val videos = releaseDao.findVideos(libraryId, ids).filter { onlyIn == null || it.path?.startsWith(onlyIn) == true }
        val ofVersion = videos.filter { version != null && it.release?.versionId == version.id }
        val paths = ofVersion.ifEmpty { videos }.mapNotNull { it.path }
        return paths
            .mapNotNull { path ->
                val root = onlyIn ?: roots.filter(path::startsWith).maxByOrNull { it.nameCount } ?: return@mapNotNull null
                findTitleFolder(path, root, title.kind)?.let { root to it }
            }.groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
            ?.let { (root, folder) -> TitleLocation(root, folder) }
    }

    private fun findTitleFolder(
        file: Path,
        root: Path,
        kind: MediaKind,
    ): Path? {
        val parent = file.parent ?: return null
        if (kind == MediaKind.MOVIE) return parent
        val season = parent.upTo(root).firstOrNull { it.season != null }
        // A folder of the library with episodes of all shows can't be the one of this show.
        return (if (season == null) parent else season.parent).takeIf { it != root }
    }

    /** Null when a name leads out of the folder of the title. */
    internal suspend fun findPath(
        libraryId: LibraryId,
        location: TitleLocation,
        title: ImportTitle,
        names: ImportNames,
        values: FileNameValues,
        file: AcquisitionFileRow,
    ): Path? {
        val season = file.metadataIds.firstNotNullOfOrNull(title::findEpisode)?.season
        val folder = if (season == null) location.folder else findSeasonFolder(libraryId, location, title, season, names, values)
        val numbering = if (season == null) null else wantedTitleDao.find(title.id)?.title?.numbering
        return folder?.resolveBelow(names.nameFile(values, numbering) + "." + file.sourcePath.fileExtension)
    }

    private suspend fun findSeasonFolder(
        libraryId: LibraryId,
        location: TitleLocation,
        title: ImportTitle,
        season: Int,
        names: ImportNames,
        values: FileNameValues,
    ): Path? {
        val episodes = title.episodes.filter { it.season == season }.map { it.id }
        val present = releaseDao
            .findVideos(libraryId, episodes)
            .mapNotNull { it.path?.parent }
            .filter { it.startsWith(location.folder) }
            .mapNotNull { folder ->
                if (folder == location.folder) folder else folder.upTo(location.folder).firstOrNull { it.season == season }
            }.groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
        if (present != null) return present
        val empty = runInterruptible(Dispatchers.IO) {
            try {
                location.folder
                    .listDirectoryEntries()
                    .sorted()
                    .firstOrNull { it.isDirectory() && it.season == season }
            } catch (_: IOException) {
                null
            }
        }
        return empty ?: location.folder.resolveBelow(names.nameSeasonFolder(values))
    }

    /** Finds out what is at the [path] and which files of the title the new one replaces. */
    internal suspend fun findTarget(
        acquisition: AcquisitionRow,
        libraryId: LibraryId,
        title: ImportTitle,
        video: NewVideo,
        path: Path,
        profile: QualityProfile?,
    ): ImportTarget {
        val others = wantedTitleDao
            .find(title.id)
            ?.versions
            .orEmpty()
            .map { it.id }
            .filter { it != acquisition.versionId }
            .toSet()
        // The client can save into a folder of the library.
        val ownFiles = downloadFiles.find(acquisition)
        val candidates = releaseDao
            .findVideos(libraryId, video.file.metadataIds)
            // Another version of the title is only replaced by itself, and files of this download not at all.
            .filter { it.release?.acquisitionId != acquisition.id && it.release?.versionId !in others }
            .filterNot { file -> file.path?.let { downloadFiles.isOneOf(ownFiles, it) } == true }
        val covered = candidates.filter { video.broughtItems.containsAll(it.titleIds) }
        val replaced = if (acquisition.keepsOthers) {
            emptyList()
        } else {
            val (agreed, others) = covered.partition { acquisition.isChosenInsteadOf(it) }
            val bound = others.filter { it.release?.versionId != null && it.release?.versionId == acquisition.versionId }
            if (bound.any { !it.isWorseThan(video, profile) }) return ImportTarget(path, null, emptyList(), ImportObstacle.AS_GOOD)
            agreed + bound
        }

        val exists = runInterruptible(Dispatchers.IO) { path.exists(NOFOLLOW_LINKS) }
        val isOwn = exists && downloadFiles.isOneOf(ownFiles, path)
        if (!exists || (!isOwn && isSameFile(path, video.source))) {
            // A record without its file is taken over, so there is nothing to move.
            return ImportTarget(path, null, replaced.map { it.link }.filter { it.filePath != path.toString() }.map { it.id })
        }
        val known = mediaLinkDao.findByFilePath(path.toString()) ?: findByOtherName(path)
        // Some disks don't tell upper from lower case, then the file keeps its name.
        val present = known?.filePath?.let(fs::getPath) ?: path
        val ids = replaced.filter { it.link.id != known?.id }.map { it.link.id }
        // The others of the download can still fail, so they don't count for this one.
        val safeItems = video.presentItems + video.file.metadataIds
        val isReplaced = replaced.any { it.link.id == known?.id && safeItems.containsAll(it.titleIds) }
        return when {
            isOwn -> {
                // Downloads of others are never removed by the server, so their files can stay.
                ImportTarget(path, null, ids, ImportObstacle.SAVED_IN_LIBRARY.takeUnless { acquisition.isBorrowed })
            }

            known != null && (isReplaced || video.replacesFile) -> {
                ImportTarget(present, known, ids)
            }

            known == null && video.replacesFile -> {
                ImportTarget(present, null, ids, ImportObstacle.UNKNOWN_FILE)
            }

            else -> {
                val lost = known?.let { mediaLinkDao.findTitles(it) }.orEmpty() - video.broughtItems
                ImportTarget(present, null, ids, ImportObstacle.FILE_EXISTS, lost)
            }
        }
    }

    /** Whether a person wants this download instead of the file. Nobody has decided about one that came later. */
    private suspend fun AcquisitionRow.isChosenInsteadOf(file: ReplaceableFile): Boolean {
        if (!isChosenByPerson) return false
        // Large downloads can take longer than others that were chosen after them.
        val other = file.release?.acquisitionId?.let { acquisitionDao.find(it) }
        if (other != null) return other.createdAt <= createdAt
        return presentFiles?.contains(file.link.id) != false
    }

    private fun ReplaceableFile.isWorseThan(
        video: NewVideo,
        profile: QualityProfile?,
    ): Boolean {
        if (profile == null) return false
        val new = Replacement(
            release = video.release.release?.let(::decodeRelease) ?: return false,
            tier = video.release.tier,
            points = video.release.points ?: 0,
            items = video.broughtItems,
        )
        val name = release?.release?.let(::decodeRelease)
        val present = PresentFile(
            id = link.id,
            items = titleIds,
            isBound = true,
            release = name,
            // The profile can have changed since the import.
            tier = if (name == null) release?.tier else profile.tierOf(name.quality),
            points = release?.points ?: 0,
            importedAt = release?.importedAt,
        )
        return present.refusalsFor(new, profile, clock.now()).isEmpty()
    }

    /** The record of the same file, whatever title it has. */
    private suspend fun findByOtherName(path: Path): MediaLink? =
        findPossiblySameFile(path).find { link ->
            val other = link.filePath?.let(fs::getPath)
            other != null && hasSameName(other, path) && runCatchingIo { operations.isSameEntry(other, path) }
        }

    private suspend fun findPossiblySameFile(path: Path): List<MediaLink> {
        val (size, modifiedAt) = runInterruptible(Dispatchers.IO) {
            runCatching { path.fileSize() to path.getLastModifiedTime().toMillis() }.getOrNull()
        } ?: return emptyList()
        return mediaLinkDao.findPossiblySameFile(path.toString(), size, modifiedAt)
    }

    private inline fun runCatchingIo(check: () -> Boolean): Boolean =
        try {
            check()
        } catch (_: IOException) {
            false
        }

    private val ReplaceableFile.path: Path? get() = link.filePath?.let(fs::getPath)

    private val Path.season: Int? get() = (parser.parseFileName(this) as? ParsedFileNameResult.Tv.SeasonFolder)?.seasonNumber
}

/** This folder and those above it, without the [root]. */
private fun Path.upTo(root: Path): Sequence<Path> = generateSequence(this) { it.parent }.takeWhile { it != root }

/** Null when the [path] leads out of this folder. */
private fun Path.resolveBelow(path: String): Path? = resolve(path).normalize().takeIf { it != this && it.startsWith(this) }

internal suspend fun isSameFile(
    first: Path,
    second: Path,
): Boolean =
    runInterruptible(Dispatchers.IO) {
        try {
            Files.isSameFile(first, second)
        } catch (_: IOException) {
            false
        }
    }
