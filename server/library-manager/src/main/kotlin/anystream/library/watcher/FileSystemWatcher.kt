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
package anystream.library.watcher

import anystream.commands.LibraryCommand
import anystream.db.LibraryDao
import anystream.db.tables.references.SETTING
import anystream.di.ServerScope
import anystream.disc.discType
import anystream.library.LibraryCoordinator
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.util.ignoreFailure
import anystream.util.isHiddenFromLibrary
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystem
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.readAttributes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Filesystem watcher that translates `WatchService` events into debounced
 * [LibraryCommand.RescanDirectory] commands submitted through the
 * [LibraryCoordinator].
 *
 * Plan §2.4 coalesce policy. Bursts of filesystem events on the same
 * subtree are collapsed into a single `RescanDirectory` per *closest tracked
 * ancestor* once a quiet window of `watcher.debounce_ms` (default 2000ms)
 * has elapsed. This collapses:
 *
 *  * single file create → one command for the parent.
 *  * N rapid file creates inside the debounce window → one command, not N.
 *  * file create in a freshly-discovered subdirectory → command for the
 *    subdirectory (auto-registered with the WatchService so future events
 *    inside it are observed).
 *
 * Master switch. If the `libraries.watch_filesystem` setting is `false`,
 * [start] is a no-op. The watcher does *not* re-read this on the fly;
 * restart the watcher to pick up a change.
 *
 * Auto-registration. Whenever a directory create event is seen, the new
 * directory tree is walked and each subdirectory is registered with the
 * watch service so child events fire normally. Deletion of the watched root
 * unregisters the key and emits a final `RescanDirectory` for downstream
 * pruning.
 *
 * Test seam. Wiring into a `WorkerSupervisor` happens in a later step; for
 * now bootstrap code calls [start] explicitly and tests can call
 * [watchTree] directly to drive a single root.
 */
