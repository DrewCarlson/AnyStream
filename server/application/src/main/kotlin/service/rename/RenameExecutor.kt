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
package anystream.service.rename

import anystream.acquisition.importing.TitleLocks
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.PathUpdate
import anystream.db.RenameDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.json
import anystream.library.watcher.FileSystemWatcher
import anystream.media.scanner.MediaFileScanner
import anystream.models.Descriptor
import anystream.models.LibraryRename
import anystream.models.Permission
import anystream.models.UserId
import anystream.service.stream.StreamService
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds

@SingleIn(ServerScope::class)
@Inject
class RenameExecutor(
    private val scanner: MediaFileScanner,
    private val streams: StreamService,
    private val watcher: FileSystemWatcher,
    private val locks: TitleLocks,
    private val dao: RenameDao,
    private val libraries: LibraryDao,
    private val media: MediaLinkDao,
    private val users: UserDao,
    private val fs: FileSystem,
    private val disk: ExclusiveMove,
) {
    internal val supported: Boolean get() = disk.supported
    private val logger = LoggerFactory.getLogger(RenameExecutor::class.java)

    /** Before the importer, watcher or workers can observe a partially moved tree. */
    suspend fun recover() {
        for (row in dao.pending()) {
            val manifest = json.decodeFromString<Manifest>(row.manifest)
            try {
                restore(row.token, manifest)
            } catch (failure: Exception) {
                quarantine(manifest)
                logger.error("Check the original and new paths of library rename {}", row.token, failure)
            }
        }
    }

    private fun quarantine(group: Manifest) {
        val root = fs.getPath(group.root.filePath)
        scanner.protectRename(root)
        logger.error("Rename recovery requires attention under {}. No files will be overwritten.", root)
    }

    internal suspend fun apply(
        row: LibraryRename,
        group: Manifest,
    ) {
        val owner = UserId(row.owner)
        ensureRename(
            users.fetchUser(owner)?.let { it.disabled != true } == true &&
                Permission.check(Permission.ManageCollection, users.fetchCurrentPermissions(owner)),
            "Library access has changed.",
        )
        val action: suspend () -> Boolean = {
            scanner.fileUse.tryExclusive {
                streams.fileUse.tryExclusive {
                    execute(row, group)
                    true
                } ?: false
            } ?: false
        }
        val success = if (group.title == null) action() else locks.withLockWithin(group.title, 250.milliseconds, action)
        ensureRename(success == true, BUSY)
    }

    private suspend fun execute(
        row: LibraryRename,
        group: Manifest,
    ) {
        ensureRename(supported, UNSUPPORTED)
        val root = fs.getPath(group.root.filePath)
        ensureRename(root.identity() == group.rootKey && !scanner.renameProtected(root), CHANGED)
        val current = libraries.fetchDirectory(group.root.id)
        ensureRename(
            current != null && current.parentId == null && current.libraryId == group.root.libraryId &&
                current.filePath == group.root.filePath,
            CHANGED,
        )
        val paths = group.entries.flatMap { listOf(root.resolve(it.from), root.resolve(it.to)) }
        val ids = group.entries.mapNotNull { it.link?.id }
        ensureRename(streams.findPlayedFiles().intersect(ids.toSet()).isEmpty(), BUSY)
        ensureRename(!dao.isBusy(group.root.libraryId, paths.map { it.toString() }, ids), BUSY)
        val stored = ids.chunked(500).flatMap { media.findByIds(it) }.associateBy { it.id }
        val nested = libraries.fetchLibraryRootDirectories().map { fs.getPath(it.filePath) }.filter { it != root && it.startsWith(root) }
        ensureRename(paths.none { path -> nested.any { it.startsWith(path) || path.startsWith(it) } }, CHANGED)
        val updates = group.entries.map { entry ->
            val source = root.resolve(entry.from)
            source.checkParent(root)
            ensureRename(source.identity() == entry.identity, CHANGED)
            val link = entry.link
            if (link != null) {
                val actual = stored[link.id]
                ensureRename(
                    actual?.filePath == source.toString() && actual.updatedAt == link.updatedAt &&
                        actual.metadataId == link.metadataId && actual.missingSince == null,
                    CHANGED,
                )
            }
            PathUpdate(source.toString(), root.resolve(entry.to).toString(), entry.directory, link, entry.original)
        }
        group.verifyTree(root, after = false)
        val created = group.create.map(root::resolve)
        val held = (paths + created + group.moves.flatMap { listOf(root.resolve(it.from), root.resolve(it.to)) })
            .distinct()
            .map(watcher::hold)
        try {
            withContext(NonCancellable) {
                dao.begin(row)
                try {
                    for (folder in created) {
                        folder.checkParent(root)
                        Files.createDirectory(folder)
                    }
                    for (move in group.moves) {
                        disk.rename(root, root.resolve(move.from), root.resolve(move.to), move.identity)
                    }
                    group.verifyTree(root, after = true)
                    dao.commit(
                        row.token,
                        group.root.libraryId,
                        root,
                        group.root.id,
                        group.title,
                        created,
                        updates.sortedBy { it.directoryId == null },
                    )
                } catch (failure: Exception) {
                    try {
                        if (dao.pending(row.token)) restore(row.token, group)
                    } catch (recovery: Exception) {
                        quarantine(group)
                        failure.addSuppressed(recovery)
                        logger.error("Could not recover library rename {}", row.token, failure)
                        throw RenameProblem("Recovery needs attention. Check the old and new paths before retrying.")
                    }
                    throw failure
                }
            }
        } finally {
            held.forEach { it.close() }
            if (created.isNotEmpty() || group.entries.any { it.directory != null }) {
                watcher.unwatch(group.root.id)
                watcher.watch(group.root)
            }
        }
    }

    /** A failed attempt may have stopped anywhere, even after moving a file but before returning to the caller. */
    private suspend fun restore(
        token: String,
        group: Manifest,
    ) {
        val root = fs.getPath(group.root.filePath)
        ensureRename(root.identity() == group.rootKey, CHANGED)
        for (step in group.moves.asReversed()) {
            val old = root.resolve(step.from)
            val new = root.resolve(step.to)
            if (!new.existsExactly()) continue
            if (old.existsExactly()) {
                ensureRename(old.identity() == step.identity, CHANGED)
                continue
            }
            disk.rename(root, new, old, step.identity)
        }
        for (entry in group.entries) ensureRename(root.resolve(entry.from).identity() == entry.identity, CHANGED)
        dao.rolledBack(token)
    }
}

private fun Manifest.verifyTree(
    root: Path,
    after: Boolean,
) {
    val expected = entries.associateBy { root.resolve(if (after) it.to else it.from) }
    val listings = mutableMapOf<Path, Companions>()
    for ((path, entry) in expected) {
        if (entry.link?.descriptor == Descriptor.VIDEO && entry.link.extraType == null) {
            val siblings = listings.getOrPut(path.parent) { Companions(path.parent) }
            ensureRename(siblings.of(path).all { it in expected }, "The companion files have changed. Find changes again.")
        }
        ensureRename(path.identity() == entry.identity, CHANGED)
        if (entry.directory != null) {
            Files.newDirectoryStream(path).use { children ->
                ensureRename(children.all { it in expected && !Files.isSymbolicLink(it) }, CHANGED)
            }
        }
    }
}
