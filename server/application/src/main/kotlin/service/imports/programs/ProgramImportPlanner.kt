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
import anystream.acquisition.migration.ConvertedProfile
import anystream.acquisition.migration.ImportedProfile
import anystream.acquisition.migration.RadarrFileInfo
import anystream.acquisition.migration.RadarrProfile
import anystream.acquisition.migration.ValueChange
import anystream.acquisition.migration.areUsableForMovies
import anystream.acquisition.migration.convert
import anystream.acquisition.migration.findRadarrLanguage
import anystream.acquisition.migration.looksLikeOtherProgram
import anystream.acquisition.migration.merge
import anystream.acquisition.migration.readRelease
import anystream.acquisition.migration.toCleanText
import anystream.acquisition.migration.toGroup
import anystream.acquisition.migration.toImported
import anystream.acquisition.migration.toPatterns
import anystream.acquisition.provider.ReleaseProviderFactory
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.wanted.toProfile
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseProviderDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.ColonStyle
import anystream.models.DownloadProtocol
import anystream.models.EpisodeStyle
import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.ImportSourceRow
import anystream.models.LibraryId
import anystream.models.LibraryImportRow
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.ReleaseOrigin
import anystream.models.TitleAvailability
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramPreviewValue
import anystream.service.imports.ImportException
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.encodeToString
import java.nio.file.FileSystem
import java.util.Locale
import kotlin.time.Clock

internal const val ONLY_ONE_RADARR = "Only one Radarr can be connected at the moment."
private const val IDS_AT_ONCE = 500

/** What a person has chosen for the import. */
internal class ImportChoices(
    val folders: List<ImportFolder>,
    val profiles: Map<Int, QualityProfileId>,
    val isSame: Boolean?,
)