@SingleIn(ServerScope::class)
@Inject
class FileSystemWatcher(
    private val fs: FileSystem,
    private val coordinator: LibraryCoordinator,
    private val libraryDao: LibraryDao,
    private val db: DSLContext,
    private val scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val rootWatches = ConcurrentHashMap<DirectoryId, RootWatch>()
    private val ignoredUntil = ConcurrentHashMap<Path, TimeMark>()

    /** How many hold each file. */
    private val held = ConcurrentHashMap<Path, Int>()

    /** @param fileKey Identifies the directory that is watched, null if the file system has no such key. */
    private class RootWatch(
        val job: Job,
        val fileKey: Any?,
    )

    /** Null while the watcher isn't running. */
    @Volatile
    private var debounceMs: Long? = null

    /**
     * Read the watch master switch and, if enabled, spawn a watcher job per
     * library root directory. Repeated calls without [stop] in between are
     * additive: already-watched roots are not re-spawned.
     */
    suspend fun start() {
        if (!readWatchEnabled()) {
            logger.info("FileSystemWatcher disabled via libraries.watch_filesystem=false")
            return
        }
        // Set before the roots are read, so that one added meanwhile is watched by its scan.
        debounceMs = readDebounceMs()
        libraryDao.fetchLibraryRootDirectories().forEach(::watch)
    }

    /** Watch the library root [directory], unless it is watched already or the watcher isn't running. */
    fun watch(directory: Directory) {
        val debounceMs = debounceMs ?: return
        val rootPath = runCatching { fs.getPath(directory.filePath) }.getOrNull() ?: return
        if (!rootPath.exists() || !rootPath.isDirectory()) {
            logger.warn("Skipping non-existent watch root '{}'", directory.filePath)
            return
        }
        rootWatches.compute(directory.id) { _, watch ->
            // A drive that is mounted later hides the watched directory without an event.
            val fileKey = runCatching { rootPath.readAttributes<BasicFileAttributes>().fileKey() }.getOrNull()
            if (watch != null && watch.job.isActive && watch.fileKey == fileKey) return@compute watch
            watch?.job?.cancel()
            RootWatch(watchTreeInternal(directory, rootPath, scope, debounceMs), fileKey)
        }
    }

    /** Stop watching the library root [directoryId]. */
    suspend fun unwatch(directoryId: DirectoryId) {
        rootWatches.remove(directoryId)?.job?.let { stop(listOf(it)) }
    }

    /** Cancel all running watcher jobs. */
    suspend fun stop() {
        debounceMs = null
        stop(rootWatches.values.map { it.job })
        rootWatches.clear()
    }

    /** Not every call of a disk that is gone comes back. */
    private suspend fun stop(jobs: List<Job>) {
        jobs.forEach { it.cancel() }
        if (withTimeoutOrNull(STOP_TIME) { jobs.joinAll() } == null) logger.warn("Folders are still watched, as their disk doesn't answer")
    }

    /**
     * Watch a single tree rooted at [root]. Exposed for tests so they can
     * drive a single watcher without seeding a full library / directory row.
     *
     * The returned [Job] runs the watch loop until cancelled or the root
     * disappears.
     */
    internal fun watchTree(
        root: Path,
        scope: CoroutineScope,
        debounceMs: Long,
    ): Job = watchTreeInternal(directory = null, root = root, scope = scope, debounceMs = debounceMs)

    private fun watchTreeInternal(
        directory: Directory?,
        root: Path,
        scope: CoroutineScope,
        debounceMs: Long,
    ): Job {
        val events = Channel<Path>(Channel.UNLIMITED)
        return scope.launch(Dispatchers.Default) {
            val pollerJob = launch(Dispatchers.IO) { runWatcher(root, events) }
            try {
                runDebouncer(root, directory, events, debounceMs)
            } finally {
                pollerJob.cancel()
            }
        }
    }

    /** The server is about to write the [file] itself, which is nothing to scan for. */
    fun ignore(file: Path) {
        ignoredUntil[file] = TimeSource.Monotonic.markNow() + IGNORE_TIME
    }

    /** Changes of the [file] are ignored until this is closed, and for a moment longer because events can be late. */
    fun hold(file: Path): AutoCloseable {
        held.merge(file, 1, Int::plus)
        val isClosed = AtomicBoolean()
        return AutoCloseable {
            if (isClosed.compareAndSet(false, true)) {
                ignore(file)
                held.computeIfPresent(file) { _, count -> (count - 1).takeIf { it > 0 } }
            }
        }
    }

    internal fun isHeld(file: Path): Boolean = held.containsKey(file)

    internal fun isIgnored(file: Path): Boolean {
        if (isHeld(file)) return true
        ignoredUntil.values.removeIf { it.hasPassedNow() }
        return ignoredUntil.containsKey(file)
    }

    private suspend fun runWatcher(
        root: Path,
        events: Channel<Path>,
    ) {
        val watchService: WatchService = try {
            withContext(Dispatchers.IO) { root.fileSystem.newWatchService() }
        } catch (t: Throwable) {
            logger.warn("Filesystem does not support WatchService for {}: {}", root, t.toString())
            events.close()
            return
        }
        val keyToDir = HashMap<WatchKey, Path>()
        try {
            registerRecursively(root, watchService, keyToDir)
            while (coroutineIsActive()) {
                val key = withContext(Dispatchers.IO) {
                    try {
                        watchService.poll(200, TimeUnit.MILLISECONDS)
                    } catch (_: ClosedWatchServiceException) {
                        null
                    } catch (_: InterruptedException) {
                        null
                    }
                } ?: continue
                val dir = keyToDir[key] ?: run {
                    key.reset()
                    continue
                }
                val pollEvents = key.pollEvents()
                for (event in pollEvents) {
                    val kind = event.kind()
                    if (kind == StandardWatchEventKinds.OVERFLOW) {
                        // Best-effort: emit the dir itself so downstream rescans cover it.
                        events.trySend(dir)
                        continue
                    }
                    val ctx = event.context() as? Path ?: continue
                    val child = dir.resolve(ctx)
                    if (isHiddenFromLibrary(child.name) || isIgnored(child)) continue
                    events.trySend(child)
                    if (kind == StandardWatchEventKinds.ENTRY_CREATE && runCatching { child.isDirectory() }.getOrDefault(false)) {
                        // Auto-register the new subtree so child events fire.
                        runCatching { registerRecursively(child, watchService, keyToDir) }
                            .onFailure { logger.warn("Failed to watch {}", child, it) }
                    }
                }
                val valid = key.reset()
                if (!valid) {
                    keyToDir.remove(key)
                    if (dir == root) {
                        // The watched root disappeared. Fire a final event so the
                        // rescan reports the path as unavailable, then exit.
                        events.trySend(root)
                        break
                    }
                }
            }
        } finally {
            // Java can block forever in it when a folder disappears, which nobody should wait for.
            thread(isDaemon = true, name = "close-watcher") { ignoreFailure { watchService.close() } }
            events.close()
        }
    }

    private suspend fun coroutineIsActive(): Boolean {
        return kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive ?: true
    }

    /** Folders that can't be read or watched are left out, the others are still watched. */
    internal fun registerRecursively(
        start: Path,
        watchService: WatchService,
        keyToDir: MutableMap<WatchKey, Path>,
    ) {
        if (!start.exists() || !start.isDirectory()) return
        // The library folder itself can be a link, which the walk wouldn't follow.
        val walked = if (keyToDir.isEmpty()) runCatching { start.toRealPath() }.getOrDefault(start) else start
        var skipped = 0
        var firstError: IOException? = null

        fun skip(error: IOException) {
            skipped++
            if (firstError == null) firstError = error
        }

        fun register(folder: Path) {
            try {
                val key = folder.register(
                    watchService,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_DELETE,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                )
                keyToDir[key] = start.resolve(walked.relativize(folder))
            } catch (e: IOException) {
                skip(e)
            }
        }
        Files.walkFileTree(
            walked,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (dir != walked && isHiddenFromLibrary(dir.name)) return FileVisitResult.SKIP_SUBTREE
                    register(dir)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isSymbolicLink && !isHiddenFromLibrary(file.name) && file.isDirectory()) register(file)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ): FileVisitResult {
                    skip(exc)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(
                    dir: Path,
                    exc: IOException?,
                ): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        if (skipped > 0) logger.warn("{} folder(s) in '{}' can't be watched: {}", skipped, start, firstError.toString())
    }

    /**
     * Drive the debounce/coalesce loop directly with [events]. Exposed for
     * tests so they can drive the watcher without the OS-level
     * `WatchService` (which on macOS uses a 10-second polling interval, too
     * slow for tight unit tests).
     */
    internal suspend fun debounceForTest(
        root: Path,
        directory: Directory?,
        events: Channel<Path>,
        debounceMs: Long,
    ) = runDebouncer(root, directory, events, debounceMs)

    /**
     * Coalesce inbound paths into per-affected-directory rescan commands once
     * the debounce window has elapsed without a new event.
     */
    @OptIn(DelicateCoroutinesApi::class)
    private suspend fun runDebouncer(
        root: Path,
        directory: Directory?,
        events: Channel<Path>,
        debounceMs: Long,
    ) {
        val pending = LinkedHashSet<Path>()
        var lastEventAt = TimeSource.Monotonic.markNow()

        fun add(path: Path) {
            val isHidden = generateSequence(path) { it.parent }.takeWhile { it != root }.any { isHiddenFromLibrary(it.name) }
            if (!isHidden) pending.add(affectedDirectory(path, root))
        }

        while (true) {
            if (pending.isEmpty()) {
                // Block until something arrives or the channel closes.
                val first = events.receiveCatching().getOrNull() ?: break
                add(first)
                lastEventAt = TimeSource.Monotonic.markNow()
            }

            val remaining = debounceMs - lastEventAt.elapsedNow().inWholeMilliseconds
            if (remaining <= 0) {
                emitRescans(pending, directory)
                pending.clear()
                continue
            }

            // Drain anything available, otherwise wait remaining ms.
            val drained = events.tryReceive().getOrNull()
            if (drained != null) {
                add(drained)
                lastEventAt = TimeSource.Monotonic.markNow()
            } else {
                delay(minOf(remaining, 50L))
            }

            if (events.isClosedForReceive && pending.isNotEmpty()) {
                // Drain remaining and emit before exit.
                while (true) {
                    val more = events.tryReceive().getOrNull() ?: break
                    add(more)
                }
                emitRescans(pending, directory)
                pending.clear()
                break
            }
        }
    }

    /**
     * Closest tracked ancestor of [path]. With recursive auto-registration we
     * track every directory under the root, so this is the parent directory
     * of the changed entry (or the root itself if the entry is the root).
     */
    private fun affectedDirectory(
        path: Path,
        root: Path,
    ): Path {
        // A disc is one file for the library, whatever changes in it.
        val disc = generateSequence(path) { it.parent }.takeWhile { it != root }.lastOrNull { it.discType != null }
        val candidate = if (disc == null && Files.isDirectory(path)) path else ((disc ?: path).parent ?: root)
        return if (candidate.startsWith(root)) candidate else root
    }

    private suspend fun emitRescans(
        paths: Collection<Path>,
        directory: Directory?,
    ) {
        // Per affected directory, resolve the DirectoryId and submit one command.
        paths.distinct().forEach { affected ->
            val directoryId = resolveDirectoryId(affected, directory)
            if (directoryId != null) {
                runCatching {
                    coordinator.submit(
                        LibraryCommand.RescanDirectory(directoryId),
                        cause = anystream.models.RunCause.WATCHER,
                    )
                }.onFailure { t ->
                    logger.debug("RescanDirectory submit failed for {}: {}", affected, t.toString())
                }
            } else {
                logger.debug("No tracked Directory row for {}", affected)
            }
        }
    }

    private suspend fun resolveDirectoryId(
        affected: Path,
        root: Directory?,
    ): DirectoryId? {
        val absolute = runCatching { affected.toAbsolutePath().toString() }.getOrNull()
        if (absolute != null) {
            val match = runCatching { libraryDao.fetchDirectoryByPath(absolute) }.getOrNull()
            if (match != null) return match.id
        }
        // Fall back to the root we were spawned for.
        return root?.id
    }

    private suspend fun readWatchEnabled(): Boolean =
        readSetting("libraries.watch_filesystem")
            ?.equals("true", ignoreCase = true)
            ?: true

    private suspend fun readDebounceMs(): Long =
        readSetting("watcher.debounce_ms")
            ?.toLongOrNull()
            ?: 2_000L

    private suspend fun readSetting(key: String): String? =
        try {
            db
                .select(SETTING.VALUE)
                .from(SETTING)
                .where(SETTING.KEY.eq(key))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1()
                ?.trim()
                ?.trim('"')
        } catch (t: Throwable) {
            logger.debug("Could not read setting {}: {}", key, t.toString())
            null
        }

    private companion object {
        /** Long enough for file systems that are polled for changes. */
        val IGNORE_TIME = 30.seconds

        /** For all folders together. */
        val STOP_TIME = 5.seconds
    }
}
