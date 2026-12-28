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

import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.migration.ImportedProfile
import anystream.acquisition.migration.ImportedRelease
import anystream.json
import anystream.models.DirectoryId
import anystream.models.DownloadProtocol
import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.ImportSourceId
import anystream.models.ImportSourceRow
import anystream.models.LibraryId
import anystream.models.LibraryImportRow
import anystream.models.MediaLink
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.TitleAvailability
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramSelection
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** Has the title for the list of problems, as the server may not have the movie. */
@Serializable
internal data class MovieRecord(
    val title: String,
    val year: Int = 0,
    /** Of the other program. */
    val id: Int,
    /** Null as long as it couldn't be taken over. */
    val values: MovieValues? = null,
)

@Serializable
internal data class MovieValues(
    val isMonitored: Boolean,
    val availability: TitleAvailability,
    /** Of the other program. */
    val remoteProfileId: Int,
    val profileId: QualityProfileId,
    val folder: FolderOfTitle,
)

@Serializable
internal data class FolderOfTitle(
    val directoryId: DirectoryId?,
    val name: String?,
)

/** The other program had a file at the last import, also when the server hasn't found it. */
@Serializable
internal data class FileRecord(
    val title: String,
    val id: Int,
    val sizeBytes: Long,
)

@Serializable
internal data class ProfileRecord(
    val name: String,
    /** Null when a person has chosen one that was there already. It's never changed. */
    val profile: ImportedProfile? = null,
)

@Serializable
internal data class SiteRecord(
    val name: String,
    /** Null as long as it couldn't be taken over. */
    val values: SiteValues? = null,
)

@Serializable
internal data class SiteValues(
    val isEnabled: Boolean,
    val priority: Int,
    val minimumSeeders: Int,
    val ratio: Double? = null,
    val seedMinutes: Int? = null,
    /** Of whole seasons. */
    val packSeedMinutes: Int? = null,
    /** Null when the other program doesn't know them. */
    val multiLanguages: List<String>? = null,
    val searchLimit: Int? = null,
    val downloadLimit: Int? = null,
)

@Serializable
internal data class BlockedRecord(
    val title: String,
)

/** What is remembered of something. */
internal data class PlannedRecord(
    val kind: ImportRecordKind,
    val remoteKey: String,
    val localId: String?,
    val value: String?,
    val problem: String? = null,
) {
    fun isSame(row: ImportRecordRow?): Boolean = row != null && row.localId == localId && row.value == value && row.problem == problem

    fun toRow(
        sourceId: ImportSourceId,
        now: Instant,
    ) = ImportRecordRow(sourceId, kind, remoteKey, localId, value, problem, now)
}

internal inline fun <reified T> ImportRecordRow.read(): T? = value?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }

// These have what was there at the preview, so that nothing newer is overwritten.

internal class PlannedProfile(
    /** Null when a person has chosen another one instead. */
    val item: ProgramPreviewItem?,
    val remoteId: Int,
    /** Null when it can't be taken over. */
    val localId: QualityProfileId?,
    val present: QualityProfileRow?,
    /** Null when nothing changes. */
    val profile: QualityProfile?,
    val record: PlannedRecord,
) {
    /** Movies need it, even when it isn't selected. */
    val isNew: Boolean get() = localId != null && present == null
}

internal class PlannedNames(
    val item: ProgramPreviewItem,
    val present: LibraryImportRow?,
    val row: LibraryImportRow,
)

internal class PlannedSite(
    val item: ProgramPreviewItem,
    val present: ReleaseProviderRow?,
    /** Null when nothing changes. */
    val row: ReleaseProviderRow?,
    /** Null to forget it. */
    val record: PlannedRecord?,
    /** Of records that aren't needed anymore once this is stored. */
    val replacedKeys: List<String> = emptyList(),
    /** The site for which another entry is used. */
    val usedSiteId: ReleaseProviderId? = null,
)

