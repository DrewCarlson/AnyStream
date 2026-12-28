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
import anystream.di.ServerScope
import anystream.library.files.LibraryFiles
import anystream.models.ContentAccess
import anystream.models.ImportRecordKind
import anystream.models.ImportSourceId
import anystream.models.ImportSourceRow
import anystream.models.LibraryId
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.HandOverBody
import anystream.models.api.ProgramHandoverInfo
import anystream.service.imports.ImportException
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import java.nio.file.FileSystem
import kotlin.time.Clock

private const val TITLES_AT_ONCE = 500

/** Lets the server take care of the movies that another program did until now, and the other way around. */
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
    private val clock: Clock,
) {
    private val http = http.forPrograms()

    /** Null when there is no such program. */
    suspend fun find(
        id: ImportSourceId,
        access: ContentAccess,
    ): ProgramHandoverInfo? {
        val source = sources.find(id) ?: return null
        val versions = sources.findManaged(id)
        val hadFile = findWithFile(id)
        val present = versions
            .map { it.metadataId }
            .chunked(TITLES_AT_ONCE)
            .flatMap { items.findAll(it) }
            .associateBy { it.versionId }
        val (gone, others) = versions.partition { present[it.id]?.isDeleted(hadFile) == true }
        val preview = if (others.isEmpty()) null else changes.preview(access, others.map { it.id })
        return ProgramHandoverInfo(
            managedCount = versions.size,
            missingCount = preview?.missingCount ?: 0,
            missingBytes = preview?.missingBytes ?: 0,
            freeBytes = preview?.freeBytes,
            goneCount = gone.size,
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
            throw ImportException("Turn off ${source.name} or its automatic search first, so that movies aren't downloaded twice.")
        }
        val versions = sources.findManaged(source.id)
        requireDisks(versions)
        val titleIds = versions.mapTo(mutableSetOf()) { it.metadataId }
        if (titleIds.isNotEmpty()) changes.refresh(titleIds)
        sources.handOver(source.id, clock.now(), findItems(source.id, versions, body.includesMissing))
        if (titleIds.isNotEmpty()) changes.refresh(titleIds)
    }

    /** Without them nobody knows which movies are missing, and they would all be downloaded once the disk is back. */
    private suspend fun requireDisks(versions: List<WantedVersionRow>) {
        val libraryIds = versions.mapTo(mutableSetOf()) { it.libraryId }
        val library = libraryDao.fetchLibraries().find { it.id in libraryIds && !isConnected(it.id) } ?: return
        throw ImportException("Connect the disk of ${library.name} first, so that AnyStream knows which movies are missing.")
    }

    /**
     * @return false when there is no such program.
     * @throws ImportException while something else is changed.
     */
    internal suspend fun handBack(id: ImportSourceId): Boolean {
        sources.find(id) ?: return false
        imports.withoutImport {
            sources.handBack(id)
            val titleIds = sources.findManaged(id).mapTo(mutableSetOf()) { it.metadataId }
            if (titleIds.isNotEmpty()) changes.refresh(titleIds)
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
            val present = items.findAll(titleIds).associateBy { it.versionId }
            val withoutDates = store.findWithoutDates(titleIds, clock.now())
            group.map { version ->
                // Without one, it would be handed over without anything that keeps it from being downloaded.
                val item = present[version.id] ?: throw ImportException("Some movies aren't ready yet. Try again in a moment.")
                // Another version of the movie can have a file.
                if (item.fileState != WantedFileState.NONE && item.fileState != WantedFileState.GONE) {
                    item.copy(nextSearchAt = null)
                } else {
                    val wasDeleted = item.isDeleted(hadFile)
                    val isOut = version.metadataId in withoutDates || item.availableAt.let { it != null && it <= clock.now() }
                    item.withoutFile(
                        state = if (wasDeleted) WantedFileState.GONE else WantedFileState.NONE,
                        isOnlySuggested = isOut && !wasDeleted && !includesMissing,
                    )
                }
            }
        }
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