/** Compares another program with the server. Doesn't change anything. */
@SingleIn(ServerScope::class)
@Inject
class ProgramImportPlanner(
    private val sources: ImportSourceDao,
    private val store: ProgramImportStore,
    private val libraryDao: LibraryDao,
    private val libraryImports: LibraryImportDao,
    private val metadata: MetadataDao,
    private val wantedTitles: WantedTitleDao,
    private val wantedItems: WantedItemDao,
    private val profiles: QualityProfileDao,
    private val providers: ReleaseProviderDao,
    private val factory: ReleaseProviderFactory,
    private val fileSystem: FileSystem,
    clock: Clock,
) {
    private val parser = ReleaseParser(clock)

    /** Also when it has moved to another address, as there is only one Radarr. */
    internal suspend fun findSource(
        program: ImportProgram,
        address: String,
    ): ImportSourceRow? =
        sources.find(program, address) ?: sources.findAll().find { program == ImportProgram.RADARR && it.program == program }

    /** @return whether the movies are so different from the last import that it's probably another program. */
    internal suspend fun looksDifferent(
        source: ImportSourceRow,
        movies: List<RadarrMovie>,
    ): Boolean = looksDifferent(sources.findRecords(source.id), movies)

    private fun looksDifferent(
        records: List<ImportRecordRow>,
        movies: List<RadarrMovie>,
    ): Boolean {
        val known = records
            .filter { it.kind == ImportRecordKind.MOVIE }
            .mapNotNull { row ->
                val movie = row.read<MovieRecord>()?.takeIf { it.values != null } ?: return@mapNotNull null
                row.remoteKey.toIntOrNull()?.let { it to movie.id }
            }.toMap()
        return looksLikeOtherProgram(known, movies.filter { it.tmdbId > 0 }.associate { it.tmdbId to it.id })
    }

    internal suspend fun plan(
        address: String,
        data: ProwlarrData,
    ): ImportPlan {
        val source = findSource(ImportProgram.PROWLARR, address)
        val records = source?.let { sources.findRecords(it.id) }.orEmpty()
        val sites = data.sites.map { it.toRemote(data.appProfiles) }
        val planner = SitePlanner(ImportProgram.PROWLARR, factory.descriptions, providers.findAll(), records)
        return ImportPlan(
            program = ImportProgram.PROWLARR,
            address = address,
            name = data.status.instanceName?.ifEmpty { null } ?: ImportProgram.PROWLARR.label,
            version = data.status.version,
            folders = emptyList(),
            source = source,
            sites = planner.plan(sites),
            outdatedRecords = planner.findOutdated(sites),
        )
    }

    /** @throws ImportException when it's another Radarr. */
    internal suspend fun plan(
        address: String,
        data: RadarrData,
        choices: ImportChoices,
        onProgress: ProgramProgress,
    ): ImportPlan {
        val source = findSource(ImportProgram.RADARR, address)
        val records = source?.let { sources.findRecords(it.id) }.orEmpty()
        // A second one can be a copy of the first one, with the same ids.
        val oldAddress = source?.address?.takeIf { it != address }
        val hasOtherMovies = looksDifferent(records, data.movies)
        val isDifferent = oldAddress != null || hasOtherMovies
        if (isDifferent && choices.isSame == false) throw ImportException(ONLY_ONE_RADARR)
        val plan = ImportPlan(
            program = ImportProgram.RADARR,
            address = address,
            name = data.status.instanceName?.ifEmpty { null } ?: ImportProgram.RADARR.label,
            version = data.status.version,
            folders = choices.folders,
            source = source,
            asksIfSame = isDifferent && choices.isSame == null,
            warnings = listOfNotNull(
                oldAddress?.let { "Radarr was at $it until now. The new address is $address." },
                "Many movies are different from the last import.".takeIf { hasOtherMovies && choices.isSame == null },
            ),
        )
        if (plan.asksIfSame) return plan
        return RadarrPlanner(plan, data, choices, records, onProgress).run()
    }

    private inner class RadarrPlanner(
        private val plan: ImportPlan,
        private val data: RadarrData,
        private val choices: ImportChoices,
        records: List<ImportRecordRow>,
        private val onProgress: ProgramProgress,
    ) {
        private val records = records.groupBy { it.kind }.mapValues { (_, rows) -> rows.associateBy { it.remoteKey } }

        suspend fun run(): ImportPlan {
            val known = data.movies.distinctBy { if (it.tmdbId > 0) it.tmdbId else -it.id }
            val (movies, ignored) = known.partition { it.monitored || it.hasFile() || findTaken(it) != null }
            onProgress("Comparing the profiles", 0, null)
            val libraries = TitleLibraries.load(libraryDao, fileSystem)
            val folders = TitleFolders(choices.folders, libraries, fileSystem)
            val presentProfiles = profiles.findAll()
            val plannedProfiles = planProfiles(movies.mapTo(mutableSetOf()) { it.qualityProfileId }, presentProfiles)
            // Movies can also have one that Radarr doesn't know.
            val profileNames = presentProfiles.associate { it.id to it.name } +
                plannedProfiles.mapNotNull { planned -> planned.profile?.let { it.id to it.name } }
            val moviePlanner = MoviePlanner(folders, plannedProfiles.associateBy { it.remoteId }, profileNames)
            val planned = movies.chunked(IDS_AT_ONCE).flatMapIndexed { index, chunk ->
                onProgress("Comparing the movies", index * IDS_AT_ONCE, movies.size)
                moviePlanner.plan(chunk)
            }
            val all = planned + moviePlanner.planRemoved(known.mapTo(mutableSetOf()) { "${it.tmdbId}" })
            val libraryIds = planned.mapNotNullTo(mutableSetOf()) { it.target?.libraryId }
            val sites = data.sites.map { it.toRemote() }
            val siteRecords = records[ImportRecordKind.SITE]?.values.orEmpty().toList()
            val sitePlanner = SitePlanner(ImportProgram.RADARR, factory.descriptions, providers.findAll(), siteRecords)
            return ImportPlan(
                program = plan.program,
                address = plan.address,
                name = plan.name,
                version = plan.version,
                folders = plan.folders,
                source = plan.source,
                profiles = plannedProfiles,
                names = planNames(libraries, libraryIds),
                sites = sitePlanner.plan(sites),
                titles = all.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.item.title }),
                blocked = planBlocked(planned),
                outdatedRecords = findOutdated(all) + sitePlanner.findOutdated(sites),
                ignoredCount = ignored.size,
                warnings = listOfNotNull(
                    "Radarr uses release profiles. They aren't imported.".takeIf { data.hasReleaseProfiles },
                ),
            )
        }

        /** What was taken over isn't among them, except for what is gone on both sides. */
        private fun findOutdated(movies: List<PlannedTitle>): List<ImportRecordRow> {
            val keys = movies.mapNotNullTo(mutableSetOf()) { it.record?.remoteKey ?: it.presentRecord?.remoteKey }
            val profileKeys = data.profiles.mapTo(mutableSetOf()) { "${it.id}" }
            return records.values.flatMap { it.values }.filter { row ->
                when (row.kind) {
                    ImportRecordKind.MOVIE, ImportRecordKind.FILE -> row.remoteKey !in keys
                    ImportRecordKind.PROFILE -> row.localId == null && row.remoteKey !in profileKeys
                    ImportRecordKind.SITE, ImportRecordKind.BLOCKED_RELEASE -> false
                }
            }
        }

        private fun find(
            kind: ImportRecordKind,
            key: Any,
        ): ImportRecordRow? = records[kind]?.get("$key")

        private fun findTaken(movie: RadarrMovie): MovieRecord? =
            find(ImportRecordKind.MOVIE, movie.tmdbId)?.read<MovieRecord>()?.takeIf { it.values != null }

        private fun planProfiles(
            usedIds: Set<Int>,
            present: List<QualityProfileRow>,
        ): List<PlannedProfile> {
            val names = present.mapTo(mutableSetOf()) { it.name.lowercase() }
            return data.profiles.filter { it.id in usedIds }.map { profile ->
                planProfile(profile, present) { name ->
                    val choices = sequenceOf(name, "$name (Radarr)") + generateSequence(2) { it + 1 }.map { "$name (Radarr $it)" }
                    choices.first { names.add(it.lowercase()) }
                }
            }
        }

        private fun planProfile(
            remote: RadarrProfile,
            present: List<QualityProfileRow>,
            nameNew: (String) -> String,
        ): PlannedProfile {
            val converted = remote.convert(data.waitMinutes)
            val row = find(ImportRecordKind.PROFILE, remote.id)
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
                values = changes.ifEmpty { now?.let { listOf(ProgramPreviewValue("Qualities", describe(it))) }.orEmpty() },
                problem = problem,
            )

            if (chosen != null && (chosen.id != taken?.id || known?.profile == null)) {
                return PlannedProfile(null, remote.id, chosen.id, chosen, null, record(chosen.id, ProfileRecord(remote.name), null))
            }
            val profile = converted.profile
            if (profile == null) {
                val problem = "It has no quality that AnyStream knows. Choose another profile for its movies."
                val record = record(null, ProfileRecord(remote.name), problem)
                val item = item(ProgramPreviewGroup.NOT_POSSIBLE, problem = problem)
                return PlannedProfile(item, remote.id, null, null, null, record)
            }
            if (taken == null) {
                val id = QualityProfileId(ObjectId.next())
                val name = nameNew(remote.name)
                val group = if (row?.localId == null) ProgramPreviewGroup.NEW else ProgramPreviewGroup.REMOVED_HERE
                val record = record(id, ProfileRecord(remote.name, profile))
                return PlannedProfile(item(group, converted, name), remote.id, id, null, profile.toProfile(id, name), record)
            }
            // A person had chosen it, so it isn't changed.
            if (known?.profile == null) {
                return PlannedProfile(null, remote.id, taken.id, taken, null, record(taken.id, ProfileRecord(remote.name), null))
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

        private suspend fun planNames(
            libraries: TitleLibraries,
            libraryIds: Set<LibraryId>,
        ): List<PlannedNames> {
            val names = data.names ?: return emptyList()
            val patterns = names.toPatterns()
            val problem = when {
                !names.renameMovies -> "Radarr doesn't rename files, so there are no names to import."
                !patterns.areUsableForMovies() -> "AnyStream can't use these names. Choose others in the settings of the library."
                else -> null
            }
            return libraryIds.mapNotNull { libraries.libraries[it] }.map { library ->
                val present = libraryImports.find(library.id)
                val colonStyle = patterns.colonStyle ?: ColonStyle.SMART
                val row = present?.copy(titleFolderPattern = patterns.titleFolder, filePattern = patterns.file, colonStyle = colonStyle)
                    ?: LibraryImportRow(
                        libraryId = library.id,
                        titleFolderPattern = patterns.titleFolder,
                        filePattern = patterns.file,
                        colonStyle = colonStyle,
                        episodeStyle = EpisodeStyle.PREFIXED_RANGE,
                    )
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
                    values = listOf(
                        ProgramPreviewValue("Folder", row.titleFolderPattern.toCleanText(), present?.titleFolderPattern),
                        ProgramPreviewValue("File", row.filePattern.toCleanText(), present?.filePattern),
                    ),
                    problem = problem.takeIf { group == ProgramPreviewGroup.NOT_POSSIBLE },
                )
                PlannedNames(item, present, row)
            }
        }

        private fun planBlocked(movies: List<PlannedTitle>): PlannedBlocked? {
            val byRemoteId = data.movies.associate { it.id to it.tmdbId }
            val known = records[ImportRecordKind.BLOCKED_RELEASE].orEmpty()
            // One that couldn't be added has nothing that they could be blocked for.
            val titles = movies
                .filter { it.target != null && (it.metadataId != null || it.presentRecord?.problem == null) }
                .mapTo(mutableSetOf()) { it.tmdbId }
            val all = data.blocked
                .filter { byRemoteId[it.movieId] in titles && it.sourceTitle.isNotEmpty() }
                .mapNotNull { blocked ->
                    val protocol = DownloadProtocol.entries.find { it.name.equals(blocked.protocol, ignoreCase = true) }
                    protocol?.let {
                        byRemoteId.getValue(blocked.movieId) to
                            BlockedByProgram(blocked.id, blocked.sourceTitle, it, blocked.date)
                    }
                }
            if (all.isEmpty()) return null
            val new = all.filter { (_, blocked) -> "${blocked.id}" !in known }
            val item = ProgramPreviewItem(
                key = "blocked",
                kind = ImportRecordKind.BLOCKED_RELEASE,
                group = if (new.isEmpty()) ProgramPreviewGroup.UNCHANGED else ProgramPreviewGroup.NEW,
                title = "Blocked releases",
                values = listOf(ProgramPreviewValue("Releases", "${if (new.isEmpty()) all.size else new.size}")),
            )
            return PlannedBlocked(item, new.groupBy({ it.first }, { it.second }))
        }

        private inner class MoviePlanner(
            private val folders: TitleFolders,
            private val profilesById: Map<Int, PlannedProfile>,
            private val profileNames: Map<QualityProfileId, String>,
        ) {
            suspend fun plan(movies: List<RadarrMovie>): List<PlannedTitle> {
                val titles = metadata
                    .findAllByTmdbIdsAndType(movies.map { it.tmdbId }.filter { it > 0 }, MediaType.MOVIE)
                    .sortedBy { it.createdAt }
                    .distinctBy { it.tmdbId }
                    .associateBy { it.tmdbId }
                val titleIds = titles.values.map { it.id }
                val wanted = wantedTitles.findAll(titleIds).associateBy { it.title.metadataId }
                val withChosenFile = wantedItems.findAll(titleIds).filter { it.keepsFile }.mapTo(mutableSetOf()) { it.versionId }
                val paths = movies
                    .mapNotNull { movie ->
                        movie.movieFile?.let { file -> folders.toServer(file.path)?.let { file.id to "$it" } }
                    }.toMap()
                val files = store.findFiles(paths.values.toSet())
                return movies.map { movie ->
                    val title = titles[movie.tmdbId]
                    val file = movie.movieFile?.let { paths[it.id] }?.let { files[it] }
                    plan(movie, title, wanted[title?.id], file, withChosenFile)
                }
            }

            private fun plan(
                movie: RadarrMovie,
                title: Metadata?,
                wanted: WantedTitle?,
                file: KnownFileRow?,
                withChosenFile: Set<WantedVersionId>,
            ): PlannedTitle {
                val row = find(ImportRecordKind.MOVIE, movie.tmdbId.takeIf { it > 0 } ?: "id-${movie.id}")
                val fileRow = find(ImportRecordKind.FILE, movie.tmdbId)
                val known = row?.read<MovieRecord>()?.values
                val place = folders.findPlace(movie.path)
                val profile = profilesById[movie.qualityProfileId]
                val problem = when {
                    movie.tmdbId <= 0 -> "Radarr has no TMDB id for it."
                    place == null -> "Its folder isn't in a library: ${movie.path.toCleanText()}"
                    profile == null -> "Radarr doesn't have its quality profile anymore."
                    profile.localId == null -> "None of the qualities of its profile are known. Choose another profile for it."
                    else -> null
                }
                if (problem != null || place == null || profile?.localId == null) {
                    return planImpossible(movie, title, row, fileRow, problem)
                }

                val taken = wanted?.versions?.find { it.id.value == row?.localId }
                val possible = wanted?.versions.orEmpty().filter { it.libraryId == place.libraryId }
                val version = taken
                    ?: possible.find { it.id == file?.release?.versionId }
                    ?: possible.singleOrNull()
                    ?: possible.findIn(place)
                if (version == null && possible.isNotEmpty()) {
                    val unclear = "It has several versions in AnyStream, and it isn't clear which one is in Radarr's folder."
                    return planImpossible(movie, title, row, fileRow, unclear)
                }
                val versionId = version?.id ?: WantedVersionId(ObjectId.next())
                val isInOtherLibrary = version != null && version.libraryId != place.libraryId
                // A profile that a person has deleted is no change in the other program.
                val isProfileGone = known != null && taken != null && known.remoteProfileId == movie.qualityProfileId && profile.isNew
                val remote = MovieValues(
                    isMonitored = movie.monitored,
                    availability = movie.findAvailability(),
                    remoteProfileId = movie.qualityProfileId,
                    profileId = if (isProfileGone) known.profileId else profile.localId,
                    folder = when {
                        !isInOtherLibrary -> FolderOfTitle(place.directoryId, place.folder)
                        known != null -> known.folder
                        else -> FolderOfTitle(version.directoryId, version.folder)
                    },
                )
                val merged = MergedMovie(known.takeIf { taken != null }, remote, version, wanted?.title?.availability)
                val fileProblem = findFileProblem(movie, title, file, isInOtherLibrary)
                    ?: file?.takeIf { it.release?.versionId != version?.id }?.let { findChoice(it, wanted, version, withChosenFile) }
                val fileRecord = movie.movieFile?.let { found ->
                    PlannedRecord(
                        kind = ImportRecordKind.FILE,
                        remoteKey = "${movie.tmdbId}",
                        localId = file
                            ?.link
                            ?.id
                            ?.value
                            .takeIf { fileProblem == null },
                        value = json.encodeToString(FileRecord(movie.title, found.id, found.size)),
                        problem = fileProblem,
                    )
                } ?: fileRecordWithoutDetails(movie)
                val hasNewFile = if (fileRecord == null) fileRow != null else !fileRecord.isSame(fileRow)
                val group = when {
                    known == null -> ProgramPreviewGroup.NEW
                    taken == null -> ProgramPreviewGroup.REMOVED_HERE
                    else -> (merged.changes + if (hasNewFile) ValueChange.THERE else ValueChange.NONE).toGroup()
                }
                return PlannedTitle(
                    item = ProgramPreviewItem(
                        key = "movie:${movie.tmdbId}",
                        kind = ImportRecordKind.MOVIE,
                        group = group,
                        title = movie.title,
                        year = movie.year.takeIf { it > 0 },
                        metadataId = title?.id,
                        fileName = movie.movieFile?.path?.let { splitPath(it).lastOrNull()?.toCleanText() },
                        values = merged.describe(profileNames, isFirst = known == null),
                        problem = fileProblem ?: "Radarr has it in another library now. It stays in this one.".takeIf { isInOtherLibrary },
                    ),
                    tmdbId = movie.tmdbId,
                    metadataId = title?.id,
                    versionId = versionId,
                    version = version,
                    title = wanted?.title,
                    target = merged.toTarget(version?.libraryId ?: place.libraryId),
                    file = file?.takeIf { fileProblem == null && hasNewFile && it.release?.origin != ReleaseOrigin.IMPORTED }?.let {
                        val remoteFile = checkNotNull(movie.movieFile)
                        PlannedFile(
                            link = it.link,
                            release = remoteFile.toInfo(data.downloadNames[remoteFile.id].orEmpty()).readRelease(parser),
                            originalLanguage = movie.originalLanguage?.let { language -> findRadarrLanguage(language.id) },
                            importedAt = remoteFile.dateAdded,
                            present = it.release,
                        )
                    },
                    record = PlannedRecord(
                        kind = ImportRecordKind.MOVIE,
                        remoteKey = "${movie.tmdbId}",
                        localId = versionId.value,
                        value = json.encodeToString(MovieRecord(movie.title, movie.year, movie.id, merged.known)),
                    ),
                    fileRecord = fileRecord,
                    presentRecord = row,
                    presentFileRecord = fileRow,
                )
            }

            /** Radarr says that there is a file, but not which. */
            private fun fileRecordWithoutDetails(movie: RadarrMovie): PlannedRecord? =
                if (!movie.hasFile()) {
                    null
                } else {
                    PlannedRecord(
                        kind = ImportRecordKind.FILE,
                        remoteKey = "${movie.tmdbId}",
                        localId = null,
                        value = json.encodeToString(FileRecord(movie.title, movie.movieFileId, 0)),
                        problem = "Radarr doesn't say which file it has.",
                    )
                }

            private fun findFileProblem(
                movie: RadarrMovie,
                title: Metadata?,
                file: KnownFileRow?,
                isInOtherLibrary: Boolean,
            ): String? {
                val remote = movie.movieFile ?: return null
                return when {
                    file == null || file.link.missingSince != null -> "AnyStream doesn't have its file. Scan the library and import again."
                    file.link.metadataId == null -> "AnyStream doesn't know yet which movie its file is."
                    file.link.metadataId != title?.id || title == null -> "Its file belongs to another movie in AnyStream."
                    file.link.sizeBytes != remote.size -> "Its file has another size than in Radarr. Scan the library and import again."
                    isInOtherLibrary -> "Its file is in another library than the movie."
                    else -> null
                }
            }

            /** Why a file isn't the one of the [version] for the server, as far as a person has decided that. */
            private fun findChoice(
                file: KnownFileRow,
                wanted: WantedTitle?,
                version: WantedVersionRow?,
                withChosenFile: Set<WantedVersionId>,
            ): String? {
                val owner = file.release?.versionId
                return when {
                    owner != null && wanted?.versions.orEmpty().any { it.id == owner } -> {
                        "Its file belongs to another version of the movie in AnyStream."
                    }

                    version?.id in withChosenFile -> {
                        "Another file was chosen for the movie in AnyStream."
                    }

                    else -> {
                        null
                    }
                }
            }

            /** What was taken over before stays known. */
            private fun planImpossible(
                movie: RadarrMovie,
                title: Metadata?,
                row: ImportRecordRow?,
                fileRow: ImportRecordRow?,
                problem: String?,
            ): PlannedTitle {
                val key = if (movie.tmdbId > 0) "${movie.tmdbId}" else "id-${movie.id}"
                val known = row?.read<MovieRecord>()?.values
                return PlannedTitle(
                    item = ProgramPreviewItem(
                        key = "movie:$key",
                        kind = ImportRecordKind.MOVIE,
                        group = ProgramPreviewGroup.NOT_POSSIBLE,
                        title = movie.title,
                        year = movie.year.takeIf { it > 0 },
                        metadataId = title?.id,
                        fileName = movie.movieFile?.path?.let { splitPath(it).lastOrNull()?.toCleanText() },
                        problem = problem,
                    ),
                    tmdbId = movie.tmdbId,
                    metadataId = title?.id,
                    versionId = WantedVersionId(row?.localId.orEmpty()),
                    version = null,
                    title = null,
                    target = null,
                    file = null,
                    record = PlannedRecord(
                        kind = ImportRecordKind.MOVIE,
                        remoteKey = key,
                        localId = row?.localId,
                        value = json.encodeToString(MovieRecord(movie.title, movie.year, movie.id, known)),
                        problem = problem,
                    ),
                    fileRecord = fileRow?.let { PlannedRecord(it.kind, it.remoteKey, it.localId, it.value, it.problem) },
                    presentRecord = row,
                    presentFileRecord = fileRow,
                )
            }

            /** Those that Radarr doesn't have anymore and the server still has. */
            suspend fun planRemoved(present: Set<String>): List<PlannedTitle> {
                val removed = records[ImportRecordKind.MOVIE].orEmpty().filterKeys { it !in present }.values
                val versions = store.findVersions(removed.mapNotNull { it.localId })
                return removed.mapNotNull { row ->
                    val movie = row.read<MovieRecord>()?.takeIf { it.values != null } ?: return@mapNotNull null
                    val version = versions[row.localId] ?: return@mapNotNull null
                    PlannedTitle(
                        item = ProgramPreviewItem(
                            key = "movie:${row.remoteKey}",
                            kind = ImportRecordKind.MOVIE,
                            group = ProgramPreviewGroup.REMOVED_THERE,
                            title = movie.title,
                            year = movie.year.takeIf { it > 0 },
                            metadataId = version.metadataId,
                            values = listOf(ProgramPreviewValue("Monitored", "No", if (version.isMonitored == true) "Yes" else "No")),
                        ),
                        tmdbId = row.remoteKey.toIntOrNull() ?: 0,
                        metadataId = version.metadataId,
                        versionId = version.id,
                        version = version,
                        title = null,
                        target = null,
                        file = null,
                        record = null,
                        fileRecord = null,
                        presentRecord = row,
                        presentFileRecord = find(ImportRecordKind.FILE, row.remoteKey),
                    )
                }
            }
        }
    }
}

