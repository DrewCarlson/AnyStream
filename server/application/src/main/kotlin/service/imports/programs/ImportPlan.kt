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
import anystream.acquisition.migration.ShowMonitoring
import anystream.acquisition.migration.SonarrShowDetails
import anystream.db.StoredChoices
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
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.ReleaseNumbering
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.TitleAvailability
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramSelection
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlin.time.Instant

/** What is remembered of a movie or show. Has the title for the list of problems, as the server may not have it. */
internal interface TitleRecord {
    val title: String
    val year: Int

    /** Of the other program. */
    val id: Int

    /** Null as long as it couldn't be taken over. */
    val values: TitleValues?
}

/** What the other program said at the last import. */
internal interface TitleValues {
    val isMonitored: Boolean

    /** Of the other program. */
    val remoteProfileId: Int
    val profileId: QualityProfileId
    val folder: FolderOfTitle
}

@Serializable
internal data class MovieRecord(
    override val title: String,
    override val year: Int = 0,
    override val id: Int,
    override val values: MovieValues? = null,
) : TitleRecord

@Serializable
internal data class MovieValues(
    override val isMonitored: Boolean,
    val availability: TitleAvailability,
    override val remoteProfileId: Int,
    override val profileId: QualityProfileId,
    override val folder: FolderOfTitle,
) : TitleValues

@Serializable
internal data class FolderOfTitle(
    val directoryId: DirectoryId?,
    val name: String?,
)

@Serializable
internal data class ShowRecord(
    override val title: String,
    override val year: Int = 0,
    override val id: Int,
    override val values: ShowValues? = null,
) : TitleRecord

@Serializable
internal data class ShowValues(
    override val isMonitored: Boolean,
    val numbering: ReleaseNumbering,
    override val remoteProfileId: Int,
    override val profileId: QualityProfileId,
    override val folder: FolderOfTitle,
    val episodes: KnownEpisodes,
) : TitleValues

/** What the other program said about the episodes. They have the ids of the server, which stay when the order changes. */
@Serializable
internal data class KnownEpisodes(
    val rule: MonitoringRule,
    /** For episodes that are added later, by the seasons here. */
    val seasons: Map<Int, Boolean>,
    val monitored: List<MetadataId>,
    val unmonitored: List<MetadataId>,
    /** Those that could be one of several episodes there. */
    val unclear: List<MetadataId>,
    /** Those that the program doesn't have. */
    val onlyHere: List<MetadataId>,
) {
    /** Everything that the server had at the import. */
    fun findAll(): Set<MetadataId> = (monitored + unmonitored + unclear + onlyHere).toSet()
}

/** The other program had a file at the last import, also when the server hasn't found it. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class FileRecord(
    val title: String,
    val id: Int,
    val sizeBytes: Long,
    /** All that it could be, when it isn't clear. Empty for a movie. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val episodes: List<MetadataId> = emptyList(),
    /** Whether somebody deleted it there. It must not be downloaded again. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val isDeleted: Boolean = false,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class ProfileRecord(
    val name: String,
    /** Null when a person has chosen one that was there already. It's never changed. */
    val profile: ImportedProfile? = null,
    /** What it was when a person has chosen the same one of another program, which must not change because of this one. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val shared: ImportedProfile? = null,
)

@Serializable
internal data class SiteRecord(
    val name: String,
    /** Null as long as it couldn't be taken over. */
    val values: SiteValues? = null,
    /** What it is here, also after its account was removed. */
    val routeId: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class SiteValues(
    val isEnabled: Boolean,
    val priority: Int,
    val minimumSeeders: Int,
    val ratio: Double? = null,
    val seedMinutes: Int? = null,
    /** Of whole seasons. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val packRatio: Double? = null,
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

/** Null when it isn't about a movie or show. */
internal fun ImportRecordRow.readTitle(): TitleRecord? =
    when (kind) {
        ImportRecordKind.MOVIE -> read<MovieRecord>()
        ImportRecordKind.SHOW -> read<ShowRecord>()
        else -> null
    }

/** For a movie or show that couldn't be taken over. */
internal fun PlannedRecord.withoutValues(problem: String): PlannedRecord {
    val present = checkNotNull(value)
    val value = if (kind == ImportRecordKind.SHOW) {
        json.encodeToString(json.decodeFromString<ShowRecord>(present).copy(values = null))
    } else {
        json.encodeToString(json.decodeFromString<MovieRecord>(present).copy(values = null))
    }
    return copy(localId = null, value = value, problem = problem)
}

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
    /** Whether it's new because the present one is used by another program as well. */
    val replacesShared: Boolean = false,
) {
    /** Movies and shows need it, even when it isn't selected. */
    val isNew: Boolean get() = localId != null && present == null
}

