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
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.jooq.DSLContext
import java.nio.file.FileSystem
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.deleteRecursively
import kotlin.time.Duration

/**
 * Tests for [FileSystemWatcher].
 *
 * **jimfs vs real FS choice.** Jimfs does not support `WatchService`, but
 * macOS's default `WatchService` is `PollingWatchService` with a 10-second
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
            @OptIn(kotlin.io.path.ExperimentalPathApi::class)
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
        ): FileSystemWatcher {
            val cmdCoord = CommandCoordinator(jobDao, NoOpPolicyResolver(), stubJobScopeResolver())
            val coordinator = LibraryCoordinator(cmdCoord, io.mockk.mockk())
            return FileSystemWatcher(realFs, coordinator, libraryDao, db, scope)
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
