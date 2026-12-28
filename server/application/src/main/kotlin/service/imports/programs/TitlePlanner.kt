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

import anystream.acquisition.migration.ValueChange
import anystream.acquisition.migration.toCleanText
import anystream.acquisition.migration.toGroup
import anystream.db.WantedTitle
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.ImportSourceId
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramPreviewValue

/** What movies and shows are compared with. */
internal class PlannerBasics(
    val program: ImportProgram,
    val sourceId: ImportSourceId?,
    val records: ImportRecords,
    val folders: TitleFolders,
    /** By the ids of the program. */
    val profiles: Map<Int, PlannedProfile>,
    val profileNames: Map<QualityProfileId, String>,
    val store: ProgramImportStore,
)

/** A movie or show of the other program. */
internal class TitleThere(
    /** Of its record. */
    val key: String,
    val id: Int,
    val title: String,
    val year: Int,
    val path: String,
    val isMonitored: Boolean,
    val profileId: Int,
)

/** The version that a title of the program is here. */
internal class VersionHere(
    /** The one that was taken over, when it's still there. */
    val taken: WantedVersionRow?,
    /** Null when a new one is needed. */
    val version: WantedVersionRow?,
    val isInOtherLibrary: Boolean,
    /** Why nobody can say which one it is. */
    val problem: String? = null,
)

/**
 * What comparing movies and shows with the server has in common. Doesn't change anything.
 *
 * @param titleName what a title is, for texts.
 * @param itemName what a file is, for texts.
 */