internal class PlannedNames(
    val item: ProgramPreviewItem,
    val present: LibraryImportRow?,
    val row: LibraryImportRow,
)

internal data class PlannedSite(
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

/** What a movie and a show have in common. */
internal interface PlannedTitle {
    val item: ProgramPreviewItem
    val kind: ImportRecordKind

    /** The TMDB id of a movie or the TheTVDB id of a show, 0 when the other program doesn't have it. */
    val remoteId: Int

    /** Null when it has to be added first. */
    val metadataId: MetadataId?
    val versionId: WantedVersionId

    /** What the server has of it at the moment. */
    val version: WantedVersionRow?
    val title: WantedTitleRow?

    /** What it has afterwards. Null when it can't be taken over, or isn't there anymore. */
    val target: TitleTarget?

    /** Those that are taken over and weren't yet. */
    val files: List<PlannedFile>

    /** Null to forget it. */
    val record: PlannedRecord?
    val fileRecords: List<PlannedRecord>
    val presentRecord: ImportRecordRow?
    val presentFileRecords: List<ImportRecordRow>

    val isTaken: Boolean get() = presentRecord?.readTitle()?.values != null

    val changedFileRecords: List<PlannedRecord>
        get() {
            val present = presentFileRecords.associateBy { it.remoteKey }
            return fileRecords.filterNot { it.isSame(present[it.remoteKey]) }
        }

    val outdatedFileRecords: List<ImportRecordRow>
        get() {
            val keys = fileRecords.mapTo(mutableSetOf()) { it.remoteKey }
            return presentFileRecords.filter { it.remoteKey !in keys }
        }

    /** Whether something is remembered that isn't stored yet. */
    val hasNewRecords: Boolean
        get() {
            val present = presentRecord
            val isNew = record.let { if (it == null) present != null else !it.isSame(present) }
            return isNew || changedFileRecords.isNotEmpty() || outdatedFileRecords.isNotEmpty()
        }

    /** What isn't selected is only remembered when there was nothing to decide. */
    val isAlwaysRemembered: Boolean
        get() = item.group == ProgramPreviewGroup.UNCHANGED || item.group == ProgramPreviewGroup.NOT_POSSIBLE
}

internal interface TitleTarget {
    val libraryId: LibraryId
    val folder: FolderOfTitle
    val profileId: QualityProfileId
    val isMonitored: Boolean
}

/** A video that the server knows, and what the other program knows of it. There can be many, so it only has what is needed. */
internal class PlannedFile(
    val linkId: MediaLinkId,
    val path: String,
    val sizeBytes: Long,
    /** The movie, or one or more episodes. */
    val titleIds: Set<MetadataId>,
    val release: ImportedRelease,
    val originalLanguage: String?,
    val importedAt: Instant?,
    val present: MediaLinkReleaseRow?,
    val record: PlannedRecord,
)

internal class PlannedMovie(
    override val item: ProgramPreviewItem,
    override val remoteId: Int,
    override val metadataId: MetadataId?,
    override val versionId: WantedVersionId,
    override val version: WantedVersionRow? = null,
    override val title: WantedTitleRow? = null,
    override val target: MovieTarget? = null,
    override val files: List<PlannedFile> = emptyList(),
    override val record: PlannedRecord? = null,
    override val fileRecords: List<PlannedRecord> = emptyList(),
    override val presentRecord: ImportRecordRow? = null,
    override val presentFileRecords: List<ImportRecordRow> = emptyList(),
) : PlannedTitle {
    override val kind: ImportRecordKind get() = ImportRecordKind.MOVIE
}

internal data class MovieTarget(
    override val libraryId: LibraryId,
    override val folder: FolderOfTitle,
    override val profileId: QualityProfileId,
    override val isMonitored: Boolean,
    val availability: TitleAvailability,
) : TitleTarget

internal class PlannedShow(
    override val item: ProgramPreviewItem,
    override val remoteId: Int,
    /** Null when nobody knows it, or it isn't needed. */
    val tmdbId: Int? = null,
    override val metadataId: MetadataId?,
    override val versionId: WantedVersionId,
    override val version: WantedVersionRow? = null,
    override val title: WantedTitleRow? = null,
    val choices: StoredChoices = StoredChoices(),
    /** See [List.fingerprint]. */
    val episodes: Int = 0,
    override val target: ShowTarget? = null,
    override val files: List<PlannedFile> = emptyList(),
    override val record: PlannedRecord? = null,
    override val fileRecords: List<PlannedRecord> = emptyList(),
    override val presentRecord: ImportRecordRow? = null,
    override val presentFileRecords: List<ImportRecordRow> = emptyList(),
    /** Of files that can be taken over. */
    val unknownSourceCount: Int = 0,
    /** Only of a show that has to be added first, as its episodes aren't known until then. */
    val details: SonarrShowDetails? = null,
) : PlannedTitle {
    override val kind: ImportRecordKind get() = ImportRecordKind.SHOW
}

internal data class ShowTarget(
    override val libraryId: LibraryId,
    override val folder: FolderOfTitle,
    override val profileId: QualityProfileId,
    override val isMonitored: Boolean,
    val numbering: ReleaseNumbering,
    /** Null when what is stored stays. */
    val monitoring: ShowMonitoring?,
    /** The one that the seasons of [monitoring] count in, empty for the usual one. */
    val episodeOrder: String,
) : TitleTarget

/** An episode of the server, in the order that is shown. */
internal class EpisodeInfo(
    val id: MetadataId,
    val showId: MetadataId,
    val season: Int?,
    val number: Int?,
    val title: String?,
    val remoteId: String?,
    val airsAt: Instant?,
)

/** Changes when episodes appear, disappear or move to another season. */
internal fun List<EpisodeInfo>.fingerprint(): Int = sortedBy { it.id.value }.map { Triple(it.id, it.season, it.number) }.hashCode()

internal class PlannedBlocked(
    val item: ProgramPreviewItem,
    /** By the TMDB ids of their movies, or TheTVDB ids of their shows. */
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
    /** Movies or shows. */
    val titles: List<PlannedTitle> = emptyList(),
    /** Compares shows again that had to be added first. */
    val showPlanner: ShowPlanner? = null,
    val blocked: PlannedBlocked? = null,
    /** Of problems with what the program doesn't have anymore. */
    val outdatedRecords: List<ImportRecordRow> = emptyList(),
    val ignoredCount: Int = 0,
    val warnings: List<String> = emptyList(),
) {
    val movies: List<PlannedMovie> = titles.filterIsInstance<PlannedMovie>()
    val shows: List<PlannedShow> = titles.filterIsInstance<PlannedShow>()
    val titleItems: List<ProgramPreviewItem> = titles.map { it.item }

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

/** @param usesGroups whole groups are only selected for movies and shows. */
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
        else -> (if (usesGroups) groups[group.name] else null) ?: item.isPreselected ?: group.isPreselected
    }
}
