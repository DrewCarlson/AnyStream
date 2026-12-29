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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.automation.ClockCheck
import anystream.acquisition.decision.fileName
import anystream.acquisition.decision.isFromServer
import anystream.acquisition.decision.toText
import anystream.acquisition.tracking.Requester
import anystream.db.AcquisitionDao
import anystream.db.BlockedReleaseDao
import anystream.db.BlockedReleaseEntry
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.RecycledFileDao
import anystream.db.UserDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.disc.FileVersion
import anystream.library.files.LibraryFiles
import anystream.library.files.RecycleRefusal
import anystream.library.files.RecycleRequest
import anystream.library.files.RecycleResult
import anystream.library.files.RestoreResult
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionEventRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReplacedFileRow
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.RecycledFileId
import anystream.models.RecycledFileRow
import anystream.models.api.AcquisitionEvent
import anystream.models.api.AcquisitionHistoryResponse
import anystream.models.api.AcquisitionProblem
import anystream.models.api.BlockedRelease
import anystream.models.api.BlockedReleasesResponse
import anystream.models.api.FileInTheWay
import anystream.models.api.FilesInTheWay
import anystream.models.api.RecycledFileInfo
import anystream.models.api.RecycledFilesResponse
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val PAGE_SIZE = 50
private const val EVENTS_OF_DOWNLOAD = 500

/** Less than this on a disk, and replaced files are deleted before their time is over. */
internal const val LITTLE_SPACE = 5_000_000_000L

/** Long enough to notice that a new file isn't good. */
private val KEPT_IN_ANY_CASE = 1.days

private val KINDS_OF_OLD_FILES = setOf(AcquisitionEventKind.REPLACED, AcquisitionEventKind.KEPT, AcquisitionEventKind.RESTORED)