/** @param known null when it wasn't taken over from there. What a present version has then stays. */
private class MergedMovie(
    known: MovieValues?,
    private val remote: MovieValues,
    private val version: WantedVersionRow?,
    titleAvailability: TitleAvailability?,
) {
    // It's the same for all versions of a movie.
    private val present = version?.let {
        MovieValues(
            isMonitored = it.isMonitored == true,
            availability = titleAvailability ?: TitleAvailability.DIGITAL_OR_DISC,
            remoteProfileId = remote.remoteProfileId,
            profileId = it.qualityProfileId,
            folder = FolderOfTitle(it.directoryId, it.folder),
        )
    } ?: remote.copy(availability = titleAvailability ?: remote.availability)
    private val base = known ?: remote

    private val isMonitored = merge(base.isMonitored, remote.isMonitored, present.isMonitored)
    private val availability = merge(base.availability, remote.availability, present.availability)
    private val profileId = merge(base.profileId, remote.profileId, present.profileId)
    private val folder = merge(base.folder, remote.folder, present.folder)

    val changes: List<ValueChange> = listOf(isMonitored.change, availability.change, profileId.change, folder.change)

    val known = MovieValues(
        isMonitored = isMonitored.known,
        availability = availability.known,
        remoteProfileId = if (profileId.change == ValueChange.BOTH) base.remoteProfileId else remote.remoteProfileId,
        profileId = profileId.known,
        folder = folder.known,
    )

    fun toTarget(libraryId: LibraryId) = TitleTarget(libraryId, folder.value, profileId.value, isMonitored.value, availability.value)

    /** Everything at first, later only what differs. What the server has stays at first, whatever the other program says. */
    fun describe(
        profileNames: Map<QualityProfileId, String>,
        isFirst: Boolean,
    ): List<ProgramPreviewValue> {
        fun <T> value(
            name: String,
            change: ValueChange,
            show: (MovieValues) -> T,
        ): ProgramPreviewValue? {
            val there = "${show(remote)}"
            val here = version?.let { "${show(present)}" }
            return when {
                isFirst && here != null && here != there -> ProgramPreviewValue(name, "$here (stays, $there in Radarr)")
                isFirst || change == ValueChange.THERE || change == ValueChange.BOTH -> ProgramPreviewValue(name, there, here)
                else -> null
            }
        }
        return listOfNotNull(
            value("Monitored", isMonitored.change) { if (it.isMonitored) "Yes" else "No" },
            value("Quality profile", profileId.change) { profileNames[it.profileId] ?: "Another one" },
            value("Search from", availability.change) { it.availability.describe() },
            value("Folder", folder.change) {
                it.folder.name
                    .orEmpty()
                    .toCleanText()
            }?.takeUnless {
                (it.value.isEmpty() && it.present.isNullOrEmpty()) ||
                    (isFirst && version != null && present.folder.name == null)
            },
        )
    }
}

