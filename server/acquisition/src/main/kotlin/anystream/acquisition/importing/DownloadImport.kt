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

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.withoutTags
import anystream.acquisition.wanted.read
import anystream.acquisition.wanted.toProfile
import anystream.db.AcquisitionDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseBlocking
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.library.files.KnownFile
import anystream.library.files.LibraryFiles
import anystream.library.files.MeasuredFile
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionReplacedFileRow
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.DownloadProtocol
import anystream.models.FileTransfer
import anystream.models.ImportStep
import anystream.models.LibraryId
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseOrigin
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.time.Clock

/** Of those that are in the way. */
private const val NAMED_FILES = 5

/** What comes after one attempt to import a download. */
enum class ImportProgress {
    /** Nothing is left to do for the importer. */
    FINISHED,

    /** Something has changed in between, so it has to look again. */
    REPEAT,

    /** Something is missing that comes back by itself. */
    WAITING,

    /** The client says that the files are complete, but they aren't where they should be. */
    FILES_MISSING,

    /** The new files are being analyzed. */
    ANALYZING,
}

/** Imports the files of one download. An attempt can end at any point, and the next one goes on from what is stored. */
@SingleIn(ServerScope::class)
@Inject
class DownloadImport(
    private val dao: AcquisitionDao,
    private val states: AcquisitionStates,
    private val importDao: LibraryImportDao,
    private val wantedTitleDao: WantedTitleDao,
    private val profileDao: QualityProfileDao,
    private val titles: TitleLoader,
    private val contents: DownloadContents,
    private val planner: ImportPlanner,
    private val targets: ImportTargets,
    private val files: FileImporter,
    private val library: LibraryFiles,
    private val removals: RemovalCheck,
    private val locks: TitleLocks,
    private val fs: FileSystem,
    private val clock: Clock,
) {
    private class Ended(
        val progress: ImportProgress,
    ) : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * @param isStopped is asked before each file and while one is copied. A file is never left in between.
     * @param replacedFiles those in the way that a person was shown and wants to have in the recycle bin.
     * @param waitsForFiles whether missing files can still appear. Clients rename or move some a moment after they are complete.
     */
    suspend fun run(
        id: AcquisitionId,
        replacedFiles: List<FileInPlace> = emptyList(),
        waitsForFiles: Boolean = false,
        isStopped: () -> Boolean = { false },
    ): ImportProgress {
        val acquisition = dao.find(id)?.takeIf { it.state == AcquisitionState.IMPORTING } ?: return ImportProgress.FINISHED
        val titleId = acquisition.metadataId ?: return ImportProgress.FINISHED
        return locks.withLock(titleId) {
            try {
                Attempt(acquisition, replacedFiles, waitsForFiles, isStopped).run()
            } catch (e: Ended) {
                e.progress
            } finally {
                files.finishCopies(id)
            }
        }
    }

    /**
     * Completes the files at a step in between, or removes what was written of them. Nothing new is started.
     *
     * @param isAbandoned whether nobody tries the import again, so that files which can't be completed are removed as well.
     *   Otherwise, whole copies stay until the import goes on and compares them.
     */
    suspend fun finishStarted(
        id: AcquisitionId,
        isAbandoned: Boolean = false,
    ) {
        val acquisition = dao.find(id) ?: return
        if (acquisition.libraryId == null || dao.findFiles(id).none { it.isInBetween }) return
        locks.withLock(acquisition.metadataId ?: return) {
            val attempt = Attempt(acquisition, replacedFiles = emptyList(), waitsForFiles = false, isStopped = { false })
            for (file in dao.findFiles(id).filter { it.isInBetween }) {
                val source = contents.find(acquisition, file.sourcePath)
                val keepsCopies = !isAbandoned && acquisition.state == AcquisitionState.IMPORTING
                files.finishInterrupted(attempt.createJob(file, source), keepsCopies)
                val left = dao.findFiles(id).find { it.fileIndex == file.fileIndex && it.isInBetween }
                if (left != null && isAbandoned) files.abandon(attempt.createJob(left, source))
            }
        }
    }

    /** What was left of downloads that ended, because a disk was away or couldn't be written. */
    suspend fun cleanUpEnded() {
        dao.findEndedWithStartedFiles().forEach { id ->
            try {
                finishStarted(id, isAbandoned = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Failed to clean up the files of the import {}", id, e)
            }
        }
    }

    private inner class Attempt(
        private var acquisition: AcquisitionRow,
        private val replacedFiles: List<FileInPlace>,
        private val waitsForFiles: Boolean,
        private val isStopped: () -> Boolean,
    ) {
        private val id = acquisition.id
        private val release = planner.readRelease(acquisition)
        private val measured = mutableMapOf<Int, MeasuredFile?>()

        /** Whether somebody has left out a video in the client that could be the right one. */
        private var hasOtherVideo = false

        suspend fun run(): ImportProgress {
            goOnWithStarted()
            val libraryId = acquisition.libraryId ?: attention(AcquisitionReason.IMPORT_NOT_SET_UP)
            if (needsPlan()) {
                val settings = importDao.find(libraryId) ?: attention(AcquisitionReason.IMPORT_NOT_SET_UP)
                val title = titles.load(acquisition) ?: attention(AcquisitionReason.CLIENT_ERROR)
                val version = acquisition.versionId?.let { wantedTitleDao.findVersion(it) }
                val profile = version?.let { profileDao.find(it.qualityProfileId) }?.let { profileDao.read(it) }
                plan(title)
                inspect(title, profile)
                transfer(libraryId, settings, title, version, profile)
            }
            replaceOthers()
            return finish()
        }

        // Going on

        /** Doesn't need the client, which can be gone by now. */
        private suspend fun goOnWithStarted() {
            for (file in dao.findFiles(id).filter { it.isInBetween }) {
                val source = contents.find(acquisition, file.sourcePath)
                handle(files.goOn(createJob(file, source)), file)
            }
        }

        /** Not when everything is in the library already, and only old files have to go. */
        private suspend fun needsPlan(): Boolean {
            val known = dao.findFiles(id)
            return known.none { it.step in PRESENT_STEPS } || known.any { it.step == ImportStep.PLANNED }
        }

        suspend fun createJob(
            file: AcquisitionFileRow,
            source: Path?,
            old: MediaLink? = null,
        ): FileImport =
            FileImport(
                acquisition = acquisition,
                file = file,
                source = source,
                root = findRoot(file),
                release = if (file.kind == AcquisitionFileKind.VIDEO) createRelease(file, source) else createSubtitleRelease(file),
                old = old,
                presentItems = findPresentItems(),
                confirmed = replacedFiles.find { it.fileIndex == file.fileIndex },
                isStopped = isStopped,
            )

        private suspend fun findRoot(file: AcquisitionFileRow): Path {
            val target = fs.getPath(requireNotNull(file.targetPath))
            return targets.findRoot(requireNotNull(acquisition.libraryId), target) ?: target.root
        }

        private suspend fun findPresentItems(): Set<MetadataId> =
            dao
                .findFiles(id)
                .filter { it.step in PRESENT_STEPS && it.kind == AcquisitionFileKind.VIDEO }
                .flatMap { it.metadataIds }
                .toSet()

        private suspend fun createRelease(
            file: AcquisitionFileRow,
            source: Path?,
        ): MediaLinkReleaseRow {
            val name = release.measuredBy(measure(file, source))
            val profile = acquisition.versionId?.let { wantedTitleDao.findVersion(it) }?.let { profileDao.find(it.qualityProfileId) }
            return MediaLinkReleaseRow(
                mediaLinkId = file.mediaLinkId ?: MediaLinkId(""),
                versionId = acquisition.versionId,
                acquisitionId = id,
                releaseTitle = acquisition.releaseTitle,
                origin = ReleaseOrigin.IMPORTED,
                release = name.encode(),
                tier = profile?.toProfile()?.tierOf(name.quality),
                points = acquisition.points,
                importedAt = clock.now(),
            )
        }

        /** Tells that the server has added them. They don't count for the version. */
        private fun createSubtitleRelease(file: AcquisitionFileRow) =
            MediaLinkReleaseRow(
                mediaLinkId = file.mediaLinkId ?: MediaLinkId(""),
                acquisitionId = id,
                releaseTitle = acquisition.releaseTitle,
                origin = ReleaseOrigin.IMPORTED,
                importedAt = clock.now(),
            )

        /** Once for each attempt, also when the file has moved since. */
        private suspend fun measure(
            file: AcquisitionFileRow,
            source: Path?,
        ): MeasuredFile? {
            if (file.fileIndex in measured) return measured[file.fileIndex]
            val paths = listOfNotNull(source, file.temporaryPath?.let(fs::getPath), file.targetPath?.let(fs::getPath))
            val path = paths.firstOrNull { it.sizeOrNull() == file.sizeBytes }
            return path?.let { library.measure(it) }.also { measured[file.fileIndex] = it }
        }

        // Before anything is written

        private suspend fun plan(title: ImportTitle) {
            val found = when (val content = contents.read(acquisition)) {
                is DownloadContent.Complete -> {
                    content
                }

                DownloadContent.Unreachable -> {
                    wait(AcquisitionWaitingReason.CLIENT_UNREACHABLE)
                }

                DownloadContent.Unfinished -> {
                    throw Ended(ImportProgress.WAITING)
                }

                is DownloadContent.Unavailable -> {
                    missing(content.reason, content.detail)
                }
            }
            if (acquisition.waitingReason == AcquisitionWaitingReason.CLIENT_UNREACHABLE) stopWaiting()
            if (found.files.isEmpty() && waitsForFiles) throw Ended(ImportProgress.FILES_MISSING)
            if (acquisition.folder != found.folder) {
                acquisition = dao.update(id) { it.copy(folder = found.folder) } ?: throw Ended(ImportProgress.FINISHED)
            }

            val items = dao.findItems(id).map { it.metadataId }.toSet()
            val known = dao.findFiles(id)
            val present = if (acquisition.protocol == DownloadProtocol.USENET) found.files.withKnownIndexes(known) else found.files
            hasOtherVideo = planner.hasOtherVideo(acquisition, title, items, present, found.unwantedFiles)
            val plan = planner.plan(acquisition, title, items, present, known)
            val saved = dao.saveFiles(id, plan.files)
            plan.problem?.let { stop(it, plan.problemDetail) }

            val videos = saved.filter { it.kind == AcquisitionFileKind.VIDEO }
            val covered = videos.filter { it.step != ImportStep.SKIPPED }.flatMap { it.metadataIds }.toSet()
            val unclear = videos.filter { it.problem == AcquisitionReason.FILES_UNCLEAR }
            // A person has already said what to do with the rest.
            val isDecided = videos.any { it.isAssigned }
            if (covered.isEmpty() || (!isDecided && unclear.isNotEmpty() && !covered.containsAll(items))) {
                attention(AcquisitionReason.FILES_UNCLEAR, unclear.firstOrNull()?.sourcePath?.shownName)
            }
        }

        /** All videos before the first import, so that a download that isn't what it says changes nothing. */
        private suspend fun inspect(
            title: ImportTitle,
            profile: QualityProfile?,
        ) {
            val videos = dao.findFiles(id).filter { it.kind == AcquisitionFileKind.VIDEO }
            val planned = videos.filter { it.step == ImportStep.PLANNED }
            val problems = mutableMapOf<AcquisitionFileRow, AcquisitionReason>()
            val language = targets.findOriginalLanguage(title)
            for (file in planned) {
                checkStopped()
                val source = findSource(file)
                val values = measure(file, source)
                // It can be gone since, which doesn't make it a broken one.
                if (values == null) {
                    findSource(file)
                    attention(AcquisitionReason.NOT_CHECKED, file.sourcePath.shownName)
                }
                // It has passed this before a person was asked about the file in its way.
                val isConfirmed = replacedFiles.any { it.fileIndex == file.fileIndex }
                inspectVideo(file, title, release, values, profile, language)
                    ?.takeUnless { isConfirmed && it in ACCEPTABLE_REASONS }
                    ?.let { problems[file] = it }
            }
            val isAnyUsable = planned.any { it !in problems } || videos.any { it.step in PRESENT_STEPS }
            val question = problems.entries
                .firstOrNull { (file, reason) ->
                    // Whoever has accepted one problem of a file decides about the next one as well.
                    val isJudged = acquisition.isJudgedByPerson || file.problem in ACCEPTABLE_REASONS
                    // Without a fault of the release, nobody would try another one either.
                    reason in ACCEPTABLE_REASONS && (isJudged || (!isAnyUsable && !reason.isFaultOfRelease))
                }?.value
            if (question != null) {
                val files = problems.filterValues { it == question }.keys
                moveToAttention(question, files.map { it.sourcePath.shownName }.describe())
                // From now on, trying again means that the person takes these as they are. Other problems are asked about afterwards.
                files.forEach { saveProblem(it, question, detail = null) }
                throw Ended(ImportProgress.FINISHED)
            }
            if (!isAnyUsable) problems.entries.first().let { (file, reason) -> stop(reason, file.sourcePath.shownName) }
            problems.forEach { (file, reason) -> skip(file, reason) }
        }

        private suspend fun findSource(file: AcquisitionFileRow): Path {
            val name = file.sourcePath.shownName
            val source = contents.find(acquisition, file.sourcePath) ?: missing(AcquisitionReason.FOLDER_NOT_FOUND, name)
            val size = source.sizeOrNull() ?: missing(AcquisitionReason.FOLDER_NOT_FOUND, name)
            if (size != file.sizeBytes) missing(AcquisitionReason.CLIENT_ERROR, name)
            return source
        }

        // Into the library

        private suspend fun transfer(
            libraryId: LibraryId,
            settings: LibraryImportRow,
            title: ImportTitle,
            version: WantedVersionRow?,
            profile: QualityProfile?,
        ) {
            val names = ImportNames.read(settings.toPatterns(), title.kind)
            if (names.issues.isNotEmpty()) attention(AcquisitionReason.IMPORT_NOT_SET_UP)
            val location = targets.findLocation(libraryId, version, settings, title, names) ?: attention(AcquisitionReason.NOT_WRITABLE)
            if (!library.isConnected(location.root)) wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)

            val order = title.episodes.withIndex().associate { (index, episode) -> episode.id to index }
            val planned = dao
                .findFiles(id)
                .filter { it.step == ImportStep.PLANNED && it.kind == AcquisitionFileKind.VIDEO }
                .sortedBy { file -> file.metadataIds.minOfOrNull { order[it] ?: Int.MAX_VALUE } ?: Int.MAX_VALUE }
            val conflicts = mutableSetOf<Int>()
            for (file in planned) {
                checkStopped()
                if (!transferVideo(file, libraryId, title, names, location, profile)) conflicts += file.fileIndex
            }
            dao
                .findFiles(id)
                .filter { it.step == ImportStep.PLANNED && it.kind == AcquisitionFileKind.SUBTITLE }
                .forEach { transferSubtitle(it, title) }
            val hasOnlyDeleted = dao.findFiles(id).let { all -> all.any { it.isLeftOutAsDeleted } && all.none { it.step in PRESENT_STEPS } }
            if (conflicts.isEmpty() && hasOnlyDeleted) attention(AcquisitionReason.FILE_DELETED)
            if (conflicts.isNotEmpty()) {
                val files = dao.findFiles(id).filter { it.fileIndex in conflicts }
                val reason = files.firstNotNullOfOrNull { it.problem } ?: AcquisitionReason.FILE_EXISTS
                val names = files.filter { it.problem == reason }.mapNotNull { it.problemDetail }.distinct()
                attention(reason, names.describe())
            }
        }

        /** Returns false when another file has its place. */
        private suspend fun transferVideo(
            file: AcquisitionFileRow,
            libraryId: LibraryId,
            title: ImportTitle,
            names: ImportNames,
            location: TitleLocation,
            profile: QualityProfile?,
        ): Boolean {
            val source = findSource(file)
            val episodes = file.metadataIds.mapNotNull(title::findEpisode)
            if (title.kind == MediaKind.TV && episodes.isEmpty()) attention(AcquisitionReason.FILES_UNCLEAR, file.sourcePath.shownName)
            val values = title.toValues(episodes, release, measure(file, source), file.sourcePath.fileStem.withoutTags())
            // Another name for a file that a person has saved in the library would only show it twice.
            val path = source.takeIf { acquisition.isBorrowed && targets.findRoot(libraryId, it) != null }
                ?: targets.findPath(libraryId, location, title, names, values, file)
                ?: attention(AcquisitionReason.NOT_WRITABLE, file.sourcePath.shownName)
            val present = findPresentItems()
            val brought = dao
                .findFiles(id)
                .filter { it.kind == AcquisitionFileKind.VIDEO && it.step != ImportStep.SKIPPED }
                .flatMap { it.metadataIds }
                .toSet()
            val confirmed = replacedFiles.find { it.fileIndex == file.fileIndex }
            val video = NewVideo(
                file = file,
                source = source,
                release = createRelease(file, source),
                broughtItems = brought + present,
                presentItems = present,
                confirmed = confirmed,
                streams = measure(file, source)?.streams.orEmpty(),
                runtime = measure(file, source)?.duration,
            )
            var target = targets.findTarget(acquisition, libraryId, title, video, path, profile)
            if (target.obstacle == ImportObstacle.UNKNOWN_FILE) {
                // It can only be restored when the library knows it.
                registerUnknown(target.path, libraryId, file)
                target = targets.findTarget(acquisition, libraryId, title, video, path, profile)
            }
            when (target.obstacle) {
                ImportObstacle.AS_GOOD -> {
                    skip(file, reason = null)
                    dao.setItemState(id, file.metadataIds - present, AcquisitionItemState.SKIPPED)
                    return true
                }

                ImportObstacle.PARTLY_AS_GOOD -> {
                    // Not everything of it is known to be in the library, so the download stays.
                    skip(file, AcquisitionReason.FILE_EXISTS)
                    dao.setItemState(id, file.metadataIds - present, AcquisitionItemState.SKIPPED)
                    return true
                }

                ImportObstacle.FILE_EXISTS, ImportObstacle.UNKNOWN_FILE -> {
                    val lost = title.episodes.filter { it.id in target.lostItems }.map { "S${it.season} E${it.number}" }
                    val name = target.path.fileName.toString()
                    // Replacing the file is only a good choice for those who know that.
                    val detail = if (lost.isEmpty()) name else "$name, which also has ${lost.joinToString()}"
                    saveProblem(file.copy(targetPath = target.path.toString()), AcquisitionReason.FILE_EXISTS, detail)
                    return false
                }

                ImportObstacle.MANAGED_ELSEWHERE -> {
                    attention(AcquisitionReason.MANAGED_ELSEWHERE)
                }

                ImportObstacle.FILE_DELETED -> {
                    if (dao.findItems(id).size == 1) attention(AcquisitionReason.FILE_DELETED)
                    // The others of a pack are still needed.
                    skip(file, AcquisitionReason.FILE_DELETED)
                    return true
                }

                ImportObstacle.SAVED_IN_LIBRARY -> {
                    saveProblem(file, AcquisitionReason.SAVED_IN_LIBRARY, target.path.fileName.toString())
                    return false
                }

                null -> {}
            }
            val targetPath = target.path.toString()
            val isOwn = dao
                .findFiles(id)
                .any { it.fileIndex != file.fileIndex && it.targetPath == targetPath && it.step !in UNSTARTED_STEPS }
            val owner = dao.findFileByTarget(targetPath)
            if (isOwn || (owner != null && owner.acquisitionId != id && owner.isInBetween)) {
                saveProblem(file, AcquisitionReason.FILE_EXISTS, target.path.fileName.toString())
                return false
            }

            val transfer = if (contents.isRemovedAfterwards(acquisition)) FileTransfer.MOVE else FileTransfer.LINK
            val prepared = prepare(file, target.path, transfer)
            dao.forgetReplaced(id, file.fileIndex)
            dao.addReplaced(target.others.map { AcquisitionReplacedFileRow(id, it, file.fileIndex, recycledId = null, isDone = false) })
            val isImported = handle(files.import(createJob(prepared, source, target.old)), prepared)
            if (isImported) target.kept.forEach { files.recordKept(acquisition, it) }
            return isImported
        }

        private suspend fun registerUnknown(
            path: Path,
            libraryId: LibraryId,
            file: AcquisitionFileRow,
        ) {
            try {
                library.register(KnownFile(path, libraryId, targets.findTitlesAt(path).ifEmpty { file.metadataIds }))
            } catch (e: IOException) {
                logger.warn("Failed to add a present file for the import {}", id, e)
                attention(AcquisitionReason.NOT_WRITABLE, path.fileName.toString())
            }
        }

        private suspend fun prepare(
            file: AcquisitionFileRow,
            target: Path,
            transfer: FileTransfer,
        ): AcquisitionFileRow =
            dao.changeFile(id, file.fileIndex, ImportStep.PLANNED) {
                it.copy(
                    targetPath = target.toString(),
                    temporaryPath = FileImporter.createTemporaryPath(target).toString(),
                    transfer = transfer,
                )
            } ?: throw Ended(ImportProgress.REPEAT)

        /** A download without its subtitles is still complete, so nobody is asked about them. */
        private suspend fun transferSubtitle(
            file: AcquisitionFileRow,
            title: ImportTitle,
        ) {
            checkStopped()
            val videos = dao.findFiles(id).filter { it.kind == AcquisitionFileKind.VIDEO && it.step in PRESENT_STEPS }
            val video = planner.findVideo(file, title, videos) ?: return skip(file, AcquisitionReason.FILES_UNCLEAR)
            val source = contents.find(acquisition, file.sourcePath)?.takeIf { it.sizeOrNull() == file.sizeBytes }
            if (source == null) {
                if (waitsForFiles) throw Ended(ImportProgress.FILES_MISSING)
                return skip(file, AcquisitionReason.FOLDER_NOT_FOUND)
            }
            val target = findSubtitlePath(file, video, source)
            // Only the same subtitles can be there.
            if (target.isPresent()) return skip(file, AcquisitionReason.FILE_EXISTS)
            // A copy can be changed without changing what is seeded.
            val prepared = prepare(file.copy(metadataIds = video.metadataIds), target, FileTransfer.COPY)
            when (val result = files.import(createJob(prepared, source))) {
                // Somebody has just put others there, so these need the next number.
                is FileResult.Failed if (result.reason == AcquisitionReason.FILE_EXISTS) -> throw Ended(ImportProgress.REPEAT)

                is FileResult.Failed if (!waitsForFiles || !result.isSourceMissing) -> skip(prepared, result.reason)

                else -> handle(result, prepared)
            }
        }

        /** Several in the same language get numbers, also next to those that are there. Only the same ones keep their path. */
        private suspend fun findSubtitlePath(
            file: AcquisitionFileRow,
            video: AcquisitionFileRow,
            source: Path,
        ): Path {
            val videoPath = fs.getPath(requireNotNull(video.targetPath))
            val suffix = findSubtitleSuffix(file.sourcePath, video.sourcePath)
            val taken = dao
                .findFiles(id)
                .filter { it.fileIndex != file.fileIndex }
                .mapNotNull { it.targetPath }
                .toSet()
            return generateSequence(1) { it + 1 }
                .map { number -> if (number == 1) suffix else numberSubtitleSuffix(suffix, number) }
                .map { videoPath.resolveSibling("${videoPath.fileName.toString().fileStem}$it.${file.sourcePath.fileExtension}") }
                .first { it.toString() !in taken && (!it.isPresent() || it.hasContentOf(source)) }
        }

        /** Returns false when only this file has a problem. */
        private suspend fun handle(
            result: FileResult,
            file: AcquisitionFileRow,
        ): Boolean =
            when (result) {
                is FileResult.Completed -> {
                    if (result.file.step != ImportStep.PLANNED) stopWaiting()
                    true
                }

                is FileResult.Waiting -> {
                    wait(result.reason)
                }

                FileResult.NotReady -> {
                    throw Ended(ImportProgress.ANALYZING)
                }

                FileResult.Changed -> {
                    throw Ended(ImportProgress.REPEAT)
                }

                is FileResult.Failed -> {
                    val detail = result.detail?.shownName
                    val present = dao.findFiles(id).find { it.fileIndex == file.fileIndex }
                    // It was moved while it was linked or copied.
                    if (result.isSourceMissing && present?.step == ImportStep.PLANNED &&
                        waitsForFiles
                    ) {
                        throw Ended(ImportProgress.FILES_MISSING)
                    }
                    if (present != null) saveProblem(present, result.reason, detail)
                    val canGoOn = result.reason in TAKEN_REASONS && present?.step == ImportStep.PLANNED
                    if (canGoOn) false else attention(result.reason, detail)
                }
            }

        private suspend fun replaceOthers() {
            for (file in dao.findFiles(id).filter { it.step == ImportStep.REPLACING }) {
                checkStopped()
                handle(files.replaceOthers(acquisition, file), file)
            }
        }

        // The end

        private suspend fun finish(): ImportProgress {
            val present = findPresentItems()
            val deleted = dao.findFiles(id).filter { it.isLeftOutAsDeleted }.flatMap { it.metadataIds }
            dao.setItemState(id, deleted - present, AcquisitionItemState.SKIPPED)
            val missing = dao.findItems(id).filter { it.state == AcquisitionItemState.WANTED && it.metadataId !in present }
            dao.setItemState(id, missing.map { it.metadataId }, AcquisitionItemState.NOT_INCLUDED)
            val isTorrent = acquisition.protocol == DownloadProtocol.TORRENT
            val isRemoved = !isTorrent && contents.isRemovedAfterwards(acquisition)
            // What the library doesn't have stays with its client.
            val isPartial = isRemoved && !removals.isCompletelyImported(id)
            if (isPartial) logger.info("The download {} stays in its client, as only a part of it was imported", id)
            val removal = AcquisitionRemoval.WITH_FILES.takeIf { isRemoved && !isPartial }
            val finished = states.move(
                id = id,
                from = AcquisitionState.IMPORTING,
                to = if (isTorrent) AcquisitionState.SEEDING else AcquisitionState.FINISHED,
                removal = removal,
                event = AcquisitionEventKind.IMPORTED.takeIf { present.isNotEmpty() },
                quality = files.findQualityOf(id),
            ) { it.copy(importedAt = clock.now(), keptReason = AcquisitionKeptReason.PARTLY_IMPORTED.takeIf { isPartial }) }
            if (finished != null) logger.info("The download {} was imported", id)
            return ImportProgress.FINISHED
        }

        /** Fails or waits for a person, depending on who is to blame and who has chosen it. */
        private suspend fun stop(
            reason: AcquisitionReason,
            detail: String?,
        ): Nothing {
            val isAsked = acquisition.isJudgedByPerson && reason == AcquisitionReason.WRONG_CONTENT
            if (!reason.isFaultOfRelease || isAsked) attention(reason, detail)
            if (hasOtherVideo && reason != AcquisitionReason.DANGEROUS_FILE) attention(AcquisitionReason.FILES_UNCLEAR, detail)
            val keptReason = if (dao.findFiles(id).any { it.step !in UNSTARTED_STEPS }) {
                AcquisitionKeptReason.PARTLY_IMPORTED
            } else {
                contents.findReasonToKeep(acquisition, reason)
            }
            val failed = states.move(
                id = id,
                from = AcquisitionState.IMPORTING,
                to = AcquisitionState.FAILED,
                reason = reason,
                reasonDetail = detail,
                removal = AcquisitionRemoval.WITH_REFUSED_FILES.takeIf { keptReason == null },
                event = AcquisitionEventKind.FAILED,
                blocking = ReleaseBlocking(expiresAt = null, isForAllTitles = reason == AcquisitionReason.DANGEROUS_FILE),
            ) { it.copy(keptReason = keptReason) }
            if (failed != null) logger.info("The download {} can't be imported: {}", id, reason)
            throw Ended(ImportProgress.FINISHED)
        }

        private suspend fun attention(
            reason: AcquisitionReason,
            detail: String? = null,
        ): Nothing {
            moveToAttention(reason, detail)
            throw Ended(ImportProgress.FINISHED)
        }

        /** For a person to look at, unless the files can still appear. */
        private suspend fun missing(
            reason: AcquisitionReason,
            detail: String?,
        ): Nothing {
            if (waitsForFiles) throw Ended(ImportProgress.FILES_MISSING)
            attention(reason, detail)
        }

        private suspend fun moveToAttention(
            reason: AcquisitionReason,
            detail: String?,
        ) {
            states.move(id, AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION, reason, detail)
        }

        private suspend fun wait(reason: AcquisitionWaitingReason): Nothing {
            dao.find(id)?.let { states.setWaiting(it, reason) }
            throw Ended(ImportProgress.WAITING)
        }

        private suspend fun stopWaiting() {
            if (acquisition.waitingReason == null) return
            states.setWaiting(acquisition, null)
            acquisition = dao.find(id) ?: throw Ended(ImportProgress.FINISHED)
        }

        private fun checkStopped() {
            if (isStopped()) throw Ended(ImportProgress.FINISHED)
        }

        private suspend fun skip(
            file: AcquisitionFileRow,
            reason: AcquisitionReason?,
        ) {
            dao.changeFile(id, file.fileIndex, ImportStep.PLANNED) {
                it.copy(
                    step = ImportStep.SKIPPED,
                    targetPath = null,
                    temporaryPath = null,
                    transfer = null,
                    problem = reason,
                    problemDetail = null,
                )
            }
        }

        private suspend fun saveProblem(
            file: AcquisitionFileRow,
            reason: AcquisitionReason,
            detail: String?,
        ) {
            dao.changeFile(id, file.fileIndex, file.step) {
                it.copy(targetPath = file.targetPath, problem = reason, problemDetail = detail)
            }
        }
    }
}

