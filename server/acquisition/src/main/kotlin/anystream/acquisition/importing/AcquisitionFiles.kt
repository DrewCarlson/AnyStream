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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.AcquisitionStates
import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.withoutTags
import anystream.acquisition.tracking.Requester
import anystream.db.AcquisitionDao
import anystream.db.AcquisitionEntry
import anystream.di.ServerScope
import anystream.disc.FileVersion
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.DownloadProtocol
import anystream.models.ImportStep
import anystream.models.MediaKind
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionFile
import anystream.models.api.AcquisitionFilesResponse
import anystream.models.api.AcquisitionProblem
import anystream.models.api.FileAssignment
import anystream.models.api.FileInTheWay
import anystream.models.api.FilesInTheWay
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.nio.file.FileSystem

/** The files of downloads, and which movie or episodes they are. */
@SingleIn(ServerScope::class)
@Inject
class AcquisitionFiles(
    private val dao: AcquisitionDao,
    private val states: AcquisitionStates,
    private val titles: TitleLoader,
    private val contents: DownloadContents,
    private val planner: ImportPlanner,
    private val targets: ImportTargets,
    private val importer: Importer,
    private val fs: FileSystem,
) {
    /** Asks the client as long as nothing was planned. Null when the user can't see the download. */
    suspend fun find(
        id: AcquisitionId,
        access: ContentAccess,
    ): AcquisitionFilesResponse? {
        val entry = dao.findEntry(id, access) ?: return null
        val title = titles.load(entry.acquisition)
        return toResponse(entry, title, findRows(entry, title))
    }

    /**
     * Saves the choice of a person, which is never changed again by itself. An import that waited for it goes on. Throws an
     * [AcquisitionException] when files are being imported already or episodes are of another show.
     */
    suspend fun assign(
        id: AcquisitionId,
        files: List<FileAssignment>,
        access: ContentAccess,
    ): AcquisitionFilesResponse {
        val entry = dao.findEntry(id, access) ?: throw AcquisitionException(AcquisitionProblem.DOWNLOAD_NOT_FOUND)
        val acquisition = entry.acquisition
        val title = titles.load(acquisition) ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
        if (!acquisition.canAssign) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        val choices = files.associate { it.index to title.sort(it.metadataIds) }
        val known = if (title.kind == MediaKind.MOVIE) setOf(title.id) else title.episodes.map { it.id }.toSet()
        if (!known.containsAll(choices.values.flatten())) throw AcquisitionException(AcquisitionProblem.EPISODES_NOT_FOUND)

        val rows = findRows(entry, title)
        val changed = choices.keys.map { index -> rows.find { it.fileIndex == index } }
        if (changed.any { it == null || !it.canAssign }) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        val chosen = rows.map { row ->
            val ids = choices[row.fileIndex] ?: return@map row
            row.copy(
                metadataIds = ids,
                isAssigned = true,
                step = if (ids.isEmpty()) ImportStep.SKIPPED else ImportStep.PLANNED,
                problem = null,
                problemDetail = null,
            )
        }
        val fixed = chosen.filter { it.kind == AcquisitionFileKind.VIDEO && (it.isAssigned || it.step !in UNSTARTED_STEPS) }
        val taken = fixed.flatMap { it.metadataIds }
        if (taken.size != taken.toSet().size) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        // What was found by the names gives way to what a person says.
        val planned = chosen.map { row ->
            val isReplaced = row.kind == AcquisitionFileKind.VIDEO && row !in fixed && row.metadataIds.any(taken::contains)
            if (isReplaced) row.copy(metadataIds = emptyList(), step = ImportStep.SKIPPED) else row
        }
        dao.saveFiles(id, planned.filter { it.step in UNSTARTED_STEPS })
        dao.addItems(id, taken)
        if (acquisition.state == AcquisitionState.NEEDS_ATTENTION) {
            val next = when {
                acquisition.completedAt != null -> AcquisitionState.IMPORTING

                // It was asked about before it was loaded, which goes on now.
                acquisition.reason == AcquisitionReason.WRONG_CONTENT -> AcquisitionState.CHECKING

                else -> null
            }
            if (next != null) {
                states.move(id, AcquisitionState.NEEDS_ATTENTION, next)
                    ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
            }
            if (next == AcquisitionState.IMPORTING) importer.request(id)
        }
        val present = dao.findEntry(id, access) ?: throw AcquisitionException(AcquisitionProblem.DOWNLOAD_NOT_FOUND)
        return toResponse(present, title, dao.findFiles(id))
    }

    /** What has the places of downloaded files now, for a person to decide about it. Null when the user can't see the download. */
    suspend fun findInTheWay(
        id: AcquisitionId,
        access: ContentAccess,
    ): FilesInTheWay? {
        val acquisition = dao.findEntry(id, access)?.acquisition ?: return null
        val title = titles.load(acquisition)
        val files = if (acquisition.isInTheWay) targets.findInPlace(acquisition) else emptyList()
        return FilesInTheWay(
            files.map { file ->
                val lost = file.lostItems.mapNotNull { title?.findEpisode(it) }
                FileInTheWay(
                    index = file.fileIndex,
                    name = file.name,
                    sizeBytes = file.version.sizeBytes,
                    modifiedAt = file.version.modifiedAt,
                    lostEpisodes = lost.map { AcquisitionEpisode(it.id, it.season, it.number, it.title) },
                    otherVersion = file.otherVersion,
                )
            },
        )
    }

    /**
     * Goes on with an import, for which the [files] in the way move into the recycle bin. Throws an [AcquisitionException] when they
     * aren't those that are there now, so that the person can look again.
     */
    suspend fun replace(
        id: AcquisitionId,
        files: List<FileInTheWay>,
        requester: Requester,
    ) {
        val acquisition = dao.findEntry(id, requester.access)?.acquisition
            ?: throw AcquisitionException(AcquisitionProblem.DOWNLOAD_NOT_FOUND)
        if (!acquisition.isInTheWay) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        val present = targets.findInPlace(acquisition)
        val isSame = present.isNotEmpty() && present.size == files.size &&
            present.all { file -> files.any { file.isSameAs(it) } }
        if (!isSame) throw AcquisitionException(AcquisitionProblem.FILES_CHANGED)
        states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING, userId = requester.userId)
            ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        importer.request(id, present)
    }

    private val FileInPlace.name: String get() = path.fileName.toString()

    private fun FileInPlace.isSameAs(shown: FileInTheWay): Boolean =
        shown.index == fileIndex && shown.name == name && version == FileVersion(shown.sizeBytes, shown.modifiedAt)

    private val AcquisitionRow.isInTheWay: Boolean
        get() = state == AcquisitionState.NEEDS_ATTENTION && reason == AcquisitionReason.FILE_EXISTS && completedAt != null

    /** Those of a new plan aren't stored. */
    private suspend fun findRows(
        entry: AcquisitionEntry,
        title: ImportTitle?,
    ): List<AcquisitionFileRow> {
        val acquisition = entry.acquisition
        dao.findFiles(acquisition.id).ifEmpty { null }?.let { return it }
        val files = try {
            contents.list(acquisition)
        } catch (_: DownloadClientException) {
            // The rest of the download can still be shown.
            emptyList()
        }
        if (files.isEmpty()) return emptyList()
        if (title == null) return files.map { it.toRow(acquisition) }
        return planner.plan(acquisition, title, entry.items.map { it.metadataId }.toSet(), files, known = emptyList()).files
    }

    private suspend fun toResponse(
        entry: AcquisitionEntry,
        title: ImportTitle?,
        rows: List<AcquisitionFileRow>,
    ): AcquisitionFilesResponse {
        val itemStates = entry.items.associate { it.metadataId to it.state }
        return AcquisitionFilesResponse(
            files = rows.map { row ->
                AcquisitionFile(
                    index = row.fileIndex,
                    path = row.sourcePath.withoutTags(),
                    sizeBytes = row.sizeBytes,
                    kind = row.kind,
                    metadataIds = row.metadataIds,
                    isAssigned = row.isAssigned,
                    target = row.targetPath?.let { findShownTarget(entry.acquisition, it) },
                    transfer = row.transfer,
                    step = row.step,
                    problem = row.problem,
                    problemDetail = row.problemDetail,
                    canAssign = title != null && entry.acquisition.canAssign && row.canAssign,
                )
            },
            episodes = title?.episodes.orEmpty().map { AcquisitionEpisode(it.id, it.season, it.number, it.title, itemStates[it.id]) },
        )
    }

    private suspend fun findShownTarget(
        acquisition: AcquisitionRow,
        path: String,
    ): String {
        val target = fs.getPath(path)
        val root = acquisition.libraryId?.let { targets.findRoot(it, target) }
        return if (root == null) path.fileName else root.relativize(target).joinToString("/")
    }

    private val AcquisitionFileRow.canAssign: Boolean get() = kind != AcquisitionFileKind.OTHER && step in UNSTARTED_STEPS

    /** The files of news servers are only known at the end. */
    private val AcquisitionRow.canAssign: Boolean
        get() = when (state) {
            AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING -> protocol == DownloadProtocol.TORRENT
            AcquisitionState.NEEDS_ATTENTION -> protocol == DownloadProtocol.TORRENT || completedAt != null
            else -> false
        }
}

/** Of a download that isn't for any title, so nothing is ever done with it. */
private fun ClientFile.toRow(acquisition: AcquisitionRow) =
    AcquisitionFileRow(
        acquisitionId = acquisition.id,
        fileIndex = index,
        kind = findFileKind(path),
        sourcePath = path,
        sizeBytes = sizeBytes,
        metadataIds = emptyList(),
        isAssigned = false,
        step = ImportStep.SKIPPED,
    )
