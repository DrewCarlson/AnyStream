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

import anystream.db.LibraryDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.SETTING
import anystream.library.CommandCoordinator
import anystream.library.InMemoryJobDao
import anystream.library.LibraryCoordinator
import anystream.library.NoOpPolicyResolver
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.stubJobScopeResolver
import anystream.models.DirectoryId
import anystream.models.MediaKind
import anystream.util.RECYCLE_BIN
import anystream.util.createTemporaryName
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import com.google.common.jimfs.WatchServiceConfiguration
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeout
import org.jooq.DSLContext
import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.absolutePathString
import kotlin.io.path.deleteRecursively
import kotlin.time.Duration

/**
 * Tests for [FileSystemWatcher].
 *
 * **jimfs vs real FS choice.** macOS's default `WatchService` is `PollingWatchService` with a 10-second
 * poll interval, too slow for sub-10s tests. To get deterministic timing we
 * drive the debounce/coalesce loop directly via the watcher's
 * `debounceForTest` seam, feeding paths through a `Channel<Path>`. This
 * exercises the same coalesce contract the production loop runs (one
 * command per affected directory after the debounce window elapses) without
 * depending on the OS WatchService implementation.
 *
 * Captured commands are inspected on a [InMemoryJobDao] sitting behind a
 * real [CommandCoordinator] (with [NoOpPolicyResolver]). Every accepted
 * command lands as a `NewJobRow` we can read back from `enqueued`.
 */
class FileSystemWatcherTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val realFs: FileSystem = FileSystems.getDefault()
        val tempRoots = mutableListOf<Path>()

        afterTest {
            tempRoots.forEach { runCatching { it.deleteRecursively() } }
            tempRoots.clear()
        }

        fun makeTempRoot(): Path = Files.createTempDirectory("fsw-test-").also { tempRoots.add(it) }

        fun rescansFrom(jobDao: InMemoryJobDao): List<DirectoryId> =
            jobDao.enqueued
                .map { it.second }
                .filter { it.targetKind == TargetKind.DIRECTORY }
                .map { row: NewJobRow -> DirectoryId(row.targetId) }

        suspend fun seedRootDirectory(root: Path): DirectoryId {
            libraryDao.insertDefaultLibraries()
            val movieLib = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val dir = libraryDao.insertDirectory(null, movieLib.id, root.absolutePathString())
            return dir.id
        }

        fun setSetting(
            key: String,
            value: String,
        ) {
            db
                .update(SETTING)
                .set(SETTING.VALUE, value)
                .where(SETTING.KEY.eq(key))
                .execute()
        }

        fun makeWatcher(
            jobDao: InMemoryJobDao,
            scope: CoroutineScope,
            fs: FileSystem = realFs,
        ): FileSystemWatcher {
            val cmdCoord = CommandCoordinator(jobDao, NoOpPolicyResolver(), stubJobScopeResolver())
            val coordinator = LibraryCoordinator(cmdCoord, io.mockk.mockk())
            return FileSystemWatcher(fs, coordinator, libraryDao, db, scope)
        }

        test("single file create yields one RescanDirectory for parent")
            .config(timeout = Duration.parse("10s")) {
                val root = makeTempRoot()
                val directoryId = seedRootDirectory(root)
                val jobDao = InMemoryJobDao()
                val events = Channel<Path>(Channel.UNLIMITED)

                coroutineScope {
                    val watcher = makeWatcher(jobDao, this)
                    val debouncer = async { watcher.debounceForTest(root, null, events, debounceMs = 200L) }
                    events.send(root.resolve("only.mkv"))
                    withTimeout(3_000) {
                        while (rescansFrom(jobDao).isEmpty()) delay(20)
                    }
                    events.close()
                    withTimeout(2_000) { debouncer.await() }
                    val rescans = rescansFrom(jobDao)
                    rescans.shouldHaveSize(1)
                    rescans.single() shouldBe directoryId
                }
            }

        test("a disk that never answers doesn't stop the server from stopping")
            .config(timeout = Duration.parse("20s")) {
                val released = CountDownLatch(1)
                val isClosing = AtomicBoolean()
                val service = object : WatchService {
                    override fun close() {
                        isClosing.set(true)
                        released.await()
                    }

                    override fun poll(): WatchKey? = null

                    override fun poll(
                        timeout: Long,
                        unit: TimeUnit,
                    ): WatchKey? = null.also { Thread.sleep(20) }

                    override fun take(): WatchKey = error("Not used")
                }
                val system = mockk<FileSystem>(relaxed = true) { every { newWatchService() } returns service }
                val folder = mockk<Path>(relaxed = true) { every { fileSystem } returns system }
                val scope = CoroutineScope(Dispatchers.Default)
                try {
                    val watcher = makeWatcher(InMemoryJobDao(), scope)
                    val job = watcher.watchTree(folder, scope, debounceMs = 50)
                    delay(300)
                    withTimeout(3_000) { job.cancelAndJoin() }
                    while (!isClosing.get()) delay(20)
                } finally {
                    released.countDown()
                    scope.cancel()
                }
            }

        test("five rapid creates inside the debounce window coalesce to one command")
            .config(timeout = Duration.parse("10s")) {
                val root = makeTempRoot()
                val directoryId = seedRootDirectory(root)
                val jobDao = InMemoryJobDao()
                val events = Channel<Path>(Channel.UNLIMITED)

                coroutineScope {
                    val watcher = makeWatcher(jobDao, this)
                    val debouncer = async { watcher.debounceForTest(root, null, events, debounceMs = 300L) }
                    repeat(5) { idx ->
                        events.send(root.resolve("file-$idx.mkv"))
                        delay(20)
                    }
                    withTimeout(3_000) {
                        while (rescansFrom(jobDao).isEmpty()) delay(20)
                        delay(200) // confirm no trailing extras
                    }
                    events.close()
                    withTimeout(2_000) { debouncer.await() }
                    val rescans = rescansFrom(jobDao)
                    rescans.shouldHaveSize(1)
                    rescans.single() shouldBe directoryId
                }
            }

        test("temporary files of the server are nothing to scan for")
            .config(timeout = Duration.parse("10s")) {
                val root = makeTempRoot()
                seedRootDirectory(root)
                val jobDao = InMemoryJobDao()
                val events = Channel<Path>(Channel.UNLIMITED)

                coroutineScope {
                    val watcher = makeWatcher(jobDao, this)
                    val debouncer = async { watcher.debounceForTest(root, null, events, debounceMs = 100L) }
                    repeat(3) { events.send(root.resolve(createTemporaryName())) }
                    delay(400)
                    rescansFrom(jobDao).shouldHaveSize(0)

                    // Others are still seen.
                    events.send(root.resolve(createTemporaryName()))
                    events.send(root.resolve("movie.mkv"))
                    withTimeout(3_000) {
                        while (rescansFrom(jobDao).isEmpty()) delay(20)
                    }
                    events.close()
                    withTimeout(2_000) { debouncer.await() }
                    rescansFrom(jobDao).shouldHaveSize(1)
                }
            }

        test("a file is held until everybody has closed it")
            .config(timeout = Duration.parse("10s")) {
                coroutineScope {
                    val watcher = makeWatcher(InMemoryJobDao(), this)
                    val file = realFs.getPath("/movies/movie.mkv")
                    val first = watcher.hold(file)
                    val second = watcher.hold(file)
                    first.close()
                    first.close()
                    watcher.isHeld(file) shouldBe true
                    second.close()
                    watcher.isHeld(file) shouldBe false
                    // Its events can be late.
                    watcher.isIgnored(file) shouldBe true
                    watcher.isIgnored(realFs.getPath("/movies/other.mkv")) shouldBe false
                }
            }

        test("nothing in a recycle bin is scanned")
            .config(timeout = Duration.parse("10s")) {
                val root = makeTempRoot()
                seedRootDirectory(root)
                val jobDao = InMemoryJobDao()
                val events = Channel<Path>(Channel.UNLIMITED)

                coroutineScope {
                    val watcher = makeWatcher(jobDao, this)
                    val debouncer = async { watcher.debounceForTest(root, null, events, debounceMs = 100L) }
                    events.send(root.resolve(RECYCLE_BIN))
                    events.send(root.resolve(RECYCLE_BIN).resolve("a.mkv"))
                    events.send(root.resolve("Movie").resolve(RECYCLE_BIN).resolve("VIDEO_TS/VTS_01_1.VOB"))
                    delay(400)
                    events.close()
                    withTimeout(2_000) { debouncer.await() }
                    rescansFrom(jobDao).shouldHaveSize(0)
                }
            }

        test("recycle bins aren't watched") {
            val root = makeTempRoot()
            Files.createDirectories(root.resolve(RECYCLE_BIN).resolve("disc"))
            Files.createDirectories(root.resolve("Movie").resolve(RECYCLE_BIN))
            coroutineScope {
                realFs.newWatchService().use { service ->
                    val folders = mutableMapOf<WatchKey, Path>()
                    makeWatcher(InMemoryJobDao(), this).registerRecursively(root, service, folders)
                    folders.values.toSet() shouldBe setOf(root, root.resolve("Movie"))
                }
            }
        }

        test("event in untracked subdirectory falls back to closest tracked ancestor (root)")
            .config(timeout = Duration.parse("10s")) {
                val root = makeTempRoot()
                val rootDirectoryId = seedRootDirectory(root)
                val rootDirectoryRow = libraryDao.fetchDirectory(rootDirectoryId)!!
                val jobDao = InMemoryJobDao()
                val events = Channel<Path>(Channel.UNLIMITED)

                val sub = root.resolve("Inception (2010)")
                Files.createDirectory(sub)

                coroutineScope {
                    val watcher = makeWatcher(jobDao, this)
                    val debouncer = async {
                        watcher.debounceForTest(root, rootDirectoryRow, events, debounceMs = 200L)
                    }
                    events.send(sub.resolve("Inception.mkv"))
                    withTimeout(3_000) {
                        while (rescansFrom(jobDao).isEmpty()) delay(20)
                    }
                    events.close()
                    withTimeout(2_000) { debouncer.await() }
                    val rescans = rescansFrom(jobDao)
                    rescans.isNotEmpty() shouldBe true
                    rescans.all { it == rootDirectoryId } shouldBe true
                }
            }

        test("a change in a disc scans the folder it is in")
            .config(timeout = Duration.parse("10s")) {
                val root = makeTempRoot()
                val rootId = seedRootDirectory(root)
                val rootDirectory = libraryDao.fetchDirectory(rootId)!!
                val movie = Files.createDirectory(root.resolve("Dune"))
                val stream = Files.createDirectories(movie.resolve("BDMV/STREAM"))
                val movieId = libraryDao.insertDirectory(rootId, rootDirectory.libraryId, movie.absolutePathString()).id
                val jobDao = InMemoryJobDao()
                val events = Channel<Path>(Channel.UNLIMITED)

                coroutineScope {
                    val watcher = makeWatcher(jobDao, this)
                    val debouncer = async { watcher.debounceForTest(root, rootDirectory, events, debounceMs = 200L) }
                    events.send(stream)
                    events.send(stream.resolve("00001.m2ts"))
                    withTimeout(3_000) {
                        while (rescansFrom(jobDao).isEmpty()) delay(20)
                    }
                    events.close()
                    withTimeout(2_000) { debouncer.await() }
                    rescansFrom(jobDao).distinct() shouldBe listOf(movieId)
                }
            }

        /** Jimfs polls more often than the WatchService of macOS. */
        suspend fun withPollingWatcher(block: suspend (FileSystem, FileSystemWatcher, InMemoryJobDao) -> Unit) {
            val config = Configuration
                .unix()
                .toBuilder()
                .setWatchServiceConfiguration(WatchServiceConfiguration.polling(20, TimeUnit.MILLISECONDS))
                .build()
            setSetting("watcher.debounce_ms", "50")
            Jimfs.newFileSystem(config).use { fs ->
                coroutineScope {
                    val jobDao = InMemoryJobDao()
                    val watcher = makeWatcher(jobDao, this, fs)
                    block(fs, watcher, jobDao)
                    watcher.stop()
                }
            }
        }

        test("a root that is added while the watcher runs is watched until it is removed")
            .config(timeout = Duration.parse("10s")) {
                withPollingWatcher { fs, watcher, jobDao ->
                    watcher.start()
                    val root = Files.createDirectory(fs.getPath("/movies"))
                    val directory = libraryDao.fetchDirectory(seedRootDirectory(root))!!

                    watcher.watch(directory)
                    // The first poll only takes a snapshot.
                    delay(300)
                    Files.createFile(root.resolve("a.mkv"))
                    withTimeout(3_000) {
                        while (rescansFrom(jobDao).isEmpty()) delay(20)
                    }
                    rescansFrom(jobDao).distinct() shouldBe listOf(directory.id)

                    watcher.unwatch(directory.id)
                    val before = rescansFrom(jobDao).size
                    Files.createFile(root.resolve("b.mkv"))
                    delay(400)
                    rescansFrom(jobDao).shouldHaveSize(before)
                }
            }

        test("a root that was unavailable at the start is watched later")
            .config(timeout = Duration.parse("10s")) {
                withPollingWatcher { fs, watcher, jobDao ->
                    val root = fs.getPath("/movies")
                    val directory = libraryDao.fetchDirectory(seedRootDirectory(root))!!
                    watcher.start()

                    Files.createDirectory(root)
                    watcher.watch(directory)
                    delay(300)
                    Files.createFile(root.resolve("a.mkv"))
                    withTimeout(3_000) {
                        while (rescansFrom(jobDao).isEmpty()) delay(20)
                    }
                }
            }

        test("a root is watched again when another directory took its place")
            .config(timeout = Duration.parse("10s")) {
                // Like a mounted drive: the old watcher doesn't notice it, here because it hardly ever polls.
                val config = Configuration
                    .unix()
                    .toBuilder()
                    .setWatchServiceConfiguration(WatchServiceConfiguration.polling(1, TimeUnit.HOURS))
                    .build()
                Jimfs.newFileSystem(config).use { fs ->
                    coroutineScope {
                        val watcher = makeWatcher(InMemoryJobDao(), this, fs)
                        val root = Files.createDirectory(fs.getPath("/movies"))
                        val directory = libraryDao.fetchDirectory(seedRootDirectory(root))!!
                        val watches = coroutineContext.job.children
                        watcher.start()
                        val first = watches.single()

                        watcher.watch(directory)
                        watches.single() shouldBe first

                        Files.move(root, fs.getPath("/old"))
                        Files.createDirectory(root)
                        watcher.watch(directory)
                        first.join()
                        watches.single().isActive shouldBe true
                        watcher.stop()
                    }
                }
            }

        test("a folder that can't be read doesn't keep the others from being watched")
            .config(timeout = Duration.parse("10s")) {
                val root = makeTempRoot()
                val folders = listOf("a", "locked", "z").map { Files.createDirectory(root.resolve(it)) }
                val locked = folders[1]
                Files.setPosixFilePermissions(locked, emptySet())
                val watched = mutableMapOf<WatchKey, Path>()
                try {
                    coroutineScope {
                        realFs.newWatchService().use { service ->
                            makeWatcher(InMemoryJobDao(), this).registerRecursively(root, service, watched)
                        }
                    }
                } finally {
                    Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"))
                }
                watched.values shouldContainAll listOf(root, folders.first(), folders.last())
            }

        test("the folders below a root that is a symbolic link are watched")
            .config(timeout = Duration.parse("10s")) {
                val root = makeTempRoot()
                val target = Files.createDirectory(root.resolve("target"))
                Files.createDirectory(target.resolve("Movie"))
                val link = Files.createSymbolicLink(root.resolve("link"), target)
                val watched = mutableMapOf<WatchKey, Path>()
                coroutineScope {
                    realFs.newWatchService().use { service ->
                        makeWatcher(InMemoryJobDao(), this).registerRecursively(link, service, watched)
                    }
                }
                watched.values.toSet() shouldBe setOf(link, link.resolve("Movie"))
            }

        test("a root isn't watched when watching is turned off")
            .config(timeout = Duration.parse("10s")) {
                setSetting("libraries.watch_filesystem", "false")
                withPollingWatcher { fs, watcher, jobDao ->
                    watcher.start()
                    val root = Files.createDirectory(fs.getPath("/movies"))
                    watcher.watch(libraryDao.fetchDirectory(seedRootDirectory(root))!!)
                    delay(200)
                    Files.createFile(root.resolve("a.mkv"))
                    delay(400)
                    rescansFrom(jobDao).shouldHaveSize(0)
                }
            }

        test("changed settings apply while the watcher runs")
            .config(timeout = Duration.parse("10s")) {
                withPollingWatcher { fs, watcher, jobDao ->
                    val root = Files.createDirectory(fs.getPath("/movies"))
                    seedRootDirectory(root)

                    suspend fun isNoticed(name: String): Boolean {
                        val before = rescansFrom(jobDao).size
                        // The first poll only takes a snapshot.
                        delay(200)
                        Files.createFile(root.resolve(name))
                        delay(500)
                        return rescansFrom(jobDao).size > before
                    }
                    watcher.start()
                    isNoticed("a.mkv") shouldBe true

                    setSetting("libraries.watch_filesystem", "false")
                    watcher.applySettings()
                    isNoticed("b.mkv") shouldBe false

                    setSetting("libraries.watch_filesystem", "true")
                    watcher.applySettings()
                    isNoticed("c.mkv") shouldBe true

                    setSetting("watcher.debounce_ms", "60000")
                    watcher.applySettings()
                    isNoticed("d.mkv") shouldBe false
                }
            }

        test("master switch off makes start a no-op")
            .config(timeout = Duration.parse("10s")) {
                val root = makeTempRoot()
                seedRootDirectory(root)
                setSetting("libraries.watch_filesystem", "false")
                val jobDao = InMemoryJobDao()

                coroutineScope {
                    val watcher = makeWatcher(jobDao, this)
                    withTimeout(2_000) { watcher.start() }
                    delay(300)
                    rescansFrom(jobDao).shouldHaveSize(0)
                    watcher.stop()
                }
            }
    })