/** The rest of the download can still be imported. */
private val TAKEN_REASONS = setOf(AcquisitionReason.FILE_EXISTS, AcquisitionReason.SAVED_IN_LIBRARY)

/** Something else is at its place. One that was left out for the same reason isn't imported in any case. */
internal val AcquisitionFileRow.isConflict: Boolean
    get() = kind == AcquisitionFileKind.VIDEO && step != ImportStep.SKIPPED && problem == AcquisitionReason.FILE_EXISTS

private fun List<String>.describe(): String? {
    val others = size - NAMED_FILES
    // Nobody reads more names than that.
    return (if (others > 1) take(NAMED_FILES) + "$others others" else this).joinToString().ifEmpty { null }
}

private val AcquisitionFileRow.isLeftOutAsDeleted: Boolean
    get() = kind == AcquisitionFileKind.VIDEO && step == ImportStep.SKIPPED && problem == AcquisitionReason.FILE_DELETED

/** What only exists partially, or only outside of the database. */
internal val AcquisitionFileRow.isInBetween: Boolean
    get() = step == ImportStep.REGISTERED || (step !in UNSTARTED_STEPS && step !in PRESENT_STEPS)

/** Or it has changed since. */
private val FileResult.Failed.isSourceMissing: Boolean
    get() = reason == AcquisitionReason.FOLDER_NOT_FOUND || reason == AcquisitionReason.CLIENT_ERROR

