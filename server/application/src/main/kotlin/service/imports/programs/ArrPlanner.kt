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

import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.decision.QualityTier
import anystream.acquisition.decision.toText
import anystream.acquisition.migration.ArrProfile
import anystream.acquisition.migration.ArrValues
import anystream.acquisition.migration.ConvertedProfile
import anystream.acquisition.migration.ImportedProfile
import anystream.acquisition.migration.ValueChange
import anystream.acquisition.migration.convert
import anystream.acquisition.migration.merge
import anystream.acquisition.migration.toCleanText
import anystream.acquisition.migration.toGroup
import anystream.acquisition.migration.toImported
import anystream.acquisition.wanted.toProfile
import anystream.db.LibraryImportDao
import anystream.json
import anystream.models.ColonStyle
import anystream.models.DownloadProtocol
import anystream.models.EpisodeStyle
import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.Library
import anystream.models.LibraryImportRow
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.api.FileNamePatterns
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramPreviewValue
import anystream.util.ObjectId
import kotlinx.serialization.encodeToString
import java.util.Locale

/** What a program has, for texts. */
internal val ImportProgram.titles: String get() = if (this == ImportProgram.SONARR) "shows" else "movies"

/** What a person has chosen for the import. */
internal class ImportChoices(
    val folders: List<ImportFolder>,
    /** By the ids of the program. */
    val profiles: Map<Int, QualityProfileId>,
    val isSame: Boolean?,
    /** By the ids of the program. */
    val sites: Map<Int, String> = emptyMap(),
)

/** What is known from the last import. */
internal class ImportRecords(
    rows: List<ImportRecordRow>,
) {
    private val byKind = rows.groupBy { it.kind }.mapValues { (_, all) -> all.associateBy { it.remoteKey } }

    val all: List<ImportRecordRow> get() = byKind.values.flatMap { it.values }

    fun find(
        kind: ImportRecordKind,
        key: Any,
    ): ImportRecordRow? = byKind[kind]?.get("$key")

    fun findAll(kind: ImportRecordKind): Map<String, ImportRecordRow> = byKind[kind].orEmpty()
}

