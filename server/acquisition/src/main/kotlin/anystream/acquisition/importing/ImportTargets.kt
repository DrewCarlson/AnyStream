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

import anystream.acquisition.decision.PreferenceSubject
import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.Replacement
import anystream.acquisition.decision.canBeReplacedAsOwn
import anystream.acquisition.decision.grading
import anystream.acquisition.decision.isFromServer
import anystream.acquisition.decision.isPickedByPerson
import anystream.acquisition.decision.isReplaceableIn
import anystream.acquisition.decision.isSameAs
import anystream.acquisition.decision.ownFilesSince
import anystream.acquisition.decision.refusalsFor
import anystream.acquisition.decision.toLanguage
import anystream.acquisition.decision.toPresentFile
import anystream.acquisition.files.FileNameValues
import anystream.acquisition.wanted.SeasonGroups
import anystream.acquisition.wanted.isRenumbered
import anystream.db.AcquisitionDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.ReplaceableFile
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.disc.FileVersion
import anystream.disc.readFileVersion
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionRow
import anystream.models.ChosenBy
import anystream.models.ImportStep
import anystream.models.LibraryId
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.StreamEncoding
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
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
import kotlin.time.Duration
import kotlin.time.Instant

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
    /** Files at other paths that aren't replaced anymore, as somebody has exchanged them since the download was started. */
    val kept: List<MediaLink> = emptyList(),
)

enum class ImportObstacle {
    /** A file at the path that may not be replaced. */
    FILE_EXISTS,

    /** The client has saved the only file there. */
    SAVED_IN_LIBRARY,

    /** A person wants it to be replaced, but the library doesn't know it as it is, so it has to be added before. */
    UNKNOWN_FILE,

    /** The present file is as good, so the new one isn't needed. */
    AS_GOOD,

    /** The same for some episodes of the new file, while the library has nothing of the others or they can be other ones by now. */
    PARTLY_AS_GOOD,

    /** Another program takes care of the title by now, so nobody has asked for the file. */
    MANAGED_ELSEWHERE,

    /** Somebody has deleted the file since the download was started, so the movie or episode must not come back by itself. */
    FILE_DELETED,
}

/** A present file that has the place of a downloaded one, exactly as a person was shown it. */
class FileInPlace(
    /** Of the downloaded file. */
    val fileIndex: Int,
    val path: Path,
    val version: FileVersion,
    /** What it has and the download doesn't bring. */
    val lostItems: List<MetadataId> = emptyList(),
    /** The name of the version whose file it is, when that isn't the one of the download. */
    val otherVersion: String? = null,
) {
    fun isSameAs(link: MediaLink): Boolean =
        path.toString() == link.filePath && version.sizeBytes == link.sizeBytes && version.modifiedAt == link.modifiedAt

    fun isSameAs(other: FileInPlace): Boolean = fileIndex == other.fileIndex && path == other.path && version == other.version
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
    /** The file that a person wants to have replaced by it. */
    val confirmed: FileInPlace? = null,
    /** What was measured in it. Empty when that isn't known. */
    val streams: List<StreamEncoding> = emptyList(),
    val runtime: Duration? = null,
) {
    val replacesFile: Boolean get() = confirmed != null
}

/** Those where nothing can have been deleted, or nobody knows it. */
private val STATES_WITHOUT_FILE = setOf(WantedFileState.NONE, WantedFileState.UNCLEAR)