/** What happened to downloads and the files that they replaced. */
@SingleIn(ServerScope::class)
@Inject
class AcquisitionHistory(
    private val dao: AcquisitionDao,
    private val recycledFileDao: RecycledFileDao,
    private val blockedReleaseDao: BlockedReleaseDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val mediaLinkDao: MediaLinkDao,
    private val metadataDao: MetadataDao,
    private val wantedTitleDao: WantedTitleDao,
    private val wantedItemDao: WantedItemDao,
    private val userDao: UserDao,
    private val library: LibraryFiles,
    private val downloads: DownloadImport,
    private val operations: FileOperations,
    private val playing: PlayingFiles,
    private val locks: TitleLocks,
    private val fs: FileSystem,
    private val clockCheck: ClockCheck,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** @param titleId of a movie, show, season or episode, null for all. */
    suspend fun find(
        access: ContentAccess,
        titleId: MetadataId? = null,
        cursor: String? = null,
    ): AcquisitionHistoryResponse {
        val page = dao.findEvents(access, PAGE_SIZE, titleId = titleId, before = cursor?.toIntOrNull())
        return AcquisitionHistoryResponse(toModels(page.events), page.nextCursor?.toString())
    }

    suspend fun findOf(
        id: AcquisitionId,
        access: ContentAccess,
    ): List<AcquisitionEvent> = toModels(dao.findEvents(access, EVENTS_OF_DOWNLOAD, acquisitionId = id).events)

    private suspend fun toModels(events: List<AcquisitionEventRow>): List<AcquisitionEvent> {
        val episodes = metadataDao
            .findAllByIds(events.mapNotNull { it.metadataId }.distinct())
            .filter { it.mediaType == MediaType.TV_EPISODE }
            .associateBy { it.id }
        val users = userDao.fetchUsers(events.mapNotNull { it.userId }.distinct()).associate { it.id to it.displayName }
        val qualities = events
            .filter { it.quality == null }
            .mapNotNull { it.acquisitionId }
            .distinct()
            .associateWith { id ->
                dao
                    .find(id)
                    ?.release
                    ?.let(::decodeRelease)
                    ?.quality
                    ?.toText()
            }
        return events.mapNotNull { event ->
            val episode = event.metadataId?.let(episodes::get)
            // An old file has its own quality, which may not be known.
            val isAboutRelease = event.kind !in KINDS_OF_OLD_FILES
            AcquisitionEvent(
                id = event.id ?: return@mapNotNull null,
                happenedAt = event.happenedAt,
                kind = event.kind,
                acquisitionId = event.acquisitionId,
                startedBy = event.startedBy,
                metadataId = event.rootMetadataId ?: event.metadataId,
                title = event.title,
                season = episode?.parentIndex,
                episode = episode?.index,
                itemCount = event.itemCount,
                releaseTitle = event.releaseTitle,
                quality = event.quality ?: event.acquisitionId?.takeIf { isAboutRelease }?.let(qualities::get),
                providerName = event.providerName,
                reason = event.reason,
                reasonDetail = event.reasonDetail,
                userName = event.userId?.let(users::get),
                recycledFileId = event.recycledId,
            )
        }
    }

    suspend fun findRecycled(access: ContentAccess): RecycledFilesResponse =
        RecycledFilesResponse(
            recycledFileDao.findAll(access).mapNotNull { file ->
                RecycledFileInfo(
                    id = file.id,
                    libraryId = file.libraryId,
                    metadataId = file.rootMetadataId,
                    title = file.title,
                    fileName = file.originalPath.fileName,
                    sizeBytes = file.sizeBytes,
                    quality = findQuality(file.release),
                    movedAt = file.movedAt ?: return@mapNotNull null,
                    deleteAt = file.deleteAt ?: return@mapNotNull null,
                )
            },
        )

    /** The file that would have to move into the recycle bin for a replaced one, unless the server has added it itself. */
    suspend fun findInTheWay(
        id: RecycledFileId,
        access: ContentAccess,
    ): FilesInTheWay {
        val recycled = findVisible(id, access)
        val isTaken = fs.getPath(recycled.originalPath).isPresent()
        val present = if (isTaken) mediaLinkDao.findByFilePath(recycled.originalPath) else findReplacement(recycled)
        val file = present?.takeUnless { releaseDao.find(it.id).isFromServer }?.run {
            FileInTheWay(
                index = 0,
                fileName,
                sizeBytes ?: return@run null,
                modifiedAt ?: return@run null,
            )
        }
        return FilesInTheWay(listOfNotNull(file))
    }

    /**
     * Puts a replaced file back. The file that took its path moves into the recycle bin, and the title keeps its version from
     * then on, as it isn't replaced again by itself. Throws an [AcquisitionException] when that isn't possible, and nothing has
     * changed then.
     *
     * @param shown what [findInTheWay] has told the person. Without it, only a file of the server gives way.
     * @return the movie or show, whose stored releases may not be downloaded anymore.
     */
    suspend fun restore(
        id: RecycledFileId,
        requester: Requester,
        shown: List<FileInTheWay> = emptyList(),
    ): MetadataId {
        val titleId = findVisible(id, requester.access).titleId
        locks.withLock(titleId) {
            // Somebody else can have done the same.
            val file = findVisible(id, requester.access)
            val titles = listOfNotNull(file.rootMetadataId) + file.metadataIds
            val isImporting = dao.findOpenByTitles(titles).any { it.acquisition.state == AcquisitionState.IMPORTING }
            if (isImporting) throw AcquisitionException(AcquisitionProblem.IMPORT_RUNNING)
            val path = fs.getPath(file.originalPath)
            if (!library.isConnected(path)) throw AcquisitionException(AcquisitionProblem.LIBRARY_DISCONNECTED)
            // Before the file is back, as it could be replaced again right away.
            val keeping = keepFile(file)
            try {
                if (path.isPresent()) restoreToTakenPath(file, path, shown) else restoreToFreePath(file, shown)
            } catch (e: AcquisitionException) {
                keeping.forEach { key -> wantedItemDao.update(key.versionId, key.metadataId) { it.copy(keepsFile = false) } }
                throw e
            }
            dao.addEvent(
                AcquisitionEventRow(
                    happenedAt = clock.now(),
                    kind = AcquisitionEventKind.RESTORED,
                    libraryId = file.libraryId,
                    metadataId = file.metadataIds.singleOrNull(),
                    rootMetadataId = file.rootMetadataId,
                    title = file.title,
                    itemCount = file.metadataIds.size,
                    releaseTitle = findRecycledTitle(file.release),
                    quality = findQuality(file.release),
                    reasonDetail = file.originalPath.shownName,
                    userId = requester.userId,
                ),
            )
        }
        return titleId
    }

    /**
     * Marks the movie or episodes of the file in its version, or in all of the library when nobody knows which one it belonged to.
     *
     * @return those that weren't marked before.
     */
    private suspend fun keepFile(file: RecycledFileRow): List<WantedKey> {
        val title = metadataDao.find(file.titleId) ?: return emptyList()
        val itemIds = when (title.mediaType) {
            MediaType.MOVIE -> {
                listOf(title.id)
            }

            MediaType.TV_SHOW -> {
                metadataDao.findAllByIds(file.metadataIds).filter { it.mediaType == MediaType.TV_EPISODE }.map { it.id }
            }

            else -> {
                emptyList()
            }
        }
        val versions = wantedTitleDao
            .find(title.id)
            ?.versions
            .orEmpty()
            .filter { it.libraryId == file.libraryId }
            .map { it.id }
        val known = findRecycledVersion(file.release)?.takeIf { it in versions }
        val marked = if (known == null) versions else listOf(known)
        return itemIds.flatMap { id -> wantedItemDao.keepFiles(marked, id).map { WantedKey(it, id) } }
    }

    private suspend fun findVisible(
        id: RecycledFileId,
        access: ContentAccess,
    ): RecycledFileRow = recycledFileDao.findAll(access).find { it.id == id } ?: throw AcquisitionException(AcquisitionProblem.FILE_GONE)

    private suspend fun restoreToTakenPath(
        file: RecycledFileRow,
        path: Path,
        shown: List<FileInTheWay>,
    ) {
        // A file that nobody knows can't be restored later on.
        val current = mediaLinkDao.findByFilePath(path.toString()) ?: throw AcquisitionException(AcquisitionProblem.FILE_EXISTS)
        val release = releaseDao.find(current.id)
        checkMayLeave(current, shown)
        val titles = mediaLinkDao.findTitles(current)
        val subtitles = dao.findImportedSubtitles(release, titles, mediaLinkDao)
        val moved = when (
            val result = library.recycle(RecycleRequest(current, titles, file.title, keepsRecord = true, subtitles = subtitles))
        ) {
            is RecycleResult.Moved -> result.file
            RecycleResult.NotFound -> null
            is RecycleResult.Refused -> throw AcquisitionException(result.reason.toProblem())
        }
        val restored = library.restore(file.id)
        if (restored is RestoreResult.Restored) return
        if (moved != null && library.restore(moved.id) is RestoreResult.Restored && release != null) releaseDao.save(release)
        throw AcquisitionException(restored.toProblem())
    }

    private suspend fun restoreToFreePath(
        file: RecycledFileRow,
        shown: List<FileInTheWay>,
    ) {
        val current = findReplacement(file)
        current?.let { checkMayLeave(it, shown) }
        val restored = when (val result = library.restore(file.id)) {
            is RestoreResult.Restored -> result.link
            else -> throw AcquisitionException(result.toProblem())
        }
        if (current == null || current.id == restored.id) return
        val request = RecycleRequest(current, mediaLinkDao.findTitles(current), file.title, keepsRecord = false, replacedBy = restored.id)
        val result = library.recycle(request)
        // Then the title has both files, and nothing is lost.
        if (result is RecycleResult.Refused) logger.warn("The file that replaced {} stays: {}", file.id, result.reason)
    }

    /** The file with another name that has replaced this one. */
    private suspend fun findReplacement(file: RecycledFileRow): MediaLink? =
        recycledFileDao.findReplacement(file.id)?.let { mediaLinkDao.findById(it) }?.takeIf { link ->
            val titles = mediaLinkDao.findTitles(link)
            // One with more episodes is still needed.
            titles.isNotEmpty() && file.metadataIds.containsAll(titles) && link.filePath != file.originalPath
        }

    private suspend fun checkMayLeave(
        link: MediaLink,
        shown: List<FileInTheWay>,
    ) {
        val isShown = shown.any { it.name == link.fileName && link.hasVersion(FileVersion(it.sizeBytes, it.modifiedAt)) }
        if (!isShown && !releaseDao.find(link.id).isFromServer) throw AcquisitionException(AcquisitionProblem.FILES_CHANGED)
        checkUnused(link)
    }

    private suspend fun checkUnused(link: MediaLink) {
        if (link.id in playing.findPlaying()) throw AcquisitionException(AcquisitionProblem.FILE_IN_USE)
    }

    /** The server was stopped after it had moved one of the two files, so the title has none, or both. */
    internal suspend fun finishInterruptedRestores() {
        for (file in recycledFileDao.findAll(ContentAccess.All)) {
            changeUnused(file) { finishInterruptedRestore(it) }
        }
        for (replaced in dao.findReplacedOutsideBin()) {
            val titleId = dao.find(replaced.acquisitionId)?.metadataId ?: continue
            locks.withLock(titleId) { removeReplacement(replaced, titleId) }
        }
    }

    /** The old file is back at another path, but the one that had replaced it is still there. */
    private suspend fun removeReplacement(
        replaced: AcquisitionReplacedFileRow,
        titleId: MetadataId,
    ) {
        val old = mediaLinkDao.findById(replaced.mediaLinkId) ?: return
        val newId = dao.findFiles(replaced.acquisitionId).find { it.fileIndex == replaced.fileIndex }?.mediaLinkId
        // At the same path, both have the same record.
        if (newId == null || newId == old.id) return
        val oldPath = old.filePath?.takeIf { fs.getPath(it).isPresent() } ?: return
        // Null when only the entry in the history is missing.
        val new = mediaLinkDao.findById(newId)
        val titles = new?.let { mediaLinkDao.findTitles(it) }.orEmpty()
        val isReplacement = new == null ||
            (titles.isNotEmpty() && mediaLinkDao.findTitles(old).containsAll(titles) && new.filePath != oldPath)
        if (!isReplacement || new?.id in playing.findPlaying()) return
        if (new != null && !releaseDao.find(new.id).isFromServer) return
        // With one, a person had restored it completely, and both are wanted if the other one came back.
        val events = dao.findEvents(ContentAccess.All, EVENTS_OF_DOWNLOAD, titleId = titleId).events
        val replacedAt = events.firstOrNull { it.acquisitionId == replaced.acquisitionId && it.kind == AcquisitionEventKind.REPLACED }
        val isComplete = replacedAt == null ||
            events.any { it.kind == AcquisitionEventKind.RESTORED && it.happenedAt >= replacedAt.happenedAt }
        if (isComplete) return
        if (new != null) {
            val request = RecycleRequest(new, titles, replacedAt.title.orEmpty(), keepsRecord = false, replacedBy = old.id)
            if (library.recycle(request) is RecycleResult.Refused) return
        }
        val event = replacedAt.copy(
            id = null,
            happenedAt = clock.now(),
            kind = AcquisitionEventKind.RESTORED,
            acquisitionId = null,
            reasonDetail = oldPath.shownName,
            userId = null,
            recycledId = null,
        )
        dao.addEvent(event)
    }

    /** The record still describes the file that was moved away last. */
    private suspend fun finishInterruptedRestore(file: RecycledFileRow) {
        val link = file.mediaLinkId?.let { mediaLinkDao.findById(it) } ?: return
        val path = fs.getPath(file.originalPath)
        val isSameRecord = link.filePath == file.originalPath && link.sizeBytes == file.sizeBytes
        if (!isSameRecord || path.isPresent() || !library.isConnected(path)) return
        val release = releaseDao.find(link.id)
        if (library.restore(file.id) is RestoreResult.Restored) release?.let { releaseDao.save(it) }
    }

    /** Not while an import or a person moves the files of the title, as it can be the only one then. */
    private suspend fun changeUnused(
        file: RecycledFileRow,
        change: suspend (RecycledFileRow) -> Unit,
    ) {
        locks.withLock(file.titleId) {
            val current = recycledFileDao.find(file.id) ?: return@withLock
            if (current.originalPath !in mediaLinkDao.findPathsBeingReplaced()) change(current)
        }
    }

    private val RecycledFileRow.titleId: MetadataId get() = rootMetadataId ?: metadataIds.firstOrNull() ?: MetadataId("")

    suspend fun findBlocked(
        access: ContentAccess,
        cursor: String? = null,
    ): BlockedReleasesResponse {
        val page = blockedReleaseDao.find(access, PAGE_SIZE, clock.now(), before = cursor?.toIntOrNull())
        return BlockedReleasesResponse(page.releases.mapNotNull { it.toModel() }, page.nextCursor?.toString())
    }

    private fun BlockedReleaseEntry.toModel(): BlockedRelease? =
        BlockedRelease(
            id = release.id ?: return null,
            releaseTitle = release.releaseTitle,
            protocol = release.protocol,
            metadataId = release.metadataId,
            title = title,
            reason = release.reason,
            reasonDetail = release.reasonDetail,
            blockedAt = release.blockedAt,
            expiresAt = release.expiresAt,
        )

    /** Returns false when it doesn't exist. */
    suspend fun unblock(
        id: Int,
        access: ContentAccess,
    ): Boolean = blockedReleaseDao.delete(id, access)

    /** Deletes replaced files whose time is over, the oldest ones earlier when a disk is nearly full, and old blocked releases. */
    suspend fun cleanUp() {
        // The disk can have been disconnected at the start, or when a download was cancelled.
        downloads.cleanUpEnded()
        finishInterruptedRestores()
        // The time of all of them would seem to be over.
        if (clockCheck.isWrong) return
        val now = clock.now()
        // Subtitles go together with their video.
        recycledFileDao.findExpired(now).filter { it.parentId == null }.forEach { delete(it) }
        recycledFileDao.findExpired(now).forEach { delete(it) }
        makeSpace(now)
        blockedReleaseDao.deleteExpired(now)
    }

    private suspend fun makeSpace(now: Instant) {
        val files = recycledFileDao.findAll(ContentAccess.All).asReversed()
        // Some file systems only show deleted files as free space much later.
        val missing = files.mapNotNull { fs.getPath(it.path).parent }.distinct().associateWith { LITTLE_SPACE - findFreeBytes(it) }
        var deleted = 0L
        for (file in files) {
            // Several folders can be on the same disk, so another one has to wait for the next time.
            if ((missing[fs.getPath(file.path).parent] ?: 0) <= deleted) continue
            if (file.movedAt.let { it == null || now - it < KEPT_IN_ANY_CASE } || !isReplaced(file)) continue
            delete(file)
            if (recycledFileDao.find(file.id) == null) deleted += file.sizeBytes
        }
    }

    /** Whether the library has other videos of its titles that work, so that nothing is lost with it. */
    private suspend fun isReplaced(file: RecycledFileRow): Boolean {
        val present = releaseDao.findVideos(file.libraryId, file.metadataIds).filter { video ->
            val path = video.link.filePath?.let(fs::getPath)
            path != null && path.isFileOfSize(video.link.sizeBytes) && mediaLinkDao.getLifecycleState(video.link.id) == LifecycleState.READY
        }
        return file.metadataIds.isNotEmpty() && present.flatMap { it.titleIds }.containsAll(file.metadataIds)
    }

    private suspend fun delete(file: RecycledFileRow) = changeUnused(file) { library.deleteRecycled(it.id) }

    private suspend fun findFreeBytes(folder: Path): Long =
        try {
            operations.findFreeBytes(folder)
        } catch (_: IOException) {
            Long.MAX_VALUE
        }
}

private fun RecycleRefusal.toProblem(): AcquisitionProblem =
    when (this) {
        RecycleRefusal.CHANGED, RecycleRefusal.USED_BY_OTHERS -> AcquisitionProblem.FILE_EXISTS
        RecycleRefusal.DISCONNECTED -> AcquisitionProblem.LIBRARY_DISCONNECTED
        RecycleRefusal.NOT_WRITABLE -> AcquisitionProblem.NOT_WRITABLE
    }

private fun RestoreResult.toProblem(): AcquisitionProblem =
    when (this) {
        is RestoreResult.Restored -> AcquisitionProblem.NOT_POSSIBLE_NOW
        RestoreResult.NotWritable -> AcquisitionProblem.NOT_WRITABLE
        RestoreResult.NotFound -> AcquisitionProblem.FILE_GONE
        RestoreResult.PathTaken -> AcquisitionProblem.FILE_EXISTS
        RestoreResult.Disconnected -> AcquisitionProblem.LIBRARY_DISCONNECTED
    }
