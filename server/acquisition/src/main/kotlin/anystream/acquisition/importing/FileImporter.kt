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

import anystream.acquisition.decision.isFromServer
import anystream.acquisition.download.DownloadClientException
import anystream.db.AcquisitionDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.RecycledFileDao
import anystream.db.toEvent
import anystream.di.ServerScope
import anystream.disc.readFileVersion
import anystream.library.files.KnownFile
import anystream.library.files.LibraryFiles
import anystream.library.files.RecycleRefusal
import anystream.library.files.RecycleRequest
import anystream.library.files.RecycleResult
import anystream.library.files.RestoreResult
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionReplacedFileRow
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionWaitingReason
import anystream.models.ContentAccess
import anystream.models.CopyStep
import anystream.models.FileTransfer
import anystream.models.ImportStep
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.RecycledFileId
import anystream.models.ReleaseOrigin
import anystream.util.createTemporaryName
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

/** Left on a disk after a copy. */
internal const val FREE_BYTES_KEPT = 1_000_000_000L
private const val EVENTS_CHECKED = 500
private const val COPY_ATTEMPTS = 2

/** A file that is played for longer is replaced anyway. */
private val LONGEST_USE = 12.hours

/** What is needed to put one file into the library, or to go on with it. */
class FileImport(
    val acquisition: AcquisitionRow,
    val file: AcquisitionFileRow,
    /** Null when the download doesn't have it anymore. */
    val source: Path?,
    /** The folder of the library, which nothing may leave. */
    val root: Path,
    /** What is stored with a video. */
    val release: MediaLinkReleaseRow?,
    /** The file at the target that is replaced. */
    val old: MediaLink? = null,
    /** Everything of the download that is in the library already. */
    val presentItems: Set<MetadataId> = emptySet(),
    /** The file at the target that a person wants to have replaced. */
    val confirmed: FileInPlace? = null,
    /** Asked while the file is copied and compared, which can take long. */
    val isStopped: () -> Boolean = { false },
)

sealed interface FileResult {
    /** At [ImportStep.REGISTERED] or later, or at [ImportStep.PLANNED] when it was only brought to an end. */
    class Completed(
        val file: AcquisitionFileRow,
    ) : FileResult

    /** It goes on by itself, from the step that it has. */
    class Waiting(
        val reason: AcquisitionWaitingReason,
    ) : FileResult

    /** The new file still has to be analyzed before the old ones go. */
    data object NotReady : FileResult

    /** The library is as it was, unless its step says something else. */
    class Failed(
        val reason: AcquisitionReason,
        val detail: String?,
    ) : FileResult

    /** Something else has changed the file, so it has to be read again. */
    data object Changed : FileResult
}

/**
 * Brings single files into the library. Every step is stored before its work, and each can be done again after the server
 * was stopped in the middle of it. A file of the library is only moved away once the new one is complete next to it.
 */
