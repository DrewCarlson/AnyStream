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
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.files.FileNameValues
import anystream.db.AcquisitionDao
import anystream.db.DownloadClientDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MetadataDao
import anystream.di.ServerScope
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.ColonStyle
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.EpisodeStyle
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryImportCheckRow
import anystream.models.LibraryImportRow
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.api.FileNamePreviewBody
import anystream.models.api.FileNamePreviewResponse
import anystream.models.api.LibraryFolderCheck
import anystream.models.api.LibraryImportFolder
import anystream.models.api.LibraryImportInfo
import anystream.models.api.LibraryImportSettings
import anystream.models.api.LibraryImportsResponse
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Clock

private const val SHOWN_TITLES = 2
private val IMPORTED_KINDS = setOf(MediaKind.MOVIE, MediaKind.TV)

sealed interface SaveImportResult {
    class Saved(
        val library: LibraryImportInfo,
    ) : SaveImportResult

    /** Its issues say why. */
    class Invalid(
        val preview: FileNamePreviewResponse,
    ) : SaveImportResult

    /** There is no such library, or it has neither movies nor shows. */
    data object NotFound : SaveImportResult

    /** The folder isn't one of the library. */
    data object FolderNotFound : SaveImportResult
}

/** Into which libraries downloads are imported, and how their files are named. */
@SingleIn(ServerScope::class)
@Inject
class LibraryImports(
    private val importDao: LibraryImportDao,
    private val libraryDao: LibraryDao,
    private val clientDao: DownloadClientDao,
    private val acquisitionDao: AcquisitionDao,
    private val metadataDao: MetadataDao,
    private val titles: TitleLoader,
    private val clients: DownloadClients,
    private val states: AcquisitionStates,
    private val importer: Importer,
    private val scope: CoroutineScope,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun findAll(): LibraryImportsResponse {
        val libraries = libraryDao.fetchLibraries().filter { it.mediaKind in IMPORTED_KINDS }
        return LibraryImportsResponse(libraries.map { toInfo(it) }, fileNamePresets)
    }

    private suspend fun toInfo(library: Library): LibraryImportInfo {
        val folders = findFolders(library.id)
        val paths = folders.associate { it.id to it.path }
        val names = clientDao.findAll().associate { it.id to it.name }
        val checks = importDao
            .findChecks()
            .mapNotNull { check ->
                val path = paths[check.directoryId] ?: return@mapNotNull null
                val name = names[check.clientId] ?: return@mapNotNull null
                name to LibraryFolderCheck(library.id, check.directoryId, path, check.transfer, check.problem)
            }.groupBy({ it.first }, { it.second })
        return LibraryImportInfo(
            libraryId = library.id,
            name = library.name,
            mediaKind = library.mediaKind,
            settings = importDao.find(library.id)?.let { LibraryImportSettings(it.toPatterns(), it.directoryId) },
            folders = folders,
            checks = checks,
        )
    }

    /** The folders of the library, and disks in them. */
    private suspend fun findFolders(libraryId: LibraryId): List<LibraryImportFolder> =
        libraryDao
            .fetchRootsAndMounts()
            .filter { it.libraryId == libraryId }
            .sortedBy { it.filePath }
            .map { LibraryImportFolder(it.id, it.filePath) }

    /** Imports that waited for it go on. */
    suspend fun save(
        libraryId: LibraryId,
        settings: LibraryImportSettings,
    ): SaveImportResult {
        val library = libraryDao.fetchLibrary(libraryId)?.takeIf { it.mediaKind in IMPORTED_KINDS } ?: return SaveImportResult.NotFound
        val directoryId = settings.directoryId
        if (directoryId != null && findFolders(libraryId).none { it.id == directoryId }) return SaveImportResult.FolderNotFound
        val patterns = settings.patterns
        val preview = preview(FileNamePreviewBody(libraryId, library.mediaKind, patterns))
        if (preview.issues.isNotEmpty()) return SaveImportResult.Invalid(preview)
        importDao.save(
            LibraryImportRow(
                libraryId = libraryId,
                directoryId = directoryId,
                titleFolderPattern = patterns.titleFolder,
                filePattern = patterns.file,
                seasonFolderPattern = patterns.seasonFolder,
                specialsFolderPattern = patterns.specialsFolder,
                dailyFilePattern = patterns.dailyFile,
                animeFilePattern = patterns.animeFile,
                colonStyle = patterns.colonStyle ?: ColonStyle.SMART,
                episodeStyle = patterns.episodeStyle ?: EpisodeStyle.PREFIXED_RANGE,
            ),
        )
        goOnWithImports(libraryId)
        // It asks all clients, for which nobody should wait here.
        scope.launch { check() }
        return SaveImportResult.Saved(toInfo(library))
    }

    private suspend fun goOnWithImports(libraryId: LibraryId) {
        acquisitionDao
            .findEntries(ContentAccess.All, setOf(AcquisitionState.NEEDS_ATTENTION))
            .map { it.acquisition }
            .filter { it.libraryId == libraryId && it.reason == AcquisitionReason.IMPORT_NOT_SET_UP }
            .forEach { acquisition ->
                val moved = states.move(acquisition.id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING)
                if (moved != null) importer.request(acquisition.id)
            }
    }

    /** Returns false when nothing was set. */
    suspend fun delete(libraryId: LibraryId): Boolean = importDao.delete(libraryId)

    /** With titles of the library, and invented ones as long as it has none. */
    suspend fun preview(body: FileNamePreviewBody): FileNamePreviewResponse =
        previewFileNames(body.patterns, body.mediaKind, body.libraryId?.let { findTitles(it, body.mediaKind) }.orEmpty())

    private suspend fun findTitles(
        libraryId: LibraryId,
        kind: MediaKind,
    ): List<FileNameValues> {
        val type = if (kind == MediaKind.MOVIE) MediaType.MOVIE else MediaType.TV_SHOW
        return metadataDao
            .findLibraryTitles(type, libraryId, ContentAccess.All)
            .take(SHOWN_TITLES)
            .mapNotNull { titles.load(it.id) }
            .flatMapIndexed { index, title -> title.toExamples(withSpecialFile = index == 0) }
    }

    /** Finds out again how files of a client get into the libraries, null for all clients. */
    suspend fun check(clientId: DownloadClientId? = null) {
        val connections = if (clientId == null) clients.findEnabled() else listOfNotNull(clients.find(clientId))
        connections.forEach { connection ->
            try {
                check(connection)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Failed to check the library folders for the client {}", connection.settings.id, e)
            }
        }
    }

    private suspend fun check(connection: ConnectedDownloadClient) {
        val result = clients.check(connection)
        // What was found before is still the best guess.
        if (!result.isWorking) return
        val now = clock.now()
        val checks = result.libraryFolders.mapNotNull { folder ->
            folder.transfer?.let { LibraryImportCheckRow(connection.settings.id, folder.directoryId, it, folder.problem, now) }
        }
        importDao.saveChecks(connection.settings.id, checks)
    }
}