/** Finds the paths of new files and the files that they replace. Nothing is written. */
@SingleIn(ServerScope::class)
@Inject
class ImportTargets(
    private val acquisitionDao: AcquisitionDao,
    private val libraryDao: LibraryDao,
    private val wantedTitleDao: WantedTitleDao,
    private val wantedItemDao: WantedItemDao,
    private val mediaLinkDao: MediaLinkDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val searchDao: TitleSearchDao,
    private val seasonGroups: SeasonGroups,
    private val downloadFiles: DownloadFiles,
    private val operations: FileOperations,
    private val fs: FileSystem,
    private val clock: Clock,
) {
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
                if (folder == location.folder) folder else folder.upTo(location.folder).firstOrNull { it.seasonOfFolder == season }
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
                    .firstOrNull { it.isDirectory() && it.seasonOfFolder == season }
            } catch (_: IOException) {
                null
            }
        }
        if (empty != null) return empty
        val isFlat = releaseDao
            .findVideos(libraryId, title.episodes.map { it.id })
            .mapNotNull { it.path?.parent }
            .filter { it.startsWith(location.folder) }
            .let { folders -> folders.isNotEmpty() && folders.all { it == location.folder } }
        return if (isFlat) location.folder else location.folder.resolveBelow(names.nameSeasonFolder(values))
    }

    /** An ISO 639-2/T code, null when the metadata doesn't know it. */
    internal suspend fun findOriginalLanguage(title: ImportTitle): String? = toLanguage(searchDao.findInfo(title.id)?.originalLanguage)

    /** Finds out what is at the [path] and which files of the title the new one replaces. */
    internal suspend fun findTarget(
        acquisition: AcquisitionRow,
        libraryId: LibraryId,
        title: ImportTitle,
        video: NewVideo,
        path: Path,
        profile: QualityProfile?,
    ): ImportTarget {
        val wanted = wantedTitleDao.find(title.id)
        val versions = wanted?.versions.orEmpty()
        val ownFilesSince = wanted?.title?.ownFilesSince?.takeIf { profile?.policy != null }
        val isUnasked = acquisition.chosenBy == ChosenBy.SERVER && !video.replacesFile
        if (isUnasked && versions.find { it.id == acquisition.versionId }?.managedBy != null) {
            return ImportTarget(path, null, emptyList(), ImportObstacle.MANAGED_ELSEWHERE)
        }
        val others = versions
            .map { it.id }
            .filter { it != acquisition.versionId }
            .toSet()
        val videos = releaseDao.findVideos(libraryId, video.file.metadataIds)
        if (!video.replacesFile && acquisition.isFileDeleted(videos, video.file.metadataIds, others)) {
            return ImportTarget(path, null, emptyList(), ImportObstacle.FILE_DELETED)
        }
        // The client can save into a folder of the library.
        val ownFiles = downloadFiles.find(acquisition)
        val candidates = videos
            // Another version of the title is only replaced by itself, and files of this download not at all.
            .filter { it.release?.acquisitionId != acquisition.id && it.release?.versionId !in others }
            .filterNot { file -> file.path?.let { downloadFiles.isOneOf(ownFiles, it) } == true }
        val hasAll = video.file.metadataIds.all { id -> candidates.any { id in it.titleIds } }
        val asGood = if (hasAll) ImportObstacle.AS_GOOD else ImportObstacle.PARTLY_AS_GOOD
        if (!video.replacesFile && acquisition.hasToLeave(candidates, video.file.metadataIds, ownFilesSince)) {
            val isRenumbered = candidates.isNotEmpty() && findItems(acquisition, video.file.metadataIds).any { it.isRenumbered }
            return ImportTarget(path, null, emptyList(), if (isRenumbered) ImportObstacle.PARTLY_AS_GOOD else asGood)
        }
        val covered = candidates.filter { file ->
            video.broughtItems.containsAll(file.titleIds) &&
                acquisition.mayReplace(file.link, file.release, findItems(acquisition, file.titleIds.toList()), ownFilesSince)
        }
        val replaced = if (acquisition.keepsOthers) {
            emptyList()
        } else {
            val (agreed, others) = covered.partition { acquisition.isChosenInsteadOf(it) }
            val bound = others.filter {
                it.release?.versionId != null && it.release?.versionId == acquisition.versionId &&
                    video.confirmed?.isSameAs(it.link) != true
            }
            val language = findOriginalLanguage(title)
            val groups = seasonGroups.find(versions.find { it.id == acquisition.versionId }, profile)
            val brought = video.file.metadataIds.toSet()
            val isAsGood = bound.any { file ->
                val season = file.titleIds.firstNotNullOfOrNull(title::findEpisode)?.season
                val requestedAt = findItems(acquisition, file.titleIds.toList()).mapNotNull { it.replaceRequestedAt }.minOrNull()
                val present = file.toPresentFile(
                    versionId = file.release?.versionId,
                    profile = profile ?: return@any true,
                    originalLanguage = language,
                    isShow = title.kind != MediaKind.MOVIE,
                    followed = groups?.find(season),
                    replaceRequestedAt = requestedAt,
                    ownFilesSince = ownFilesSince,
                    // Another number of episodes says nothing about the length.
                    usualRuntime = if (file.titleIds == brought) video.runtime else title.findRuntime(file.titleIds),
                )
                // The next one after what a person has picked still is what that person wants instead.
                (acquisition.chosenBy != ChosenBy.PERSON && present.isPickedByPerson(profile)) ||
                    !present.isWorseThan(video, profile, language, isShow = title.kind != MediaKind.MOVIE, acquisition.createdAt)
            }
            if (isAsGood) return ImportTarget(path, null, emptyList(), asGood)
            agreed + bound
        }

        val kept = candidates
            .filter { !acquisition.keepsOthers && acquisition.isExchanged(it) && it.link.filePath != path.toString() }
            .map { it.link }
        val exists = runInterruptible(Dispatchers.IO) { path.exists(NOFOLLOW_LINKS) }
        val isOwn = exists && downloadFiles.isOneOf(ownFiles, path)
        if (!exists || (!isOwn && isSameFile(path, video.source))) {
            // A record without its file is taken over, so there is nothing to move.
            val ids = replaced.map { it.link }.filter { it.filePath != path.toString() }.map { it.id }
            return ImportTarget(path, null, ids, kept = kept)
        }
        val known = mediaLinkDao.findByFilePath(path.toString()) ?: findByOtherName(path)
        // Some disks don't tell upper from lower case, then the file keeps its name.
        val present = known?.filePath?.let(fs::getPath) ?: path
        val version = present.versionOrNull()
        val isCurrent = known != null && version != null && known.hasVersion(version)
        val isConfirmed = version != null && video.confirmed?.path == present && video.confirmed.version == version
        val ids = replaced.filter { it.link.id != known?.id }.map { it.link.id }
        // The others of the download can still fail, so they don't count for this one.
        val safeItems = video.presentItems + video.file.metadataIds
        val isReplaced = isCurrent && replaced.any { it.link.id == known.id && safeItems.containsAll(it.titleIds) }
        return when {
            isOwn -> {
                // Downloads of others are never removed by the server, so their files can stay.
                ImportTarget(path, null, ids, ImportObstacle.SAVED_IN_LIBRARY.takeUnless { acquisition.isBorrowed }, kept = kept)
            }

            isReplaced || (isCurrent && isConfirmed) -> {
                ImportTarget(present, known, ids, kept = kept)
            }

            isConfirmed -> {
                ImportTarget(present, null, ids, ImportObstacle.UNKNOWN_FILE)
            }

            else -> {
                val lost = known?.let { mediaLinkDao.findTitles(it) }.orEmpty() - video.broughtItems
                ImportTarget(present, null, ids, ImportObstacle.FILE_EXISTS, lost)
            }
        }
    }

    /**
     * Whether that is so for any of the [items], as they all come back together. Not when a person has chosen the release. Whoever
     * searches again for a deleted movie or episode counts as never having had it.
     */
    private suspend fun AcquisitionRow.isFileDeleted(
        files: List<ReplaceableFile>,
        items: List<MetadataId>,
        otherVersions: Set<WantedVersionId>,
    ): Boolean {
        val version = versionId
        if (version == null || chosenBy == null || chosenBy == ChosenBy.PERSON) return false
        val withFile = wantedItemDao.findAll(items).filter { it.versionId == version && it.fileState !in STATES_WITHOUT_FILE }
        val present = files.filter { it.release?.versionId !in otherVersions }
        return runInterruptible(Dispatchers.IO) {
            withFile.any { item ->
                val paths = present.filter { item.metadataId in it.titleIds }.mapNotNull { it.path }
                paths.none { it.exists() }
            }
        }
    }

    /**
     * Whether one of the [files] may only be replaced by a person: it can have come since the release was chosen, or was restored
     * from the recycle bin meanwhile. One that somebody has exchanged stays anyway, and so does the new one next to it.
     *
     * @param ownFilesSince see [MediaLinkReleaseRow.isReplaceableIn].
     */
    private suspend fun AcquisitionRow.hasToLeave(
        files: List<ReplaceableFile>,
        items: List<MetadataId>,
        ownFilesSince: Instant?,
    ): Boolean {
        if (files.isEmpty() || keepsOthers || chosenBy == null || chosenBy == ChosenBy.PERSON) return false
        val isOther = files.filterNot { isExchanged(it) }.any {
            it.release?.versionId == null || it.release?.versionId != versionId ||
                !(it.isFromServer || isOwnReplaceable(it.link, it.release, ownFilesSince))
        }
        return isOther || findItems(this, items).any { it.keepsFile || it.isRenumbered }
    }

    /** Whether a file that the server hasn't downloaded may go: the title allows that, and it's still the one that was compared. */
    private fun AcquisitionRow.isOwnReplaceable(
        link: MediaLink,
        release: MediaLinkReleaseRow?,
        ownFilesSince: Instant?,
    ): Boolean =
        isPickedByServer && ownFilesSince != null && link.canBeReplacedAsOwn && release.isReplaceableIn(versionId, ownFilesSince) &&
            presentFiles?.any { it.isSameAs(link) } == true

    /** Whether somebody has put another file at the place of one that was there when the download was started. */
    private fun AcquisitionRow.isExchanged(file: ReplaceableFile): Boolean =
        !file.isFromServer && presentFiles.orEmpty().any { it.id == file.link.id && it.path != null && !it.isSameAs(file.link) }

    private suspend fun findItems(
        acquisition: AcquisitionRow,
        items: List<MetadataId>,
    ): List<WantedItemRow> {
        val version = acquisition.versionId ?: return emptyList()
        return wantedItemDao.findAll(items).filter { it.versionId == version }
    }

    /**
     * Whether the present file may go for this download, also asked right before it does. Copying takes long enough for a person to
     * put another file there, to choose the present one or to turn off that files of others are replaced, or for the metadata to count
     * the episodes differently.
     *
     * @param confirmed the file that a person wants to have replaced.
     */
    internal suspend fun mayReplace(
        acquisition: AcquisitionRow,
        link: MediaLink,
        confirmed: FileInPlace? = null,
    ): Boolean {
        if (confirmed?.isSameAs(link) == true) return true
        if (acquisition.keepsOthers) return false
        val ownFilesSince = acquisition.metadataId
            ?.let { wantedTitleDao.find(it) }
            ?.title
            ?.ownFilesSince
        return acquisition.mayReplace(link, releaseDao.find(link.id), findItems(acquisition, mediaLinkDao.findTitles(link)), ownFilesSince)
    }

    /** Only what the server has put there itself, what a person has agreed to lose, or what the title allows. */
    private fun AcquisitionRow.mayReplace(
        link: MediaLink,
        release: MediaLinkReleaseRow?,
        items: List<WantedItemRow>,
        ownFilesSince: Instant?,
    ): Boolean {
        val isKept = items.any { it.keepsFile }
        val present = presentFiles?.find { it.isSameAs(link) }
        return when {
            isChosenByPerson && present != null -> present.isAgreed && (present.wasKept || !isKept)
            isKept || !(release.isFromServer || isOwnReplaceable(link, release, ownFilesSince)) -> false
            isPickedByServer -> items.none { it.isRenumbered }
            else -> true
        }
    }

    /**
     * Whether the present file is still the one of its version, although the new one is there: a person has chosen it since, or it
     * can be another episode by now.
     */
    internal suspend fun isStillChosen(
        acquisition: AcquisitionRow,
        link: MediaLink,
    ): Boolean {
        val items = findItems(acquisition, mediaLinkDao.findTitles(link))
        val wasKept = acquisition.presentFiles?.any { it.isSameAs(link) && it.isAgreed && it.wasKept } == true
        return (!wasKept && items.any { it.keepsFile }) || (acquisition.isPickedByServer && items.any { it.isRenumbered })
    }

    private val AcquisitionRow.isPickedByServer: Boolean get() = chosenBy == ChosenBy.SERVER || chosenBy == ChosenBy.SEARCH_NOW

    /** Whether a person wants this download instead of the file. Nobody has decided about one that came later. */
    private suspend fun AcquisitionRow.isChosenInsteadOf(file: ReplaceableFile): Boolean {
        if (!isChosenByPerson) return false
        // Large downloads can take longer than others that were chosen after them.
        val other = file.release?.acquisitionId?.let { acquisitionDao.find(it) }
        if (other != null) return other.createdAt <= createdAt
        return presentFiles?.any { it.id == file.link.id } != false
    }

    /** What the library knows about the file there. */
    internal suspend fun findTitlesAt(path: Path): List<MetadataId> =
        mediaLinkDao.findByFilePath(path.toString())?.let { mediaLinkDao.findTitles(it) }.orEmpty()

    /**
     * The present files at the places of downloaded ones, that the last attempt found no place for. As they are now, since
     * others can have come since.
     */
    internal suspend fun findInPlace(acquisition: AcquisitionRow): List<FileInPlace> {
        val files = acquisitionDao.findFiles(acquisition.id)
        val brought = files
            .filter { it.kind == AcquisitionFileKind.VIDEO && it.step != ImportStep.SKIPPED }
            .flatMap { it.metadataIds }
            .toSet()
        return files.filter { it.isConflict }.mapNotNull { file ->
            val path = file.targetPath?.let(fs::getPath) ?: return@mapNotNull null
            val version = path.versionOrNull() ?: return@mapNotNull null
            val lost = findTitlesAt(path) - brought
            FileInPlace(file.fileIndex, path, version, lost, findOtherVersion(acquisition, path))
        }
    }

    private suspend fun findOtherVersion(
        acquisition: AcquisitionRow,
        path: Path,
    ): String? {
        val release = mediaLinkDao.findByFilePath(path.toString())?.let { releaseDao.find(it.id) } ?: return null
        val id = release.versionId?.takeIf { it != acquisition.versionId } ?: return null
        val label = acquisition.metadataId
            ?.let { wantedTitleDao.find(it) }
            ?.versions
            ?.find { it.id == id }
            ?.label
        return label ?: release.release
            ?.let(::decodeRelease)
            ?.quality
            ?.resolution
            ?.let { "${it.height}p" }
    }

    private fun PresentFile.isWorseThan(
        video: NewVideo,
        profile: QualityProfile,
        originalLanguage: String?,
        isShow: Boolean,
        startedAt: Instant,
    ): Boolean {
        val name = video.release.release?.let(::decodeRelease) ?: return false
        // Like that of the present file, as the profile can have changed since the download was chosen.
        val grade = profile.grading.grade(
            PreferenceSubject(
                release = name,
                sizeBytes = video.file.sizeBytes,
                originalLanguage = originalLanguage,
                runtime = video.runtime,
                streams = video.streams,
                isShow = isShow,
                followedGroup = followedGroup,
            ),
        )
        val new = Replacement(name, video.release.tier, grade.points, video.broughtItems, grade.score)
        // What was started in time isn't lost because the download took long.
        val now = if (profile.policy == null) clock.now() else minOf(clock.now(), startedAt)
        return refusalsFor(new, profile, now).isEmpty()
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
}

