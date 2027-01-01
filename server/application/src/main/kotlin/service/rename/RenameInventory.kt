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

import anystream.acquisition.importing.ExistingFileNames
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.importing.TitleLoader
import anystream.acquisition.importing.existingSeasonFolder
import anystream.acquisition.importing.existingTitleFolder
import anystream.acquisition.importing.suggestSearches
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.RenameDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.media.SUBTITLE_EXTENSIONS
import anystream.media.VIDEO_EXTENSIONS
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.OriginalFileName
import anystream.models.ProblemCode
import anystream.models.api.RenameItem
import anystream.models.api.RenameKind
import anystream.models.api.RenameMode
import anystream.models.api.RenameScope
import anystream.models.api.RenameTab
import anystream.models.isDisc
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Instant

internal data class Candidate(
    val item: RenameItem,
    val root: Directory,
    val title: MetadataId?,
    val path: Path,
    val paths: List<Path>,
    val destination: Path,
)

internal class Inventory(
    val scope: RenameScope,
    val renderer: ExistingFileNames,
    val settings: LibraryImportRow?,
    val versions: MutableMap<MetadataId, Instant>,
    val links: Map<Path, MediaLink>,
    val directories: Map<Path, Directory>,
    val identities: MutableMap<Path, String> = mutableMapOf(),
    val originals: MutableMap<Path, OriginalFileName> = mutableMapOf(),
    val candidates: MutableMap<String, Candidate> = linkedMapOf(),
) {
    fun record(path: Path): String = identities.getOrPut(path) { path.identity() }

    fun add(candidate: Candidate) {
        if (candidate.item.kind == RenameKind.VIDEO && candidate.item.proposed == candidate.path.name &&
            candidate.item.tab == RenameTab.READY
        ) {
            return
        }
        candidates.putIfAbsent(candidate.item.key, candidate)
    }
}

private const val UNKNOWN = "This folder contains files that may belong to another title. Rename individual files instead."
private const val CHECK = "Check this file in Needs attention before renaming it."
internal val companionExtensions = SUBTITLE_EXTENSIONS + setOf("idx", "sup", "smi", "nfo", "jpg", "jpeg", "png", "webp")
internal val artwork = Regex("""(?i)(poster|folder|fanart|banner|landscape|clearlogo|logo|thumb|season\d+-poster)\.(jpg|jpeg|webp|png)""")

/** Index stems once, even in a flat library with thousands of titles. */
internal class Companions(
    folder: Path,
) {
    private val related = mutableMapOf<Path, MutableList<Path>>()
    private val shared = mutableMapOf<Path, Path>()

    init {
        val files = Files.list(folder).use { it.toList() }
        val videos = files.filter { it.extension.lowercase() in VIDEO_EXTENSIONS }.groupBy { it.nameWithoutExtension.lowercase() }
        for (file in files) {
            if (file.extension.lowercase() !in companionExtensions || artwork.matches(file.name)) continue
            val name = file.name.lowercase()
            val owners = name.indices.filter { name[it] in ".-_" }.flatMap { videos[name.take(it)].orEmpty() }
            for (owner in owners) {
                if (owners.size > 1) shared[owner] = file
                related.getOrPut(owner) { mutableListOf() }.add(file)
            }
        }
    }

    fun of(video: Path): List<Path> {
        shared[video]?.let { throw RenameProblem("Another version may share ${it.name}.") }
        return related[video].orEmpty().sorted()
    }
}

