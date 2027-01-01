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

import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.OriginalFileName
import anystream.models.api.RenameChange
import anystream.models.api.RenameKind
import anystream.models.api.RenameTab
import anystream.models.isDisc
import kotlinx.serialization.Serializable
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

@Serializable
internal data class Entry(
    val from: String,
    val to: String,
    val identity: String,
    val directory: DirectoryId?,
    val link: MediaLink?,
    val original: OriginalFileName?,
)

@Serializable
internal data class Move(
    val from: String,
    val to: String,
    val identity: String,
) {
    fun inverse() = Move(to, from, identity)
}

@Serializable
internal data class Manifest(
    val root: Directory,
    val rootKey: String,
    val title: MetadataId?,
    val entries: List<Entry>,
    val moves: List<Move>,
    val create: List<String>,
    val undo: Boolean = false,
) {
    fun changes(): List<RenameChange> =
        create.map { RenameChange(root.filePath, "", it, true) } + entries.map {
            RenameChange(root.filePath, it.from, it.to, it.directory != null)
        }
}

private fun Path.isOccupiedByAnother(source: Path): Boolean =
    !Files.notExists(this, NOFOLLOW_LINKS) && (!Files.isSameFile(source, this) || existsExactly())

/** Build the physical steps bottom up, but compute final database paths for the whole tree in one pass. */
internal fun Inventory.manifests(
    selected: Set<String>,
    edits: Map<String, String>,
): List<Manifest> {
    ensureRename(selected.isNotEmpty(), "Select a file or folder.")
    val targets = mutableSetOf<String>()
    val rows = selected.map { key -> candidates[key] ?: throw RenameProblem(CHANGED) }
    return rows.groupBy { it.root.id to (it.title?.value ?: it.path.toString()) }.values.map { group ->
        val directory = group.first().root
        val root = group
            .first()
            .path.fileSystem
            .getPath(directory.filePath)
        val folders = linkedMapOf<Path, Path>()
        val leaves = linkedMapOf<Path, Path>()
        val parents = linkedMapOf<Path, Path>()
        val paths = linkedSetOf<Path>()
        val create = linkedSetOf<Path>()
        for (candidate in group) {
            val item = candidate.item
            val path = candidate.path
            ensureRename(item.tab == RenameTab.READY || (item.key in edits && candidate.paths.isNotEmpty()), CHECK_NAME)
            val name = edits[item.key] ?: item.proposed
            if (item.kind != RenameKind.CREATE_FOLDER) ensureRename(safeName(name), CHECK_NAME)
            paths.addAll(candidate.paths)
            when (item.kind) {
                RenameKind.CREATE_FOLDER -> {
                    val parent = candidate.destination
                    ensureRename(parent.startsWith(path.parent) && parent != path.parent, CHECK_NAME)
                    val parts = generateSequence(parent) { it.parent }.takeWhile { it != path.parent }.toList().asReversed()
                    for (part in parts) {
                        ensureRename(safeName(part.name) && Files.notExists(part, NOFOLLOW_LINKS) && part !in directories, OCCUPIED)
                        if (create.add(part)) ensureRename(targets.add(part.comparisonKey()), OCCUPIED)
                    }
                    for (file in candidate.paths) parents[file] = parent
                }

                RenameKind.VIDEO -> {
                    ensureRename(name.endsWith("." + path.extension) && name != path.name, CHECK_NAME)
                    val stem = name.substringBeforeLast('.')
                    ensureRename(safeName(stem), CHECK_NAME)
                    for (file in candidate.paths) {
                        val leaf = stem + file.name.drop(path.nameWithoutExtension.length)
                        ensureRename(safeName(leaf) && file !in leaves, CHECK_NAME)
                        leaves[file] = file.resolveSibling(leaf)
                    }
                }

                RenameKind.SEASON_FOLDER, RenameKind.TITLE_FOLDER -> {
                    ensureRename(path != root && path.name != name, CHECK_NAME)
                    folders[path] = path.resolveSibling(name)
                    paths.addAll(descendants(path, candidate))
                }
            }
        }
        ensureRename(
            create.none { path -> folders.keys.any(path::startsWith) },
            "Rename the parent folder first, then find changes to create folders inside it.",
        )

        fun finalName(input: Path): Path {
            var result = input
            for (ancestor in generateSequence(input) { it.parent }.takeWhile { it != root }) {
                val renamed = folders[ancestor] ?: continue
                result = renamed.resolve(ancestor.relativize(result))
            }
            return result
        }
        val operations = mutableListOf<Move>()
        val entries = paths.sortedByDescending { it.nameCount }.mapNotNull { path ->
            val leaf = leaves[path] ?: path
            val physical = parents[path]?.resolve(leaf.name) ?: folders[path] ?: leaf
            val final = finalName(parents[path]?.resolve(leaf.name) ?: leaf)
            if (path == final) return@mapNotNull null
            ensureRename(final.startsWith(root) && targets.add(final.comparisonKey()), OCCUPIED)
            ensureRename(final !in links && final !in directories, OCCUPIED)
            val identity = record(path)
            val link = links[path]
            if (link != null) {
                ensureRename(
                    link.missingSince == null && link.sizeBytes == Files.size(path) &&
                        link.modifiedAt == Files.getLastModifiedTime(path).toMillis(),
                    CHANGED,
                )
            }
            if (physical != path) {
                ensureRename(!physical.isOccupiedByAnother(path), OCCUPIED)

                fun move(
                    a: Path,
                    b: Path,
                ) = Move(root.relativize(a).toString(), root.relativize(b).toString(), identity)
                if (path.comparisonKey() == physical.comparisonKey()) {
                    val temporary = path.resolveSibling(".anystream-rename-" + UUID.randomUUID())
                    operations += move(path, temporary)
                    operations += move(temporary, physical)
                } else {
                    operations += move(path, physical)
                }
            }
            Entry(
                root.relativize(path).toString(),
                root.relativize(final).toString(),
                identity,
                directories[path]?.id,
                link,
                originals[path],
            )
        }
        ensureRename(operations.isNotEmpty(), CHECK_NAME)
        Manifest(directory, record(root), group.first().title, entries, operations, create.map { root.relativize(it).toString() })
    }
}

private const val CHECK_NAME = "Check the new name. Keep the file extension and use a single name."

private fun Inventory.descendants(
    folder: Path,
    candidate: Candidate,
): List<Path> {
    val expected = candidate.paths.toSet()
    val disk = Files.walk(folder).use { it.toList() }
    ensureRename(disk.containsAll(expected), CHANGED)
    val store = Files.getFileStore(folder.parent)
    for (file in disk) {
        ensureRename(!Files.isSymbolicLink(file) && Files.getFileStore(file) == store, "Check for linked or mounted folders.")
        val link = links[file]
        if (link != null) {
            ensureRename(!link.isDisc && link.renamedAt == null && link.missingSince == null, CHANGED)
            if (link.extraType == null && link.descriptor == Descriptor.VIDEO) {
                ensureRename(link.metadataId != null && (link.rootMetadataId ?: link.metadataId) == candidate.title, CHANGED)
            }
        } else if (file !in directories) {
            val known = artworkName(file) || (file in identities && file.extension.lowercase() in companionExtensions)
            ensureRename(
                known && Files.isRegularFile(file, NOFOLLOW_LINKS),
                "The folder contains an unrecognized file. Choose individual files.",
            )
        }
    }
    return disk
}

private fun artworkName(path: Path): Boolean =
    artwork.matches(path.name) || path.name in setOf("movie.nfo", "tvshow.nfo", "season.nfo", "theme.mp3")