/** Compares the profiles, names and blocked releases, which Radarr and Sonarr have alike. */
internal class ArrPlanner(
    private val program: ImportProgram,
    private val values: ArrValues,
    private val settings: ArrSettings,
    private val choices: ImportChoices,
    private val records: ImportRecords,
    /** The ids of profiles that the import of another program has created. */
    private val othersProfiles: Set<String>,
) {
    fun planProfiles(
        usedIds: Set<Int>,
        present: List<QualityProfileRow>,
    ): List<PlannedProfile> {
        val names = present.mapTo(mutableSetOf()) { it.name.lowercase() }
        return settings.profiles.filter { it.id in usedIds }.map { profile ->
            planProfile(profile, present) { name ->
                val numbered = generateSequence(2) { it + 1 }.map { "$name (${program.label} $it)" }
                (sequenceOf(name, "$name (${program.label})") + numbered).first { names.add(it.lowercase()) }
            }
        }
    }

    private fun planProfile(
        remote: ArrProfile,
        present: List<QualityProfileRow>,
        nameNew: (String) -> String,
    ): PlannedProfile {
        val converted = remote.convert(settings.waitMinutes, values)
        val row = records.find(ImportRecordKind.PROFILE, remote.id)
        val known = row?.read<ProfileRecord>()
        val taken = present.find { it.id.value == row?.localId }
        val chosen = present.find { it.id == choices.profiles[remote.id] }

        fun record(
            id: QualityProfileId?,
            value: ProfileRecord,
            problem: String? = converted.note,
        ) = PlannedRecord(ImportRecordKind.PROFILE, "${remote.id}", id?.value, json.encodeToString(value), problem)

        fun item(
            group: ProgramPreviewGroup,
            now: ConvertedProfile? = null,
            localName: String? = null,
            problem: String? = converted.note,
            changes: List<ProgramPreviewValue> = emptyList(),
        ) = ProgramPreviewItem(
            key = "profile:${remote.id}",
            kind = ImportRecordKind.PROFILE,
            group = group,
            title = localName ?: remote.name,
            values = changes.ifEmpty { now?.let(::describeAll).orEmpty() },
            problem = problem,
        )

        // The other program must not change with this one, so its own profile doesn't follow.
        val isSharedChanged = taken != null && known?.shared != null && converted.profile != null && converted.profile != known.shared
        if (chosen != null && (chosen.id != taken?.id || (known?.profile == null && !isSharedChanged))) {
            val shared = converted.profile?.takeIf { chosen.id.value in othersProfiles && it == chosen.toProfile().toImported() }
            // It can have been changed by the other program since.
            val value = ProfileRecord(remote.name, shared = shared ?: known?.shared?.takeIf { chosen.id == taken?.id })
            return PlannedProfile(null, remote.id, chosen.id, chosen, null, record(chosen.id, value, null))
        }
        val profile = converted.profile
        if (profile == null) {
            val problem = "It has no quality that AnyStream knows. Choose another profile for its ${program.titles}."
            val record = record(null, ProfileRecord(remote.name), problem)
            val item = item(ProgramPreviewGroup.NOT_POSSIBLE, problem = problem)
            return PlannedProfile(item, remote.id, null, null, null, record)
        }
        if (taken == null || isSharedChanged) {
            val id = QualityProfileId(ObjectId.next())
            val name = nameNew(remote.name)
            val group = if (row?.localId == null || isSharedChanged) ProgramPreviewGroup.NEW else ProgramPreviewGroup.REMOVED_HERE
            val record = record(id, ProfileRecord(remote.name, profile))
            val note = if (isSharedChanged) {
                val changed = "It was changed in ${program.label}. The present one stays as it is for others."
                listOfNotNull(changed, converted.note).joinToString(" ")
            } else {
                converted.note
            }
            return PlannedProfile(
                item = item(group, converted, name, note),
                remoteId = remote.id,
                localId = id,
                present = null,
                profile = profile.toProfile(id, name),
                record = record,
                replacesShared = isSharedChanged,
            )
        }
        // A person had chosen it, so it isn't changed.
        if (known?.profile == null) {
            val value = ProfileRecord(remote.name, shared = known?.shared)
            return PlannedProfile(null, remote.id, taken.id, taken, null, record(taken.id, value, null))
        }
        val own = taken.toProfile().toImported()
        val merged = merge(known.profile, profile, own)
        val group = listOf(merged.change).toGroup()
        val changes = if (group == ProgramPreviewGroup.UNCHANGED) emptyList() else describeChanges(profile, own)
        return PlannedProfile(
            item = item(group, converted, taken.name, changes = changes),
            remoteId = remote.id,
            localId = taken.id,
            present = taken,
            profile = merged.value.applyTo(taken.toProfile()).takeIf { merged.change == ValueChange.THERE },
            record = record(taken.id, ProfileRecord(remote.name, merged.known)),
        )
    }

    /** The profiles of Sonarr have no language. */
    private fun describeAll(profile: ConvertedProfile): List<ProgramPreviewValue> =
        listOfNotNull(
            ProgramPreviewValue("Qualities", describe(profile)),
            ProgramPreviewValue("Audio language", AudioLanguage.Original.describe()).takeIf { program == ImportProgram.SONARR },
        )

    /** @param problem why none of the [patterns] can be used. */
    suspend fun planNames(
        libraryImports: LibraryImportDao,
        libraries: List<Library>,
        patterns: FileNamePatterns,
        problem: String?,
        note: String? = null,
    ): List<PlannedNames> =
        libraries.map { library ->
            val present = libraryImports.find(library.id)
            val colonStyle = patterns.colonStyle ?: ColonStyle.SMART
            val base = present ?: LibraryImportRow(
                libraryId = library.id,
                titleFolderPattern = patterns.titleFolder,
                filePattern = patterns.file,
                colonStyle = colonStyle,
                episodeStyle = EpisodeStyle.PREFIXED_RANGE,
            )
            val common = base.copy(titleFolderPattern = patterns.titleFolder, filePattern = patterns.file, colonStyle = colonStyle)
            val row = if (program != ImportProgram.SONARR) {
                common
            } else {
                common.copy(
                    seasonFolderPattern = patterns.seasonFolder,
                    specialsFolderPattern = patterns.specialsFolder,
                    dailyFilePattern = patterns.dailyFile,
                    animeFilePattern = patterns.animeFile,
                    episodeStyle = patterns.episodeStyle ?: EpisodeStyle.PREFIXED_RANGE,
                )
            }
            val group = when {
                present == row -> ProgramPreviewGroup.UNCHANGED
                problem != null -> ProgramPreviewGroup.NOT_POSSIBLE
                present == null -> ProgramPreviewGroup.NEW
                else -> ProgramPreviewGroup.BOTH_CHANGED
            }
            val item = ProgramPreviewItem(
                key = "names:${library.id}",
                group = group,
                title = library.name,
                values = describeNames(row, present),
                problem = if (group == ProgramPreviewGroup.NOT_POSSIBLE) problem else note,
            )
            PlannedNames(item, present, row)
        }

    private fun describeNames(
        row: LibraryImportRow,
        present: LibraryImportRow?,
    ): List<ProgramPreviewValue> {
        fun value(
            name: String,
            read: (LibraryImportRow) -> String?,
        ) = read(row)?.let { ProgramPreviewValue(name, it.toCleanText(), present?.let(read)) }

        val common = listOfNotNull(value("Folder") { it.titleFolderPattern }, value("File") { it.filePattern })
        if (program != ImportProgram.SONARR) return common
        return common + listOfNotNull(
            value("Season folder") { it.seasonFolderPattern },
            value("Specials folder") { it.specialsFolderPattern },
            value("Daily episode") { it.dailyFilePattern },
            value("Anime episode") { it.animeFilePattern },
        )
    }

    /**
     * @param titles the TMDB or TheTVDB ids of the titles by those of the program.
     * @param possible those that have or get a version here.
     */
    fun planBlocked(
        blocked: List<ArrBlocked>,
        titles: Map<Int, Int>,
        possible: Set<Int>,
    ): PlannedBlocked? {
        val known = records.findAll(ImportRecordKind.BLOCKED_RELEASE)
        val all = blocked.mapNotNull { entry ->
            val title = titles[if (program == ImportProgram.SONARR) entry.seriesId else entry.movieId]
            val protocol = DownloadProtocol.entries.find { it.name.equals(entry.protocol, ignoreCase = true) }
            if (title == null || title !in possible || protocol == null || entry.sourceTitle.isEmpty()) {
                null
            } else {
                title to BlockedByProgram(entry.id, entry.sourceTitle, protocol, entry.date)
            }
        }
        if (all.isEmpty()) return null
        val new = all.filter { (_, entry) -> "${entry.id}" !in known }
        val item = ProgramPreviewItem(
            key = "blocked",
            kind = ImportRecordKind.BLOCKED_RELEASE,
            group = if (new.isEmpty()) ProgramPreviewGroup.UNCHANGED else ProgramPreviewGroup.NEW,
            title = "Blocked releases",
            values = listOf(ProgramPreviewValue("Releases", "${if (new.isEmpty()) all.size else new.size}")),
        )
        return PlannedBlocked(item, new.groupBy({ it.first }, { it.second }))
    }
}

