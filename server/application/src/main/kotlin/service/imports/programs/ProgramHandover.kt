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
package anystream.service.imports.programs

import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.WantedItemDao
import anystream.db.key
import anystream.di.ServerScope
import anystream.library.files.LibraryFiles
import anystream.models.ContentAccess
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportSourceId
import anystream.models.ImportSourceRow
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.HandOverBody
import anystream.models.api.ProgramHandoverInfo
import anystream.models.api.WantedKey
import anystream.service.imports.ImportException
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import java.nio.file.FileSystem
import kotlin.time.Clock
import kotlin.time.Instant

private const val TITLES_AT_ONCE = 500

/** A show can have hundreds of episodes. */
private const val SHOWS_AT_ONCE = 50

/** More of them would keep everything else from being stored for too long. */
private const val ITEMS_AT_ONCE = 2000

/** Lets the server take care of the movies and shows that another program did until now, and the other way around. */
@SingleIn(ServerScope::class)
@Inject
class ProgramHandover(
    http: HttpClient,
    private val imports: ProgramImports,
    private val sources: ImportSourceDao,
    private val items: WantedItemDao,
    private val store: ProgramImportStore,
    private val libraryDao: LibraryDao,
    private val files: LibraryFiles,
    private val fileSystem: FileSystem,
    private val changes: WantedChanges,
    private val shows: ShowLookup,
    private val clock: Clock,
) {
    private val http = http.forPrograms()

    /** Null when there is no such program. */
    suspend fun find(
        id: ImportSourceId,
        access: ContentAccess,
    ): ProgramHandoverInfo? {
        val source = sources.find(id) ?: return null
        if (source.program == ImportProgram.SONARR) return findForShows(source, access)
        val versions = sources.findManaged(id)
        val hadFile = findWithFile(id)
        val present = versions
            .map { it.metadataId }
            .chunked(TITLES_AT_ONCE)
            .flatMap { items.findAll(it) }
            .associateBy { it.key }
        val (gone, others) = versions.partition { present[WantedKey(it.id, it.metadataId)]?.isDeleted(hadFile) == true }
        val preview = if (others.isEmpty()) null else changes.preview(access, others.map { it.id })
        return ProgramHandoverInfo(
            managedCount = versions.size,
            missingCount = preview?.missingCount ?: 0,
            missingTitleCount = preview?.missingTitleCount ?: 0,
            missingBytes = preview?.missingBytes ?: 0,
            freeBytes = preview?.freeBytes,
            goneCount = gone.size,
            upgradeCount = preview?.upgradeCount ?: 0,
            hasRecentImport = source.hasRecentImport(),
            isAnswering = http.isAnswering(source.address),
        )
    }

    private suspend fun findForShows(
        source: ImportSourceRow,
        access: ContentAccess,
    ): ProgramHandoverInfo {
        val versions = sources.findManaged(source.id)
        val known = findKnownEpisodes(source.id)
        var goneCount = 0
        // The server doesn't know yet that these were deleted.
        val deleted = mutableSetOf<WantedKey>()
        for (group in versions.chunked(SHOWS_AT_ONCE)) {
            for (item in items.findByVersions(group.map { it.id })) {
                if (!known.isDeleted(item)) continue
                goneCount++
                if (item.fileState == WantedFileState.NONE) deleted += item.key
            }
        }
        val preview = if (versions.isEmpty()) null else changes.preview(access, versions.map { it.id }, without = deleted)
        return ProgramHandoverInfo(
            managedCount = versions.size,
            missingCount = preview?.missingCount ?: 0,
            missingTitleCount = preview?.missingTitleCount ?: 0,
            missingBytes = preview?.missingBytes ?: 0,
            freeBytes = preview?.freeBytes,
            goneCount = goneCount,
            upgradeCount = preview?.upgradeCount ?: 0,
            hasRecentImport = source.hasRecentImport(),
            isAnswering = http.isAnswering(source.address),
        )
    }

    /**
     * @return false when there is no such program.
     * @throws ImportException when something has to be done first.
     */
    internal suspend fun handOver(
        id: ImportSourceId,
        body: HandOverBody,
    ): Boolean {
        // The import must not finish or start while its state is checked.
        return imports.withoutImport {
            val source = sources.find(id)
            source?.let { handOver(it, body) }
            source != null
        }
    }

    private suspend fun handOver(
        source: ImportSourceRow,
        body: HandOverBody,
    ) {
        if (!source.hasRecentImport()) throw ImportException("Import once more first, as the last import is too old or wasn't completed.")
        if (!body.isTurnedOff && http.isAnswering(source.address)) {
            val titles = source.program.items
            throw ImportException("Turn off ${source.name} or its automatic search first, so that $titles aren't downloaded twice.")
        }
        val versions = sources.findManaged(source.id)
        requireDisks(versions, source.program)
        val titleIds = versions.mapTo(mutableSetOf()) { it.metadataId }
        refresh(source.program, titleIds)
        if (source.program == ImportProgram.SONARR) {
            handOverShows(source.id, findEpisodeItems(source.id, versions, body.includesMissing))
        } else {
            sources.handOver(source.id, clock.now(), findItems(source.id, versions, body.includesMissing))
        }
        refresh(source.program, titleIds)
    }

    private suspend fun refresh(
        program: ImportProgram,
        titleIds: Set<MetadataId>,
    ) {
        if (titleIds.isEmpty()) return
        if (program == ImportProgram.SONARR) changes.refreshShows(titleIds) else changes.refresh(titleIds)
    }

    /** Many episodes are stored while the other program still takes care of them, as nothing is downloaded until then. */
    private suspend fun handOverShows(
        id: ImportSourceId,
        changed: List<WantedItemRow>,
    ) {
        val isMany = changed.size > ITEMS_AT_ONCE
        if (isMany) changed.chunked(ITEMS_AT_ONCE).forEach { items.save(it) }
        sources.handOver(id, clock.now(), if (isMany) emptyList() else changed)
    }

    /** Without them nobody knows what is missing, and all of it would be downloaded once the disk is back. */
    private suspend fun requireDisks(
        versions: List<WantedVersionRow>,
        program: ImportProgram,
    ) {
        val libraryIds = versions.mapTo(mutableSetOf()) { it.libraryId }
        val library = libraryDao.fetchLibraries().find { it.id in libraryIds && !isConnected(it.id) } ?: return
        throw ImportException("Connect the disk of ${library.name} first, so that AnyStream knows which ${program.items} are missing.")
    }

    /**
     * @return false when there is no such program.
     * @throws ImportException while something else is changed.
     */
    internal suspend fun handBack(id: ImportSourceId): Boolean {
        val source = sources.find(id) ?: return false
        imports.withoutImport {
            sources.handBack(id)
            val titleIds = sources.findManaged(id).mapTo(mutableSetOf()) { it.metadataId }
            refresh(source.program, titleIds)
        }
        return true
    }

    private fun ImportSourceRow.hasRecentImport(): Boolean =
        !imports.isImporting && !wasInterrupted && importedAt.let { it != null && clock.now() - it < RECENT }

    /** The versions of which the other program had a file at the last import. */
    private suspend fun findWithFile(id: ImportSourceId): Set<WantedVersionId> {
        val records = sources.findRecords(id)
        val hadFile = records.filter { it.kind == ImportRecordKind.FILE }.mapTo(mutableSetOf()) { it.remoteKey }
        return records
            .filter { it.kind == ImportRecordKind.MOVIE && it.remoteKey in hadFile }
            .mapNotNullTo(mutableSetOf()) { row -> row.localId?.let(::WantedVersionId) }
    }

    /**
     * A movie that the other program has a file of, and the server doesn't, was deleted. It must not be downloaded again. The same is
     * true for one that the server knows to be deleted, whatever the other program says.
     */
    private fun WantedItemRow.isDeleted(hadFile: Set<WantedVersionId>): Boolean =
        fileState == WantedFileState.GONE || (fileState == WantedFileState.NONE && versionId in hadFile)

    /** What follows for the movies. */
    private suspend fun findItems(
        id: ImportSourceId,
        versions: List<WantedVersionRow>,
        includesMissing: Boolean,
    ): List<WantedItemRow> {
        val hadFile = findWithFile(id)
        return versions.chunked(TITLES_AT_ONCE).flatMap { group ->
            val titleIds = group.map { it.metadataId }
            val present = items.findAll(titleIds).associateBy { it.key }
            val withoutDates = store.findWithoutDates(titleIds, clock.now())
            // They are searched already, but nobody can have missed them.
            val upcoming = if (includesMissing) emptySet() else store.findUpcoming(titleIds, clock.now())
            group.map { version ->
                // Without one, it would be handed over without anything that keeps it from being downloaded.
                val item =
                    present[WantedKey(version.id, version.metadataId)]
                        ?: throw ImportException("Some movies aren't ready yet. Try again in a moment.")
                // Another version of the movie can have a file.
                if (item.fileState != WantedFileState.NONE && item.fileState != WantedFileState.GONE) {
                    item.copy(nextSearchAt = null)
                } else {
                    val wasDeleted = item.isDeleted(hadFile)
                    val isOut = version.metadataId in withoutDates || (version.metadataId !in upcoming && item.isOut(clock.now()))
                    item.withoutFile(
                        state = if (wasDeleted) WantedFileState.GONE else WantedFileState.NONE,
                        isOnlySuggested = isOut && !wasDeleted && !includesMissing,
                    )
                }
            }
        }
    }

    private class KnownShow(
        /** Those that the server had at the last import. */
        val episodes: Set<MetadataId>,
        /** Those that had a file in the other program, or could have been in it, and those that were deleted there. */
        val withFile: Set<MetadataId>,
    )

    private suspend fun findKnownEpisodes(id: ImportSourceId): Map<WantedVersionId, KnownShow> {
        val records = sources.findRecords(id)
        val files = records.filter { it.kind == ImportRecordKind.FILE }.groupBy { it.remoteKey.substringBefore(':') }
        return records
            .filter { it.kind == ImportRecordKind.SHOW }
            .mapNotNull { row ->
                val versionId = row.localId?.let(::WantedVersionId) ?: return@mapNotNull null
                val episodes = row
                    .read<ShowRecord>()
                    ?.values
                    ?.episodes
                    ?.findAll()
                    .orEmpty()
                val withFile = files[row.remoteKey].orEmpty().flatMapTo(mutableSetOf()) { it.read<FileRecord>()?.episodes.orEmpty() }
                versionId to KnownShow(episodes, withFile)
            }.toMap()
    }

    private fun Map<WantedVersionId, KnownShow>.isDeleted(item: WantedItemRow): Boolean =
        item.fileState == WantedFileState.GONE ||
            (item.fileState == WantedFileState.NONE && item.metadataId in this[item.versionId]?.withFile.orEmpty())

    private fun WantedItemRow.isOut(now: Instant): Boolean = availableAt.let { it != null && it <= now }

    /** What follows for the episodes, without those that stay the same. */
    private suspend fun findEpisodeItems(
        id: ImportSourceId,
        versions: List<WantedVersionRow>,
        includesMissing: Boolean,
    ): List<WantedItemRow> {
        val known = findKnownEpisodes(id)
        val now = clock.now()
        return versions.chunked(SHOWS_AT_ONCE).flatMap { group ->
            val present = items.findByVersions(group.map { it.id }).groupBy { it.versionId }
            val episodes = shows.findEpisodes(group.map { it.metadataId }.distinct())
            group.flatMap { version ->
                val all = present[version.id].orEmpty()
                val ids = all.mapTo(mutableSetOf()) { it.metadataId }
                // Without one, it would be handed over without anything that keeps it from being downloaded.
                if (episodes[version.metadataId].orEmpty().any { it.id !in ids }) {
                    throw ImportException("Some episodes aren't ready yet. Try again in a moment.")
                }
                all.mapNotNull { item ->
                    val isKnown = item.metadataId in known[version.id]?.episodes.orEmpty()
                    item.handOver(known.isDeleted(item), isKnown, item.isOut(now), includesMissing).takeIf { it != item }
                }
            }
        }
    }

    private fun WantedItemRow.handOver(
        isDeleted: Boolean,
        isKnown: Boolean,
        isOut: Boolean,
        includesMissing: Boolean,
    ): WantedItemRow {
        // Another version of the show can have a file.
        if (fileState != WantedFileState.NONE && fileState != WantedFileState.GONE) return copy(nextSearchAt = null)
        val reason = when {
            isDeleted -> suggestsBecause.takeIf { it != SuggestReason.EXISTING }

            // Its numbers aren't certain anymore, whatever the person has chosen.
            suggestsBecause == SuggestReason.RENUMBERED -> suggestsBecause

            // Nobody could decide about it, as it wasn't there at the import.
            isOut && !isKnown -> SuggestReason.ADDED_LATER

            isOut && !includesMissing -> SuggestReason.EXISTING

            else -> suggestsBecause.takeIf { it != SuggestReason.EXISTING && it != SuggestReason.ADDED_LATER }
        }
        return copy(
            fileState = if (isDeleted) WantedFileState.GONE else WantedFileState.NONE,
            suggestsBecause = reason,
            nextSearchAt = null,
        )
    }

    private fun WantedItemRow.withoutFile(
        state: WantedFileState,
        isOnlySuggested: Boolean,
    ) = copy(
        fileState = state,
        suggestsBecause = when {
            isOnlySuggested -> SuggestReason.EXISTING
            suggestsBecause == SuggestReason.EXISTING -> null
            else -> suggestsBecause
        },
        nextSearchAt = null,
    )

    private suspend fun isConnected(libraryId: LibraryId): Boolean =
        libraryDao.fetchLibraryRootDirectories(libraryId).all { files.isConnected(fileSystem.getPath(it.filePath)) }
}

/** What is downloaded for the titles of a program, for texts. */
private val ImportProgram.items: String get() = if (this == ImportProgram.SONARR) "episodes" else "movies"