/** The version whose folder says the most about the [place]. Null when there is none, or several say the same. */
private fun List<WantedVersionRow>.findIn(place: TitlePlace): WantedVersionRow? =
    filter { it.directoryId in setOf(null, place.directoryId) && it.folder in setOf(null, place.folder) }
        .groupBy { listOfNotNull(it.directoryId, it.folder).size }
        .maxByOrNull { it.key }
        ?.value
        ?.singleOrNull()

private fun TitleAvailability.describe(): String =
    when (this) {
        TitleAvailability.DIGITAL_OR_DISC -> "Digital or disc release"
        TitleAvailability.CINEMA -> "Cinema release"
        TitleAvailability.ANY_TIME -> "Any time"
    }

private fun describe(profile: ConvertedProfile): String = profile.qualities.joinToString(", ") { it.joinToString(" / ") }

/** Only what differs. Both sides have the same names, as Radarr calls its qualities differently. */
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

private fun RadarrMovie.hasFile(): Boolean = hasFile || movieFileId > 0 || movieFile != null

private fun RadarrMovie.findAvailability(): TitleAvailability =
    when (minimumAvailability.lowercase()) {
        "incinemas" -> TitleAvailability.CINEMA
        "announced", "tba" -> TitleAvailability.ANY_TIME
        else -> TitleAvailability.DIGITAL_OR_DISC
    }

private fun RadarrMovieFile.toInfo(downloadNames: List<String>) =
    RadarrFileInfo(
        sceneName = sceneName?.ifEmpty { null },
        downloadNames = downloadNames,
        // The file comes first, and Windows has other separators.
        originalNames = originalFilePath
            .orEmpty()
            .split('/', '\\')
            .filter { it.isNotBlank() }
            .takeLast(2)
            .reversed(),
        fileName = splitPath(path).lastOrNull().orEmpty(),
        quality = quality,
        edition = edition,
        releaseGroup = releaseGroup,
    )