private fun describe(profile: ConvertedProfile): String = profile.qualities.joinToString(", ") { it.joinToString(" / ") }

/** Only what differs. Both sides have the same names, as the program calls its qualities differently. */
private fun describeChanges(
    there: ImportedProfile,
    here: ImportedProfile,
): List<ProgramPreviewValue> =
    listOf<Pair<String, (ImportedProfile) -> String>>(
        "Qualities" to { profile -> profile.tiers.joinToString(", ") { it.describe() } },
        "Upgrade until" to { profile -> profile.targetTier?.let(profile.tiers::getOrNull)?.describe() ?: "Never" },
        "Audio language" to { it.audioLanguage.describe() },
        "Waiting time" to { "${it.waitMinutes} min" },
    ).mapNotNull { (name, describe) ->
        val value = describe(there)
        val present = describe(here)
        if (value == present) null else ProgramPreviewValue(name, value, present)
    }

private fun QualityTier.describe(): String = qualities.mapNotNull { it.toText() }.joinToString(" / ")

private fun AudioLanguage.describe(): String =
    when (this) {
        AudioLanguage.Original -> "Original"
        AudioLanguage.Any -> "Any"
        is AudioLanguage.Chosen -> Locale.of(code).getDisplayLanguage(Locale.ENGLISH)
    }