@SingleIn(ServerScope::class)
@Inject
class RenameInventory(
    private val dao: RenameDao,
    private val libraries: LibraryDao,
    private val settings: LibraryImportDao,
    private val titles: TitleLoader,
    private val metadata: MetadataDao,
    private val wanted: WantedTitleDao,
    private val releases: MediaLinkReleaseDao,
    private val media: MediaLinkDao,
    private val fs: FileSystem,
) {
    internal suspend fun validate(
        snapshot: Inventory,
        groups: List<Manifest>,
    ) {
        ensureRename(settings.find(snapshot.scope.libraryId) == snapshot.settings, CHANGED)
        val ids = groups
            .flatMap { group -> listOfNotNull(group.title) + group.entries.mapNotNull { it.link?.metadataId } }
            .distinct()
            .filter { it in snapshot.versions }
        for (batch in ids.chunked(500)) {
            val current = metadata.findAllByIds(batch)
            ensureRename(current.size == batch.size && current.all { it.updatedAt == snapshot.versions[it.id] }, CHANGED)
        }
    }

    internal suspend fun read(
        scope: RenameScope,
        access: ContentAccess,
    ): Inventory {
        val id = scope.libraryId
        ensureRename(access.allowsLibrary(id), CHANGED)
        val kind = libraries.fetchLibrary(id)?.mediaKind ?: throw RenameProblem(CHANGED)
        ensureRename(kind == MediaKind.MOVIE || kind == MediaKind.TV, "Choose a movie or TV library.")
        val roots = libraries.fetchLibraryRootDirectories().associateBy { fs.getPath(it.filePath) }
        val folders = libraries.fetchDirectoriesByLibrary(id).associateBy { fs.getPath(it.filePath) }
        val within = scope.directoryId?.let { key ->
            folders.entries.singleOrNull { it.value.id == key }?.key
                ?: throw RenameProblem(CHANGED)
        }
        val links = dao.links(id, access).filter { it.filePath != null }.associateBy { fs.getPath(it.filePath!!) }
        val rules = settings.find(id)
        val renderer = ExistingFileNames(rules, kind, scope.mode)
        val result = Inventory(scope, renderer, rules, mutableMapOf(), links, folders)
        val focus = scope.titleId?.let { metadata.find(it) ?: throw RenameProblem(CHANGED) }
        val focusRoot = focus?.rootId ?: focus?.id
        val videos = links.filter { (path, link) ->
            link.descriptor == Descriptor.VIDEO && link.extraType == null && link.type == MediaLinkType.LOCAL &&
                (focusRoot == null || (link.rootMetadataId ?: link.metadataId) == focusRoot) &&
                (within == null || path.startsWith(within)) && (scope.fileId == null || link.id == scope.fileId)
        }
        val ids = videos.values.map { it.id }
        val extra = dao.episodes(ids)
        val problems = dao.problems(ids)
        val originals = dao.originals(ids).associateBy { it.mediaLinkId }
        val sources = dao.sources(ids)
        val stored = ids.chunked(500).flatMap { releases.findAll(it) }.associateBy { it.mediaLinkId }
        val streams = ids.chunked(500).flatMap { media.findStreamEncodings(it).entries }.associate { it.toPair() }
        val linked = videos.values.flatMap { listOfNotNull(it.rootMetadataId, it.metadataId) }
        val names = (linked + extra.values.flatten())
            .distinct()
            .chunked(500)
            .flatMap { metadata.findAllByIds(it) }
            .associateBy { it.id }
        val collections = if (kind == MediaKind.MOVIE) dao.collections(names.keys) else emptyMap()
        names.mapValuesTo(result.versions) { it.value.updatedAt }
        val listings = mutableMapOf<Path, Companions>()
        val members = mutableMapOf<Path, MutableList<Path>>()
        for (path in links.keys + folders.keys) {
            for (parent in generateSequence(path.parent) { it.parent }.takeWhile { it !in roots }) {
                members.getOrPut(parent) { mutableListOf() }.add(path)
            }
        }
        val byTitle = videos.entries.groupBy { it.value.rootMetadataId ?: it.value.metadataId }
        for ((titleId, entries) in byTitle) {
            val info = titleId?.let { names[it] }
            val title = when {
                info == null -> null
                kind == MediaKind.MOVIE -> info.asMovie(collections[info.id])
                else -> titles.load(info.id)?.withName(info.title, info.releaseYear())
            }
            val numbering = if (kind == MediaKind.TV && titleId != null) wanted.find(titleId)?.title?.numbering else null
            for ((path, link) in entries) {
                currentCoroutineContext().ensureActive()
                val root = generateSequence(path.parent) { it.parent }.firstOrNull { it in roots } ?: continue
                val directory = roots.getValue(root)
                if (directory.libraryId != id) continue
                val episodes = listOfNotNull(link.metadataId) + extra[link.id].orEmpty()
                if (scope.titleId != null && scope.titleId != titleId && scope.titleId !in episodes &&
                    episodes.none { names[it]?.parentId == scope.titleId }
                ) {
                    continue
                }
                val group = existingTitleFolder(path, root, kind)
                val label = info?.title ?: title?.title ?: path.parent.name
                val row = RenameItem(
                    link.id.value,
                    root.toString(),
                    root.relativize(path).toString(),
                    label,
                    "",
                    RenameKind.VIDEO,
                    RenameTab.READY,
                    fileId = link.id,
                    group = (group ?: path.parent).toString(),
                )

                fun issue(message: String) {
                    result.add(Candidate(row.copy(tab = RenameTab.REVIEW, note = message), directory, titleId, path, emptyList(), path))
                }
                try {
                    val codes = problems[link.id].orEmpty()
                    link.checkAvailable(codes)
                    path.checkParent(root)
                    result.record(root)
                    val identity = result.record(path)
                    ensureRename(
                        link.sizeBytes == Files.size(path) && link.modifiedAt == Files.getLastModifiedTime(path).toMillis(),
                        CHANGED,
                    )
                    val siblings = listings.getOrPut(path.parent) { Companions(path.parent) }
                    val related = siblings.of(path)
                    related.forEach { result.record(it) }
                    val paths = listOf(path) + related
                    val source = sources[link.id to link.filePath]
                        ?.substringAfterLast('/')
                        ?.substringAfterLast('\\')
                        ?.substringBeforeLast('.')
                    val original = originals[link.id]?.takeIf { it.fileIdentity == identity }?.stem ?: source ?: path.nameWithoutExtension
                    result.originals[path] = OriginalFileName(link.id, original, identity)
                    val item = row.copy(canEdit = true, companions = related.map { it.name }, affected = paths.size)
                    val needsEpisode = ProblemCode.NEEDS_EPISODE.name in codes
                    if (link.metadataId == null || needsEpisode || ProblemCode.NO_MATCH.name in codes) {
                        val searches = suggestSearches(path.nameWithoutExtension, group?.name?.takeIf { kind == MediaKind.TV })
                        result.add(
                            Candidate(
                                item.copy(
                                    tab = RenameTab.UNMATCHED,
                                    suggestions = searches,
                                    note = if (needsEpisode) "Choose the matching episodes." else "No title matched.",
                                    proposed = path.name,
                                ),
                                directory,
                                titleId,
                                path,
                                paths,
                                path,
                            ),
                        )
                        continue
                    }
                    if (title == null) throw RenameProblem(CHECK)
                    val proposal = renderer.describe(
                        path,
                        title,
                        link,
                        episodes,
                        numbering,
                        streams[link.id].orEmpty(),
                        stored[link.id],
                        original,
                        group?.name,
                    )
                    val target = proposal.file
                    val error = proposal.problem ?: when {
                        !safeName(target) -> "Check the characters and length of the file name."
                        target != path.name && occupied(path, path.resolveSibling(target)) -> OCCUPIED
                        else -> null
                    }
                    result.add(
                        Candidate(
                            item.copy(
                                proposed = target,
                                tab = if (error == null) RenameTab.READY else RenameTab.REVIEW,
                                note = error,
                            ),
                            directory,
                            titleId,
                            path,
                            paths,
                            path,
                        ),
                    )
                    if (scope.fileId != null || (scope.titleId in episodes && scope.titleId != titleId)) continue
                    val season = if (kind == MediaKind.TV) existingSeasonFolder(path, root) else null

                    fun folder(
                        folder: Path?,
                        desired: String?,
                        type: RenameKind,
                    ) {
                        if (folder == null || (within != null && !folder.startsWith(within))) return
                        val name = desired ?: return
                        val key = "folder:${folders[folder]?.id?.value ?: return}"
                        if (key in result.candidates || name == folder.name || name.isBlank()) return
                        val children = members[folder].orEmpty()
                        val affected = listOf(folder) + children
                        val problem = when {
                            !safeName(name) -> "Check the folder pattern."

                            occupied(folder, folder.resolveSibling(name)) -> OCCUPIED

                            children.any { child ->
                                val member = links[child]
                                if (child in roots || folders[child]?.isMounted == true || member?.missingSince != null) return@any true
                                if (member?.descriptor != Descriptor.VIDEO || member.extraType != null) return@any false
                                if ((member.rootMetadataId ?: member.metadataId) != titleId) return@any true
                                type == RenameKind.SEASON_FOLDER && names[member.metadataId]?.parentId != names[link.metadataId]?.parentId
                            } -> UNKNOWN

                            else -> null
                        }
                        val named = row.copy(
                            key = key,
                            path = root.relativize(folder).toString(),
                            proposed = name,
                            fileId = null,
                            kind = type,
                            canEdit = problem == null,
                            affected = children.count { it in links },
                            tab = if (problem == null) RenameTab.READY else RenameTab.REVIEW,
                            note = problem,
                        )
                        result.add(Candidate(named, directory, titleId, folder, affected, folder))
                    }
                    if (focus == null || focus.id == titleId) folder(group, proposal.titleFolder, RenameKind.TITLE_FOLDER)
                    folder(season, proposal.seasonFolder, RenameKind.SEASON_FOLDER)
                    val newParts = listOfNotNull(
                        proposal.titleFolder.takeIf { group == null },
                        proposal.seasonFolder.takeIf { season == null },
                    ).filter { it.isNotBlank() }
                    if (newParts.isNotEmpty() && newParts.all(::safeName)) {
                        val destination = newParts.fold(path.parent) { parent, part -> parent.resolve(part) }
                        val key = "new:${link.id.value}"
                        val occupied = !Files.notExists(path.parent.resolve(newParts.first()))
                        val create = item.copy(
                            key = key,
                            canEdit = false,
                            kind = RenameKind.CREATE_FOLDER,
                            tab = if (occupied) RenameTab.REVIEW else RenameTab.READY,
                            note = if (occupied) "This folder exists. AnyStream won't merge folders." else null,
                            proposed = newParts.joinToString("/"),
                        )
                        result.add(Candidate(create, directory, titleId, path, paths, destination))
                    }
                } catch (e: RenameProblem) {
                    issue(e.message ?: CHECK)
                } catch (_: IOException) {
                    issue("Check that the folder is connected and writable.")
                }
            }
        }
        val targets = result.candidates.values
            .filter { it.item.tab == RenameTab.READY && it.item.kind != RenameKind.CREATE_FOLDER }
            .groupBy { it.path.resolveSibling(it.item.proposed).comparisonKey() }
        for (duplicates in targets.values.filter { it.size > 1 }) {
            for (candidate in duplicates) {
                val item = candidate.item.copy(
                    tab = RenameTab.REVIEW,
                    note = "Several suggestions have the same destination. Edit the name.",
                )
                result.candidates[item.key] = candidate.copy(item = item)
            }
        }
        return result
    }

    private fun occupied(
        source: Path,
        target: Path,
    ): Boolean = Files.exists(target) && (!Files.isSameFile(source, target) || target.existsExactly())
}