internal abstract class TitlePlanner<T : PlannedTitle>(
    protected val basics: PlannerBasics,
    private val kind: ImportRecordKind,
    private val titleName: String,
    private val itemName: String,
) {
    protected val records = basics.records
    private val program = basics.program.label
    private val fileRecords = records.findAll(ImportRecordKind.FILE).values.groupBy { it.remoteKey.substringBefore(':') }

    protected val unknownFile = "$program doesn't say which file it has."
    protected val otherLibrary = "$program has it in another library now. It stays in this one."

    /** One that is only remembered, or that isn't monitored anymore. */
    protected abstract fun createUntaken(
        remoteId: Int,
        item: ProgramPreviewItem,
        version: WantedVersionRow?,
        versionId: WantedVersionId,
        record: PlannedRecord?,
        fileRecords: List<PlannedRecord>,
        presentRecord: ImportRecordRow?,
        presentFileRecords: List<ImportRecordRow>,
    ): T

    /** The value of a record that keeps what was [known] before. */
    protected abstract fun createValue(
        there: TitleThere,
        known: TitleRecord?,
    ): String

    protected fun findRecord(there: TitleThere): ImportRecordRow? = records.find(kind, there.key)

    protected fun findFileRecords(there: TitleThere): List<ImportRecordRow> = fileRecords[there.key].orEmpty()

    protected fun createItem(
        there: TitleThere,
        group: ProgramPreviewGroup,
        metadataId: MetadataId?,
        values: List<ProgramPreviewValue> = emptyList(),
        problem: String? = null,
        fileName: String? = null,
        notes: List<String> = emptyList(),
        noteCount: Int = 0,
        isPreselected: Boolean? = null,
    ) = ProgramPreviewItem(
        key = "$titleName:${there.key}",
        kind = kind,
        group = group,
        title = there.title,
        year = there.year.takeIf { it > 0 },
        metadataId = metadataId,
        fileName = fileName,
        values = values,
        problem = problem,
        notes = notes,
        noteCount = noteCount,
        isPreselected = isPreselected,
    )

    /** Why it can't be taken over, whatever the server has of it. */
    protected fun findProblem(
        there: TitleThere,
        place: TitlePlace?,
    ): String? {
        val profile = basics.profiles[there.profileId]
        return when {
            place == null -> "Its folder isn't in a library: ${there.path.toCleanText()}"
            profile == null -> "$program doesn't have its quality profile anymore."
            profile.localId == null -> "None of the qualities of its profile are known. Choose another profile for it."
            else -> null
        }
    }

    /** @param owners the versions that the files of the program belong to here. */
    protected fun findVersion(
        there: TitleThere,
        place: TitlePlace,
        wanted: WantedTitle?,
        owners: Set<WantedVersionId>,
    ): VersionHere {
        val taken = wanted?.versions?.find { it.id.value == findRecord(there)?.localId }
        val possible = wanted?.versions.orEmpty().filter { it.libraryId == place.libraryId }
        val version = taken
            ?: possible.singleOrNull { it.id in owners }
            ?: possible.singleOrNull()
            ?: possible.findIn(place)
        val isUnclear = version == null && possible.isNotEmpty()
        return VersionHere(
            taken = taken,
            version = version,
            isInOtherLibrary = version != null && version.libraryId != place.libraryId,
            problem = "It has several versions in AnyStream, and it isn't clear which one is in $program's folder.".takeIf { isUnclear },
        )
    }

    /** Only when there is no [findProblem]. @param known what the program said about it at the last import. */
    protected fun merge(
        there: TitleThere,
        place: TitlePlace,
        here: VersionHere,
        known: TitleValues?,
    ): MergedTitle {
        val profile = basics.profiles.getValue(there.profileId)
        // A profile that a person has deleted is no change in the other program.
        val isProfileGone = known != null && here.taken != null && known.remoteProfileId == there.profileId &&
            profile.isNew && !profile.replacesShared
        val version = here.version
        val remote = TitleState(
            isMonitored = there.isMonitored,
            profileId = if (isProfileGone) known.profileId else checkNotNull(profile.localId),
            folder = when {
                version == null || !here.isInOtherLibrary -> FolderOfTitle(place.directoryId, place.folder)
                known != null -> known.folder
                else -> FolderOfTitle(version.directoryId, version.folder)
            },
        )
        return MergedTitle(known.takeIf { here.taken != null }, there.profileId, remote, version)
    }

    protected fun findGroup(
        known: TitleValues?,
        here: VersionHere,
        changes: List<ValueChange>,
    ): ProgramPreviewGroup =
        when {
            known == null -> ProgramPreviewGroup.NEW
            here.taken == null -> ProgramPreviewGroup.REMOVED_HERE
            else -> changes.toGroup()
        }

    /**
     * What changes of a title that the server takes care of itself could be downloaded right away. So a person has to choose them.
     */
    protected fun isPreselected(
        group: ProgramPreviewGroup,
        version: WantedVersionRow?,
    ): Boolean? = false.takeIf { group == ProgramPreviewGroup.CHANGED && version != null && version.managedBy != basics.sourceId }

    /**
     * Why the server can't say that a file is the one of the program.
     *
     * @param size the one in the program.
     * @param owner the movie or show that the [file] belongs to.
     * @param titleId the one that it should belong to.
     */
    protected fun findFileProblem(
        file: KnownFileRow?,
        size: Long,
        owner: MetadataId?,
        titleId: MetadataId?,
        here: VersionHere,
    ): String? =
        when {
            file == null || file.link.missingSince != null -> "AnyStream doesn't have its file. Scan the library and import again."
            file.link.metadataId == null -> "AnyStream doesn't know yet which $itemName its file is."
            owner != titleId || titleId == null -> "Its file belongs to another $titleName in AnyStream."
            file.link.sizeBytes != size -> "Its file has another size than in $program. Scan the library and import again."
            here.isInOtherLibrary -> "Its file is in another library than the $titleName."
            else -> null
        }

    /**
     * Why a file isn't the one of the [version] for the server, as far as a person has decided that.
     *
     * @param chosenFor for what a person has chosen another file, null when nobody has.
     */
    protected fun findChoice(
        file: KnownFileRow?,
        version: WantedVersionRow?,
        wanted: WantedTitle?,
        chosenFor: String?,
    ): String? {
        val owner = file?.release?.versionId
        return when {
            file == null || owner == version?.id -> null
            wanted?.versions.orEmpty().any { it.id == owner } -> "Its file belongs to another version of the $titleName in AnyStream."
            chosenFor != null -> "Another file was chosen for $chosenFor in AnyStream."
            else -> null
        }
    }

    /** What was taken over before stays known. */
    protected fun planImpossible(
        there: TitleThere,
        metadataId: MetadataId?,
        problem: String?,
        fileName: String? = null,
    ): T {
        val row = findRecord(there)
        val present = findFileRecords(there)
        return createUntaken(
            remoteId = there.key.toIntOrNull() ?: 0,
            item = createItem(there, ProgramPreviewGroup.NOT_POSSIBLE, metadataId, problem = problem, fileName = fileName),
            version = null,
            versionId = WantedVersionId(row?.localId.orEmpty()),
            record = PlannedRecord(kind, there.key, row?.localId, createValue(there, row?.readTitle()), problem),
            fileRecords = present.map { PlannedRecord(it.kind, it.remoteKey, it.localId, it.value, it.problem) },
            presentRecord = row,
            presentFileRecords = present,
        )
    }

    /** Those that the program doesn't have anymore and the server still has. @param present the keys of what the program has. */
    suspend fun planRemoved(present: Set<String>): List<T> {
        val removed = records.findAll(kind).filterKeys { it !in present }.values
        val versions = basics.store.findVersions(removed.mapNotNull { it.localId })
        return removed.mapNotNull { row ->
            val title = row.readTitle()?.takeIf { it.values != null } ?: return@mapNotNull null
            val version = versions[row.localId] ?: return@mapNotNull null
            createUntaken(
                remoteId = row.remoteKey.toIntOrNull() ?: 0,
                item = ProgramPreviewItem(
                    key = "$titleName:${row.remoteKey}",
                    kind = kind,
                    group = ProgramPreviewGroup.REMOVED_THERE,
                    title = title.title,
                    year = title.year.takeIf { it > 0 },
                    metadataId = version.metadataId,
                    values = listOf(ProgramPreviewValue("Monitored", "No", if (version.isMonitored == true) "Yes" else "No")),
                ),
                version = version,
                versionId = version.id,
                record = null,
                fileRecords = emptyList(),
                presentRecord = row,
                presentFileRecords = fileRecords[row.remoteKey].orEmpty(),
            )
        }
    }
}

/** The version whose folder says the most about the [place]. Null when there is none, or several say the same. */
private fun List<WantedVersionRow>.findIn(place: TitlePlace): WantedVersionRow? =
    filter { it.directoryId in setOf(null, place.directoryId) && it.folder in setOf(null, place.folder) }
        .groupBy { listOfNotNull(it.directoryId, it.folder).size }
        .maxByOrNull { it.key }
        ?.value
        ?.singleOrNull()