private val FOLDER_PARSER = TvFileNameParser()

internal fun MediaLink.hasVersion(version: FileVersion): Boolean = version.sizeBytes == sizeBytes && version.modifiedAt == modifiedAt

internal suspend fun Path.versionOrNull(): FileVersion? =
    runInterruptible(Dispatchers.IO) {
        try {
            readFileVersion()
        } catch (_: IOException) {
            null
        }
    }

/** Null when it isn't the folder of a season. */
internal val Path.seasonOfFolder: Int?
    get() = (FOLDER_PARSER.parseFileName(this) as? ParsedFileNameResult.Tv.SeasonFolder)?.seasonNumber

/** The folder of the movie or show below the [root] of its library. Null when the file isn't in one. */
internal fun findTitleFolder(
    file: Path,
    root: Path,
    kind: MediaKind,
): Path? {
    val parent = file.parent ?: return null
    if (kind == MediaKind.MOVIE) return parent
    val season = parent.upTo(root).firstOrNull { it.seasonOfFolder != null }
    // A folder of the library with episodes of all shows can't be the one of this show.
    return (if (season == null) parent else season.parent).takeIf { it != root }
}

/** This folder and those above it, without the [root]. */
private fun Path.upTo(root: Path): Sequence<Path> = generateSequence(this) { it.parent }.takeWhile { it != root }

/** Null when the [path] leads out of this folder. */
internal fun Path.resolveBelow(path: String): Path? = resolve(path).normalize().takeIf { it != this && it.startsWith(this) }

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