@SingleIn(ServerScope::class)
@Inject
class FileImporter(
    private val dao: AcquisitionDao,
    private val mediaLinkDao: MediaLinkDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val recycledFileDao: RecycledFileDao,
    private val library: LibraryFiles,
    private val downloadFiles: DownloadFiles,
    private val targets: ImportTargets,
    private val locks: TitleLocks,
    private val operations: FileOperations,
    private val playing: PlayingFiles,
    private val copies: CopyActivity,
    private val fs: FileSystem,
    private val clock: Clock,
) {
    private class Stopped(
        val result: FileResult,
    ) : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** Nobody needs the copy anymore. */
    private class CopyStopped : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Looking whether a path is free and taking it are two steps. */
    private val placing = Mutex()

    /** Temporary files that this process has compared with the download. Those of an earlier one can end anywhere. */
    private val completedCopies = ConcurrentHashMap.newKeySet<String>()

    /** Imports a file, or goes on at its step. Its paths are already planned. */
    suspend fun import(job: FileImport): FileResult = run(job, isOnlyFinished = false)

    /** Completes a file at a step in between, or removes what was written of it, so that it can be planned again. */
    suspend fun goOn(job: FileImport): FileResult = run(job, isOnlyFinished = true)

    /**
     * The same when nothing may wait for something. A copy whose place isn't free yet is removed too.
     *
     * @param keepsCopies leaves copies with the right size, which [goOn] compares afterwards.
     */
    suspend fun finishInterrupted(
        job: FileImport,
        keepsCopies: Boolean = false,
    ): FileResult {
        job.file.temporaryPath?.let(completedCopies::remove)
        return runSteps(job) { run(isOnlyFinished = true, comparesCopies = false, keepsCopies = keepsCopies) }
    }

    /** The import of this download has come to an end, or waits for something. */
    internal fun finishCopies(id: AcquisitionId) = copies.finish(id)

    /**
     * Removes what [finishInterrupted] couldn't complete of a download that nobody goes on with. The file that was there before
     * gets its place back.
     */
    suspend fun abandon(job: FileImport): FileResult = runSteps(job) { abandon() }

    private suspend fun run(
        job: FileImport,
        isOnlyFinished: Boolean,
    ): FileResult = runSteps(job) { run(isOnlyFinished) }

    private suspend fun runSteps(
        job: FileImport,
        action: suspend Steps.() -> AcquisitionFileRow,
    ): FileResult {
        val target = fs.getPath(job.file.targetPath ?: return FileResult.Changed)
        val temporary = fs.getPath(job.file.temporaryPath ?: return FileResult.Changed)
        return try {
            if (!isSafe(job, target, temporary)) fail(AcquisitionReason.NOT_WRITABLE, target.parent)
            if (!library.isConnected(target)) wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
            library.hold(target).use {
                library.hold(temporary).use { FileResult.Completed(Steps(job, target, temporary).action()) }
            }
        } catch (e: Stopped) {
            e.result
        }
    }

    /** After resolving links, both paths are below the folder of the library. */
    private suspend fun isSafe(
        job: FileImport,
        target: Path,
        temporary: Path,
    ): Boolean {
        val isBelow = target == target.normalize() && target != job.root && target.startsWith(job.root) && temporary.parent == target.parent
        if (!isBelow) return false
        return onDisk {
            val folder = generateSequence(target.parent) { it.parent }.first { it == job.root || it.exists(NOFOLLOW_LINKS) }
            try {
                // A missing root is noticed later.
                !job.root.exists() || folder.toRealPath().startsWith(job.root.toRealPath())
            } catch (_: IOException) {
                false
            }
        }
    }

    private fun fail(
        reason: AcquisitionReason,
        path: Path?,
    ): Nothing = throw Stopped(FileResult.Failed(reason, path?.fileName?.toString()))

    private fun wait(reason: AcquisitionWaitingReason): Nothing = throw Stopped(FileResult.Waiting(reason))

    private suspend fun <T> onDisk(action: () -> T): T = runInterruptible(Dispatchers.IO, action)

    private suspend fun Path.hasSize(size: Long): Boolean =
        onDisk {
            try {
                isRegularFile(NOFOLLOW_LINKS) && fileSize() == size
            } catch (_: IOException) {
                false
            }
        }

    /** One file on its way. */
    private inner class Steps(
        private val job: FileImport,
        private val target: Path,
        private val temporary: Path,
    ) {
        private val acquisition = job.acquisition
        private var file = job.file
        private val createdFolders = mutableListOf<Path>()

        /**
         * @param comparesCopies whether a copy of an earlier process may be compared, which takes a while.
         * @param keepsCopies whether it stays for that otherwise.
         */
        suspend fun run(
            isOnlyFinished: Boolean,
            comparesCopies: Boolean = true,
            keepsCopies: Boolean = false,
        ): AcquisitionFileRow {
            val isPlaced = when (file.step) {
                ImportStep.TRANSFERRING -> isLinked(target)
                ImportStep.PLACED_TEMPORARY -> isTemporaryComplete() || (comparesCopies && isLinked(temporary))
                else -> true
            }
            if (!isPlaced) {
                val source = job.source
                val canBeCompared = source != null && source.hasSize(file.sizeBytes) && temporary.hasSize(file.sizeBytes)
                when {
                    !canBeCompared -> startAgain()
                    comparesCopies -> if (!isSameAs(source, createMeter())) startAgain() else checkReadable(source)
                    keepsCopies -> return file
                    else -> startAgain()
                }
            }
            if (file.step == ImportStep.TRANSFERRING) moveTo(ImportStep.PLACED)
            if (file.step == ImportStep.PLANNED) {
                if (isOnlyFinished) return file
                if (job.old == null) transfer() else transferNextToOld(job.old)
            }
            if (file.step == ImportStep.PLACED_TEMPORARY) prepareReplacement()
            locks.withChoices(requireNotNull(acquisition.metadataId)) {
                if (file.step == ImportStep.OLD_IN_BIN) moveOldToBin()
                if (file.step == ImportStep.RENAMED) takePlaceOfOld()
                if (file.step == ImportStep.PLACED) takePlace()
                if (file.step == ImportStep.PLACED || file.step == ImportStep.RENAMED) register()
            }
            if (file.step == ImportStep.REGISTERED) complete()
            return file
        }

        suspend fun abandon(): AcquisitionFileRow {
            if (file.step == ImportStep.OLD_IN_BIN || file.step == ImportStep.RENAMED) putOldBack(findRecycled())
            if (file.isInBetween && file.step != ImportStep.REGISTERED) startAgain()
            return file
        }

        private suspend fun change(change: (AcquisitionFileRow) -> AcquisitionFileRow) {
            file = dao.changeFile(acquisition.id, file.fileIndex, file.step, change) ?: throw Stopped(FileResult.Changed)
        }

        private suspend fun moveTo(step: ImportStep) = change { it.copy(step = step) }

        // Getting the data next to its place

        private suspend fun findSource(): Path {
            val source = job.source ?: throw Stopped(FileResult.Failed(AcquisitionReason.FOLDER_NOT_FOUND, file.sourcePath.fileName))
            // It has changed since it was checked.
            if (!source.hasSize(file.sizeBytes)) {
                val reason = if (source.isPresent()) AcquisitionReason.CLIENT_ERROR else AcquisitionReason.FOLDER_NOT_FOUND
                fail(reason, source)
            }
            return source
        }

        /** To a path that is free. */
        private suspend fun transfer() {
            val source = findSource()
            val isThere = target.isPresent()
            if (isThere && !isSameFile(target, source)) fail(AcquisitionReason.FILE_EXISTS, target)
            // The server deletes its own downloads one day, and with it the only file.
            if (isThere && !acquisition.isBorrowed && isOnlyFile(source)) fail(AcquisitionReason.SAVED_IN_LIBRARY, target)
            createFolders()
            // Whoever has put it there, it isn't a file of the server.
            val transfer = if (isThere && !isImported()) FileTransfer.NONE else file.transfer
            change { it.copy(step = ImportStep.TRANSFERRING, transfer = transfer, problem = null, problemDetail = null) }
            if (!isThere && !link(target, source)) copyAndCompare(source)
            moveTo(ImportStep.PLACED)
        }

        private suspend fun transferNextToOld(old: MediaLink) {
            val source = findSource()
            if (isInUse(acquisition, old.id)) wait(AcquisitionWaitingReason.FILE_IN_USE)
            createFolders()
            dao.addReplaced(listOf(AcquisitionReplacedFileRow(acquisition.id, old.id, file.fileIndex, recycledId = null, isDone = false)))
            change { it.copy(step = ImportStep.PLACED_TEMPORARY, problem = null, problemDetail = null) }
            if (!link(temporary, source)) copyAndCompare(source)
            checkReadable(source)
        }

        /** Before another file goes away for it. */
        private suspend fun checkReadable(source: Path) {
            if (file.step != ImportStep.PLACED_TEMPORARY) return
            if (file.kind == AcquisitionFileKind.VIDEO) {
                val measured = library.measure(temporary) ?: giveUp(AcquisitionReason.NOT_CHECKED, source)
                if (measured.mainVideo == null) giveUp(AcquisitionReason.BROKEN_FILE, source)
            }
            completedCopies += temporary.toString()
        }

        private suspend fun createFolders() {
            try {
                val missing = onDisk { generateSequence(target.parent) { it.parent }.takeWhile { !it.isDirectory() }.toList().asReversed() }
                // The disk was removed at this moment.
                if (missing.any { !it.startsWith(job.root) || it == job.root }) return
                missing.forEach { folder ->
                    operations.createFolder(folder)
                    createdFolders.add(folder)
                }
            } catch (_: FileAlreadyExistsException) {
                if (!onDisk { target.parent.isDirectory() }) failWithoutFolders(AcquisitionReason.FILE_EXISTS)
            } catch (_: IOException) {
                if (!library.isConnected(target)) wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
                // Also a folder needs some room.
                if (!hasSpaceFor(0)) {
                    deleteCreatedFolders()
                    wait(AcquisitionWaitingReason.NOT_ENOUGH_SPACE)
                }
                failWithoutFolders(AcquisitionReason.NOT_WRITABLE)
            }
        }

        private suspend fun failWithoutFolders(reason: AcquisitionReason): Nothing {
            deleteCreatedFolders()
            fail(reason, target.parent)
        }

        /** False when the disk or the system doesn't allow it, so that the file has to be copied. */
        private suspend fun link(
            path: Path,
            source: Path,
        ): Boolean {
            if (file.transfer == FileTransfer.COPY) return false
            return try {
                operations.link(path, source)
                true
            } catch (_: FileAlreadyExistsException) {
                giveUp(AcquisitionReason.FILE_EXISTS, target)
            } catch (_: IOException) {
                // A moved file is copied too, and deleted at the end.
                if (file.transfer == FileTransfer.LINK) change { it.copy(transfer = FileTransfer.COPY) }
                false
            }
        }

        /** A second difference isn't chance anymore. */
        private suspend fun copyAndCompare(source: Path) {
            val meter = createMeter()
            repeat(COPY_ATTEMPTS) {
                copy(source, meter)
                if (isSameAs(source, meter)) return
                logger.warn("A copy of the import {} isn't the same as the download", acquisition.id)
                deleteTemporary()
            }
            giveUp(AcquisitionReason.COPY_DIFFERS, target)
        }

        private suspend fun createMeter(): CopyActivity.Meter {
            val others = dao.findFiles(acquisition.id).filter { it.fileIndex != file.fileIndex && it.step != ImportStep.SKIPPED }
            val done = others.filter { it.step in PRESENT_STEPS }.sumOf { it.sizeBytes }
            return copies.createMeter(acquisition.id, file.sizeBytes + others.sumOf { it.sizeBytes }, done, file.sizeBytes)
        }

        private suspend fun CopyActivity.Meter.count(bytes: Long) {
            currentCoroutineContext().ensureActive()
            add(bytes)
            if (job.isStopped()) throw CopyStopped()
        }

        private suspend fun stopCopying(): Nothing {
            startAgain()
            throw Stopped(FileResult.Changed)
        }

        /** Nothing may be replaced or deleted for a copy before this. */
        private suspend fun isSameAs(
            source: Path,
            meter: CopyActivity.Meter,
        ): Boolean {
            meter.start(CopyStep.COMPARING)
            return try {
                operations.hasSameContent(source, temporary) { meter.count(it) }
            } catch (_: CopyStopped) {
                stopCopying()
            } catch (_: IOException) {
                if (!library.isConnected(target)) wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
                if (!source.hasSize(file.sizeBytes)) giveUp(AcquisitionReason.CLIENT_ERROR, source)
                // What can't be read isn't a copy.
                false
            }
        }

        private suspend fun copy(
            source: Path,
            meter: CopyActivity.Meter,
        ) {
            if (!hasSpaceFor(file.sizeBytes)) waitForSpace()
            meter.start(CopyStep.COPYING)
            try {
                operations.copy(source, temporary) { meter.count(it) }
            } catch (_: CopyStopped) {
                stopCopying()
            } catch (_: IOException) {
                // What was written is removed when it's back.
                if (!library.isConnected(target)) wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
                if (!hasSpaceFor(0)) waitForSpace()
                if (!source.hasSize(file.sizeBytes)) giveUp(AcquisitionReason.CLIENT_ERROR, source)
                giveUp(AcquisitionReason.NOT_WRITABLE, target.parent)
            }
            // It can have changed while it was read.
            if (!source.hasSize(file.sizeBytes) || !temporary.hasSize(file.sizeBytes)) giveUp(AcquisitionReason.CLIENT_ERROR, source)
        }

        private suspend fun hasSpaceFor(bytes: Long): Boolean =
            try {
                val folder = onDisk { generateSequence(target.parent) { it.parent }.firstOrNull { it == job.root || it.isDirectory() } }
                operations.findFreeBytes(folder ?: job.root) >= bytes + FREE_BYTES_KEPT
            } catch (_: IOException) {
                true
            }

        private suspend fun waitForSpace(): Nothing {
            startAgain()
            wait(AcquisitionWaitingReason.NOT_ENOUGH_SPACE)
        }

        private suspend fun giveUp(
            reason: AcquisitionReason,
            path: Path,
        ): Nothing {
            startAgain()
            fail(reason, path)
        }

        /**
         * Removes what was written, so that nothing is left of it. The file of the download is still there. As long as that isn't
         * possible, the step stays, or nobody would know about the temporary file anymore.
         */
        private suspend fun startAgain() {
            deleteTemporary()
            deleteCreatedFolders()
            moveTo(ImportStep.PLANNED)
        }

        private suspend fun deleteTemporary() {
            completedCopies -= temporary.toString()
            // Without its disk, it would only seem to be gone.
            if (!library.isConnected(target)) wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
            try {
                operations.delete(temporary)
            } catch (e: IOException) {
                logger.warn("Failed to delete a temporary file of the import {}", acquisition.id, e)
                if (temporary.isPresent()) fail(AcquisitionReason.NOT_WRITABLE, target.parent)
            }
        }

        private suspend fun deleteCreatedFolders() {
            onDisk {
                // Another import can use them by now.
                createdFolders.asReversed().forEach { folder ->
                    try {
                        folder.deleteIfExists()
                    } catch (_: DirectoryNotEmptyException) {
                    } catch (e: IOException) {
                        logger.warn("Failed to delete the empty folder {}", folder, e)
                    }
                }
            }
            createdFolders.clear()
        }

        /**
         * The server was stopped while it linked. At the target, only a link can be, as copies have another name and nothing was at
         * this path before.
         */
        private suspend fun isLinked(path: Path): Boolean {
            if (job.source == null || !isSameFile(path, job.source)) return false
            checkReadable(job.source)
            return true
        }

        private suspend fun isTemporaryComplete(): Boolean = temporary.toString() in completedCopies && temporary.hasSize(file.sizeBytes)

        /**
         * Whether the new file is at the target, when the temporary one is gone. The server can have been stopped right after it was
         * moved, and somebody can have put another one there since. Copies have the time of the download.
         */
        private suspend fun isInPlace(): Boolean {
            val source = job.source ?: return false
            if (!target.hasSize(file.sizeBytes)) return false
            return isSameFile(target, source) || target.versionOrNull() == source.versionOrNull()
        }

        // Taking a free path

        private suspend fun takePlace() {
            // Links have it already.
            if (temporary.isPresent()) {
                findOthers().forEach { checkReplaceable(it) }
                try {
                    placing.withLock { operations.rename(temporary, target) }
                } catch (_: FileAlreadyExistsException) {
                    giveUp(AcquisitionReason.FILE_EXISTS, target)
                } catch (_: IOException) {
                    giveUp(AcquisitionReason.NOT_WRITABLE, target.parent)
                }
            } else if (!isInPlace()) {
                startAgain()
                throw Stopped(FileResult.Changed)
            }
        }

        /** Files at other paths that go once the new one is in the library. */
        private suspend fun findOthers(): List<MediaLink> =
            dao
                .findReplaced(acquisition.id)
                .filter { it.fileIndex == file.fileIndex && !it.isDone }
                .mapNotNull { mediaLinkDao.findById(it.mediaLinkId) }

        /** Without it nothing is changed, and it's planned again: the copy isn't needed anymore, or a person is asked first. */
        private suspend fun checkReplaceable(old: MediaLink) {
            if (targets.mayReplace(acquisition, old, job.confirmed)) return
            startAgain()
            throw Stopped(FileResult.Changed)
        }

        // Taking the path of another file

        private suspend fun findOld(): MediaLink? = mediaLinkDao.findByFilePath(target.toString())

        /** Everything is checked again that can have changed since the copy was started. */
        private suspend fun prepareReplacement() {
            val old = findOld()
            if (old == null || !target.isPresent()) {
                // Somebody has removed it, so there is nothing to replace.
                startAgain()
                throw Stopped(FileResult.Changed)
            }
            checkReplaceable(old)
            val isConfirmed = job.confirmed?.isSameAs(old) == true
            val isCovered = (job.presentItems + file.metadataIds).containsAll(mediaLinkDao.findTitles(old))
            if (!isCovered && !isConfirmed) giveUp(AcquisitionReason.FILE_EXISTS, target)
            // A person can decide that another download loses its file, but not that this one does.
            if (isOwnFile(acquisition, target)) giveUp(AcquisitionReason.SAVED_IN_LIBRARY, target)
            if (!isConfirmed && isFileOfDownload(acquisition, target)) giveUp(AcquisitionReason.FILE_EXISTS, target)
            if (isInUse(acquisition, old.id)) wait(AcquisitionWaitingReason.FILE_IN_USE)
            moveTo(ImportStep.OLD_IN_BIN)
        }

        private suspend fun moveOldToBin() {
            if (!temporary.hasSize(file.sizeBytes)) {
                putOldBack(findRecycled())
                startAgain()
                throw Stopped(FileResult.Changed)
            }
            val old = findOld()
            if (old != null) {
                // Otherwise it was moved already, and the server was stopped before that was stored.
                if (target.isPresent()) checkReplaceable(old)
                val recycled = recycleOld(old)
                val replaced = AcquisitionReplacedFileRow(acquisition.id, old.id, file.fileIndex, recycledId = null, isDone = false)
                dao.addReplaced(listOf(replaced))
                dao.finishReplaced(acquisition.id, old.id, recycled)
            }
            moveTo(ImportStep.RENAMED)
        }

        private suspend fun recycleOld(old: MediaLink): RecycledFileId? {
            val titles = mediaLinkDao.findTitles(old)
            val subtitles = dao.findImportedSubtitles(releaseDao.find(old.id), titles, mediaLinkDao)
            val request = RecycleRequest(old, titles, acquisition.title.orEmpty(), keepsRecord = true, subtitles = subtitles)
            return when (val result = library.recycle(request)) {
                is RecycleResult.Moved -> {
                    result.file.id
                }

                RecycleResult.NotFound -> {
                    null
                }

                is RecycleResult.Refused -> {
                    when (result.reason) {
                        // The new file stays next to it until the disk is back.
                        RecycleRefusal.DISCONNECTED -> wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)

                        RecycleRefusal.NOT_WRITABLE -> giveUp(AcquisitionReason.NOT_WRITABLE, target.parent)

                        RecycleRefusal.CHANGED, RecycleRefusal.USED_BY_OTHERS -> giveUp(AcquisitionReason.FILE_EXISTS, target)
                    }
                }
            }
        }

        private suspend fun takePlaceOfOld() {
            when {
                temporary.isPresent() -> {
                    try {
                        placing.withLock { operations.rename(temporary, target) }
                    } catch (_: FileAlreadyExistsException) {
                        // Somebody was faster. Both the old and the new file are kept until a person has decided.
                        replaceUnknown(job.confirmed ?: fail(AcquisitionReason.FILE_EXISTS, target))
                    } catch (_: IOException) {
                        if (!library.isConnected(target)) wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
                        putOldBack(findRecycled())
                        giveUp(AcquisitionReason.NOT_WRITABLE, target.parent)
                    }
                }

                !isInPlace() -> {
                    // The new file is gone, whoever removed it. Another one at its place stays, and a person is asked.
                    if (!target.isPresent()) putOldBack(findRecycled())
                    startAgain()
                    throw Stopped(FileResult.Changed)
                }
            }
        }

        /** The file that somebody has put at the path meanwhile goes to the recycle bin as well, once a person was shown it. */
        private suspend fun replaceUnknown(confirmed: FileInPlace) {
            val present = try {
                onDisk { target.readFileVersion() }
            } catch (_: IOException) {
                null
            }
            if (confirmed.path != target || confirmed.version != present) fail(AcquisitionReason.FILE_EXISTS, target)
            recordReplaced(acquisition, file)
            val added = library.register(KnownFile(target, requireNotNull(acquisition.libraryId), file.metadataIds, release = null))
            if (!confirmed.isSameAs(added)) fail(AcquisitionReason.FILE_EXISTS, target)
            dao.finishReplaced(acquisition.id, added.id, recycleOld(added))
            moveTo(ImportStep.RENAMED)
            throw Stopped(FileResult.Changed)
        }

        private suspend fun findRecycled(): RecycledFileId? {
            val old = findOld() ?: return null
            if (target.isPresent()) return null
            val stored = dao.findReplaced(acquisition.id).find { it.fileIndex == file.fileIndex && it.mediaLinkId == old.id }?.recycledId
            // The server can have been stopped before it was stored.
            return stored ?: findMoved(acquisition, old.id)
        }

        /** Stops everything when that isn't possible, as the new file is the only one then. */
        private suspend fun putOldBack(id: RecycledFileId?) {
            if (id == null) return
            val release = findOld()?.let { releaseDao.find(it.id) }
            when (val result = library.restore(id)) {
                is RestoreResult.Restored -> {
                    // Nobody decided to keep it, so it can still be replaced.
                    release?.let { releaseDao.save(it.copy(mediaLinkId = result.link.id)) }
                }

                RestoreResult.NotFound -> {}

                RestoreResult.Disconnected -> {
                    wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
                }

                RestoreResult.PathTaken -> {
                    fail(AcquisitionReason.FILE_EXISTS, target)
                }

                RestoreResult.NotWritable -> {
                    fail(AcquisitionReason.NOT_WRITABLE, target.parent)
                }
            }
        }

        // In the library

        private suspend fun register() {
            // A link needs no time, so it's there before anybody could be asked. The chosen file stays the one of the version.
            val hasPlace = findOthers().none { targets.isStillChosen(acquisition, it) }
            val origin = if (file.transfer == FileTransfer.NONE) ReleaseOrigin.PRESENT else ReleaseOrigin.IMPORTED
            val known = KnownFile(
                path = target,
                libraryId = requireNotNull(acquisition.libraryId),
                titleIds = file.metadataIds,
                release = job.release?.copy(
                    versionId = job.release.versionId.takeIf { hasPlace },
                    origin = origin,
                    importedAt = clock.now(),
                ),
                acquisitionId = acquisition.id,
                fileIndex = file.fileIndex,
            )
            try {
                library.register(known)
            } catch (e: IOException) {
                logger.warn("Failed to add a file of the import {} to the library", acquisition.id, e)
                if (!library.isConnected(target)) wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
                fail(AcquisitionReason.NOT_WRITABLE, target.parent)
            } catch (e: IllegalArgumentException) {
                // The title or the folder of the library was removed meanwhile.
                logger.warn("A file of the import {} doesn't belong to the library anymore", acquisition.id, e)
                fail(AcquisitionReason.FILES_UNCLEAR, target)
            }
            // The step is stored together with the record.
            file = dao.findFiles(acquisition.id).find { it.fileIndex == file.fileIndex && it.step == ImportStep.REGISTERED }
                ?: throw Stopped(FileResult.Changed)
        }

        private suspend fun complete() {
            if (file.transfer == FileTransfer.MOVE) deleteSource()
            recordReplaced(acquisition, file)
            val hasOthers = dao.findReplaced(acquisition.id).any { it.fileIndex == file.fileIndex && !it.isDone }
            moveTo(if (hasOthers) ImportStep.REPLACING else ImportStep.DONE)
        }

        /** The same folder can have two paths in a container, then there is only one file. */
        private suspend fun isOnlyFile(source: Path): Boolean {
            if (!isSameFile(source, target)) return false
            val links = onDisk { runCatching { (Files.getAttribute(target, "unix:nlink") as Number).toInt() }.getOrNull() }
            if (links != null && links < 2) return true
            return try {
                operations.isSameEntry(source, target)
            } catch (_: IOException) {
                true
            }
        }

        /** Whether the file at the target is one that the server has put there, and still the same. */
        private suspend fun isImported(): Boolean {
            val link = findOld() ?: return false
            return releaseDao.find(link.id).isFromServer && target.versionOrNull()?.let(link::hasVersion) == true
        }

        private suspend fun deleteSource() {
            val source = job.source ?: return
            // Otherwise the download can have the last one.
            if (!isImported() || isOnlyFile(source)) return
            try {
                operations.delete(source)
            } catch (e: IOException) {
                // The client removes it together with the rest.
                logger.warn("Failed to delete a file of the import {} that is in the library now", acquisition.id, e)
            }
        }
    }

    /**
     * Moves the files at other paths into the recycle bin that the new [file] replaces. All files of the download have to be
     * in the library, as several new ones can take the place of an old one.
     */
    suspend fun replaceOthers(
        acquisition: AcquisitionRow,
        file: AcquisitionFileRow,
    ): FileResult {
        if (file.step != ImportStep.REPLACING) return FileResult.Completed(file)
        val replaced = dao.findReplaced(acquisition.id).filter { it.fileIndex == file.fileIndex && !it.isDone }
        val newId = file.mediaLinkId
        val state = newId?.let { mediaLinkDao.getLifecycleState(it) }
        return try {
            val isUsable = state != null && state != LifecycleState.FAILED && isInLibrary(newId)
            if (isUsable && state != LifecycleState.READY) return FileResult.NotReady
            // Without the new file, all others stay.
            if (isUsable) {
                locks.withChoices(requireNotNull(acquisition.metadataId)) {
                    replaced.forEach { other ->
                        val old = mediaLinkDao.findById(other.mediaLinkId)
                        when {
                            // It was moved, but the server was stopped before it could store that.
                            old == null -> dao.finishReplaced(acquisition.id, other.mediaLinkId, findMoved(acquisition, other.mediaLinkId))

                            mayReplaceOther(acquisition, old, newId) -> replaceOther(acquisition, old, newId)
                        }
                    }
                }
            }
            recordReplaced(acquisition, file)
            finishReplacing(acquisition, file)
        } catch (e: Stopped) {
            e.result
        }
    }

    private suspend fun finishReplacing(
        acquisition: AcquisitionRow,
        file: AcquisitionFileRow,
    ): FileResult =
        dao
            .changeFile(acquisition.id, file.fileIndex, ImportStep.REPLACING) { it.copy(step = ImportStep.DONE) }
            ?.let(FileResult::Completed)
            ?: FileResult.Changed

    /** While its disk is away, nobody knows. */
    private suspend fun isInLibrary(id: MediaLinkId): Boolean {
        val link = mediaLinkDao.findById(id) ?: return false
        val path = link.filePath?.let(fs::getPath) ?: return false
        if (link.missingSince == null && path.isPresent()) return true
        if (!library.isConnected(path)) wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
        return false
    }

    private suspend fun isOwnFile(
        acquisition: AcquisitionRow,
        path: Path,
    ): Boolean = downloadFiles.isOneOf(downloadFiles.find(acquisition), path)

    private suspend fun isFileOfDownload(
        acquisition: AcquisitionRow,
        path: Path,
    ): Boolean =
        try {
            downloadFiles.hasFile(acquisition, path)
        } catch (_: DownloadClientException) {
            wait(AcquisitionWaitingReason.CLIENT_UNREACHABLE)
        }

    /** The new file isn't the one of the version anymore when a person has chosen another one since. */
    private suspend fun mayReplaceOther(
        acquisition: AcquisitionRow,
        old: MediaLink,
        newId: MediaLinkId,
    ): Boolean {
        val isOutdated = acquisition.versionId != null && releaseDao.find(newId)?.versionId != acquisition.versionId
        if (!isOutdated && targets.mayReplace(acquisition, old)) return true
        logger.info("A file stays next to the new one, as it was chosen or exchanged, or can be another episode by now: {}", old.id)
        recordKept(acquisition, old)
        dao.finishReplaced(acquisition.id, old.id, recycledId = null)
        return false
    }

    private suspend fun replaceOther(
        acquisition: AcquisitionRow,
        old: MediaLink,
        newId: MediaLinkId,
    ) {
        val present = dao
            .findFiles(acquisition.id)
            .filter { it.step in PRESENT_STEPS && it.kind == AcquisitionFileKind.VIDEO }
            .filter { other -> other.mediaLinkId?.let { isInLibrary(it) } == true }
            .map { other -> other to other.mediaLinkId?.let { mediaLinkDao.getLifecycleState(it) } }
            .filter { (_, state) -> state != null && state != LifecycleState.FAILED }
        val titles = mediaLinkDao.findTitles(old)
        val isCovered = old.id != newId && titles.isNotEmpty() && present.flatMap { it.first.metadataIds }.containsAll(titles)
        if (!isCovered) return dao.finishReplaced(acquisition.id, old.id, recycledId = null)
        val ready = present.filter { (_, state) -> state == LifecycleState.READY }.flatMap { it.first.metadataIds }
        if (!ready.containsAll(titles)) throw Stopped(FileResult.NotReady)
        if (isInUse(acquisition, old.id)) wait(AcquisitionWaitingReason.FILE_IN_USE)
        if (old.filePath?.let { isFileOfDownload(acquisition, fs.getPath(it)) } == true) {
            logger.info("A file stays next to the new one, as a download client still has it: {}", old.id)
            recordKept(acquisition, old)
            return dao.finishReplaced(acquisition.id, old.id, recycledId = null)
        }
        val request = RecycleRequest(old, titles, acquisition.title.orEmpty(), keepsRecord = false, replacedBy = newId)
        val recycled = when (val result = library.recycle(request)) {
            is RecycleResult.Moved -> {
                result.file.id
            }

            RecycleResult.NotFound -> {
                null
            }

            is RecycleResult.Refused -> {
                when (result.reason) {
                    RecycleRefusal.DISCONNECTED -> {
                        wait(AcquisitionWaitingReason.LIBRARY_DISCONNECTED)
                    }

                    RecycleRefusal.NOT_WRITABLE -> {
                        fail(AcquisitionReason.NOT_WRITABLE, old.filePath?.let(fs::getPath)?.parent)
                    }

                    // It isn't the file anymore that should have been replaced, so both stay.
                    RecycleRefusal.CHANGED, RecycleRefusal.USED_BY_OTHERS -> {
                        recordKept(acquisition, old)
                        null
                    }
                }
            }
        }
        dao.finishReplaced(acquisition.id, old.id, recycled)
    }

    private suspend fun findMoved(
        acquisition: AcquisitionRow,
        id: MediaLinkId,
    ): RecycledFileId? =
        recycledFileDao.findAll(ContentAccess.All).firstOrNull { it.mediaLinkId == id && it.plannedAt >= acquisition.createdAt }?.id

    private suspend fun isInUse(
        acquisition: AcquisitionRow,
        id: MediaLinkId,
    ): Boolean {
        if (id !in playing.findPlaying()) return false
        val since = acquisition.waitingAt?.takeIf { acquisition.waitingReason == AcquisitionWaitingReason.FILE_IN_USE }
        return since == null || clock.now() - since < LONGEST_USE
    }

    /** What was measured in the new files, as names can be wrong. */
    internal suspend fun findQualityOf(id: AcquisitionId): String? =
        dao
            .findFiles(id)
            .filter { it.kind == AcquisitionFileKind.VIDEO && it.step in PRESENT_STEPS }
            .mapNotNull { file -> file.mediaLinkId?.let { releaseDao.find(it) }?.release }
            .firstNotNullOfOrNull(::findQuality)

    /** One entry of the history for each file in the recycle bin, also when it's done again. */
    private suspend fun recordReplaced(
        acquisition: AcquisitionRow,
        file: AcquisitionFileRow,
    ) {
        val replaced = dao.findReplaced(acquisition.id).filter { it.fileIndex == file.fileIndex && it.isDone }
        val recycled = replaced.mapNotNull { it.recycledId }
        if (recycled.isEmpty()) return
        val recorded = dao
            .findEvents(ContentAccess.All, EVENTS_CHECKED, acquisitionId = acquisition.id)
            .events
            .mapNotNull { it.recycledId }
            .toSet()
        for (id in recycled - recorded) {
            val old = recycledFileDao.find(id) ?: continue
            val event = acquisition.toEvent(AcquisitionEventKind.REPLACED, clock.now(), old.metadataIds)
            dao.addEvent(event.copy(quality = findQuality(old.release), reasonDetail = old.originalPath.shownName, recycledId = id))
        }
    }

    /** Tells people once that the library has an [old] file and the new one. */
    internal suspend fun recordKept(
        acquisition: AcquisitionRow,
        old: MediaLink,
    ) {
        val name = old.filePath?.shownName ?: return
        val events = dao.findEvents(ContentAccess.All, EVENTS_CHECKED, acquisitionId = acquisition.id).events
        if (events.any { it.kind == AcquisitionEventKind.KEPT && it.reasonDetail == name }) return
        val event = acquisition.toEvent(AcquisitionEventKind.KEPT, clock.now(), mediaLinkDao.findTitles(old))
        dao.addEvent(event.copy(quality = releaseDao.find(old.id)?.release?.let(::findQuality), reasonDetail = name))
    }

    companion object {
        /** Next to the [target], so that it only has to be renamed. */
        internal fun createTemporaryPath(target: Path): Path = target.resolveSibling(createTemporaryName())
    }
}