internal class PlannedTitle(
    val item: ProgramPreviewItem,
    val tmdbId: Int,
    /** Null when it has to be added first. */
    val metadataId: MetadataId?,
    val versionId: WantedVersionId,
    /** What the server has of it at the moment. */
    val version: WantedVersionRow?,
    val title: WantedTitleRow?,
    /** What it has afterwards. Null when it can't be taken over, or isn't there anymore. */
    val target: TitleTarget?,
    val file: PlannedFile?,
    /** Null to forget it. */
    val record: PlannedRecord?,
    val fileRecord: PlannedRecord?,
    val presentRecord: ImportRecordRow?,
    val presentFileRecord: ImportRecordRow?,
) {
    val isTaken: Boolean get() = presentRecord?.read<MovieRecord>()?.values != null

    /** Whether something is remembered that isn't stored yet. */
    val hasNewRecords: Boolean
        get() = (if (record == null) presentRecord != null else !record.isSame(presentRecord)) || hasNewFileRecord

    val hasNewFileRecord: Boolean
        get() = if (fileRecord == null) presentFileRecord != null else !fileRecord.isSame(presentFileRecord)
}

internal data class TitleTarget(
    val libraryId: LibraryId,
    val folder: FolderOfTitle,
    val profileId: QualityProfileId,
    val isMonitored: Boolean,
    val availability: TitleAvailability,
)

/** A file that the server knows, and what the other program knows of it. */
internal class PlannedFile(
    val link: MediaLink,
    val release: ImportedRelease,
    val originalLanguage: String?,
    val importedAt: Instant?,
    val present: MediaLinkReleaseRow?,
)

internal class PlannedBlocked(
    val item: ProgramPreviewItem,
    /** By the TMDB ids of their movies. */
    val releases: Map<Int, List<BlockedByProgram>>,
)

internal class BlockedByProgram(
    val id: Int,
    val title: String,
    val protocol: DownloadProtocol,
    val blockedAt: Instant?,
)

/** Everything that an import would do. Doesn't have the key of the program. */
internal class ImportPlan(
    val program: ImportProgram,
    val address: String,
    val name: String,
    val version: String,
    val folders: List<ImportFolder>,
    /** Null at the first import. */
    val source: ImportSourceRow?,
    val asksIfSame: Boolean = false,
    val profiles: List<PlannedProfile> = emptyList(),
    val names: List<PlannedNames> = emptyList(),
    val sites: List<PlannedSite> = emptyList(),
    val titles: List<PlannedTitle> = emptyList(),
    val blocked: PlannedBlocked? = null,
    /** Of problems with what the program doesn't have anymore. */
    val outdatedRecords: List<ImportRecordRow> = emptyList(),
    val ignoredCount: Int = 0,
    val warnings: List<String> = emptyList(),
) {
    val others: List<ProgramPreviewItem>
        get() = profiles.mapNotNull { it.item } + names.map { it.item } + sites.map { it.item } + listOfNotNull(blocked?.item)
}

/** Those where selecting them doesn't change anything are never selected. */
private val SELECTABLE = setOf(
    ProgramPreviewGroup.NEW,
    ProgramPreviewGroup.CHANGED,
    ProgramPreviewGroup.REMOVED_THERE,
    ProgramPreviewGroup.REMOVED_HERE,
)

/** @param usesGroups whole groups are only selected for movies. */
internal fun ProgramSelection.isSelected(
    item: ProgramPreviewItem,
    usesGroups: Boolean = false,
    canReplace: Boolean = false,
): Boolean {
    val group = item.group ?: return false
    if (group !in SELECTABLE && !(canReplace && group == ProgramPreviewGroup.BOTH_CHANGED)) return false
    return when (item.key) {
        in deselected -> false
        in selected -> true
        else -> (if (usesGroups) groups[group.name] else null) ?: group.isPreselected
    }
}