/** All episodes of a file, or its movie. */
internal suspend fun MediaLinkDao.findTitles(link: MediaLink): List<MetadataId> =
    (listOfNotNull(link.metadataId) + findAdditionalEpisodeIds(link.id)).distinct()

internal suspend fun Path.isPresent(): Boolean = runInterruptible(Dispatchers.IO) { exists(NOFOLLOW_LINKS) }

internal suspend fun Path.sizeOrNull(): Long? =
    runInterruptible(Dispatchers.IO) {
        try {
            fileSize()
        } catch (_: IOException) {
            null
        }
    }

/** What can't be read counts as another file. */
private suspend fun Path.hasContentOf(other: Path): Boolean =
    runInterruptible(Dispatchers.IO) {
        try {
            Files.mismatch(this, other) == -1L
        } catch (_: IOException) {
            false
        }
    }

/** Files are found again by their paths, as their positions change once the first ones were moved. */
private fun List<ClientFile>.withKnownIndexes(known: List<AcquisitionFileRow>): List<ClientFile> {
    val indexes = known.associate { it.sourcePath to it.fileIndex }
    var next = (indexes.values.maxOrNull() ?: -1) + 1
    return map { ClientFile(indexes[it.path] ?: next++, it.path, it.sizeBytes) }
}

/**
 * Subtitles that came with the file of [release]. They only fit to it, so they go where it goes, unless somebody has changed them.
 */
internal suspend fun AcquisitionDao.findImportedSubtitles(
    release: MediaLinkReleaseRow?,
    titles: List<MetadataId>,
    mediaLinkDao: MediaLinkDao,
): List<MediaLink> =
    release
        ?.acquisitionId
        ?.let { findFiles(it) }
        .orEmpty()
        .filter { it.kind == AcquisitionFileKind.SUBTITLE && it.step in PRESENT_STEPS && it.metadataIds.toSet() == titles.toSet() }
        .mapNotNull { file ->
            val link = file.mediaLinkId?.let { mediaLinkDao.findById(it) }
            link?.takeIf { it.filePath == file.targetPath }
        }