private fun MediaLink.checkAvailable(codes: List<String>) {
    val reason = when {
        isDisc -> {
            "Disc folders cannot be renamed."
        }

        missingSince != null || renamedAt != null || ProblemCode.PATH_UNAVAILABLE.name in codes -> {
            "Check that the file is still present and the library is connected."
        }

        ProblemCode.UNCERTAIN_MATCH.name in codes -> {
            "Confirm the existing match in Needs attention first."
        }

        ProblemCode.PROVIDER_UNAVAILABLE.name in codes -> {
            "The provider was unavailable. Try again in Needs attention."
        }

        ProblemCode.FILE_UNREADABLE.name in codes || ProblemCode.PROBE_FAILED.name in codes -> {
            "AnyStream couldn't read the file. Check it before changing its name."
        }

        ProblemCode.UNSUPPORTED.name in codes -> {
            "This file type is unsupported."
        }

        ProblemCode.WAITING_FOR_DETAILS.name in codes -> {
            "Wait until the title finishes loading."
        }

        ProblemCode.INTERNAL.name in codes || ProblemCode.DEPENDENCY_FAILED.name in codes -> {
            CHECK
        }

        else -> {
            return
        }
    }
    throw RenameProblem(reason)
}

private fun Metadata.releaseYear(): Int? =
    firstAvailableAt?.let {
        java.time.Instant
            .ofEpochMilli(it.toEpochMilliseconds())
            .atZone(java.time.ZoneOffset.UTC)
            .year
    }

private fun Metadata.asMovie(collection: String?): ImportTitle? {
    val name = title ?: return null
    return ImportTitle(
        id = id,
        kind = MediaKind.MOVIE,
        title = name,
        year = releaseYear(),
        originalTitle = originalTitle,
        collection = collection,
        certification = contentRating,
        imdbId = imdbId,
        tmdbId = tmdbId,
        runtime = runtime,
    )
}

private fun ImportTitle.withName(
    name: String?,
    releaseYear: Int?,
): ImportTitle =
    ImportTitle(
        id,
        kind,
        name ?: title,
        originalTitle,
        releaseYear ?: year,
        collection,
        certification,
        imdbId,
        tmdbId,
        runtime,
        episodes,
        numbers,
        tvdbId,
    )
