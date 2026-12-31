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

import anystream.acquisition.migration.ArrValues
import anystream.acquisition.migration.RadarrNames
import anystream.acquisition.migration.SonarrNames
import anystream.acquisition.migration.areUsableForMovies
import anystream.acquisition.migration.findUnusableForShows
import anystream.acquisition.migration.looksLikeOtherProgram
import anystream.acquisition.migration.toPatterns
import anystream.acquisition.provider.ReleaseProviderFactory
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.acquisition.release.ReleaseParser
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.LibraryImportDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseProviderDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.ImportSourceRow
import anystream.models.MediaKind
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import anystream.service.imports.ImportException
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.nio.file.FileSystem
import kotlin.time.Clock

internal const val ONLY_ONE_RADARR = "Only one Radarr can be connected at the moment."
internal const val ONLY_ONE_SONARR = "Only one Sonarr can be connected at the moment."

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
    private val accounts: StoredReleaseProviders,
    private val shows: ShowLookup,
    private val fileSystem: FileSystem,
    private val clock: Clock,
) {
    private val parser = ReleaseParser(clock)

    /** Also when it has moved to another address, as there is only one Radarr and one Sonarr. */
    internal suspend fun findSource(
        program: ImportProgram,
        address: String,
    ): ImportSourceRow? =
        sources.find(program, address) ?: sources.findAll().find { program != ImportProgram.PROWLARR && it.program == program }

    /**
     * @param ids those of the program by the ones of its movies or shows, see [findMovieIds] and [findShowIds].
     * @return whether they are so different from the last import that it's probably another program.
     */
    internal suspend fun looksDifferent(
        source: ImportSourceRow,
        ids: Map<Int, Int>,
    ): Boolean = looksLikeOtherProgram(sources.findRecords(source.id).findKnownIds(), ids)

    /** The ids of the program by those of the movies or shows that were taken over. */
    private fun List<ImportRecordRow>.findKnownIds(): Map<Int, Int> =
        mapNotNull { row ->
            val id = row.readTitle()?.takeIf { it.values != null }?.id
            row.remoteKey.toIntOrNull()?.let { key -> id?.let { key to it } }
        }.toMap()

    /** What is needed before Sonarr is read, see [SonarrProgram.readAll]. */
    internal suspend fun findKnownShows(address: String): Set<Int> {
        val source = findSource(ImportProgram.SONARR, address) ?: return emptySet()
        return sources
            .findRecords(source.id)
            .filter { it.kind == ImportRecordKind.SHOW && it.read<ShowRecord>()?.values != null }
            .mapNotNullTo(mutableSetOf()) { it.remoteKey.toIntOrNull() }
    }

    /** The profiles that belong to another program. */
    private suspend fun findOthersProfiles(source: ImportSourceRow?): Set<String> =
        sources
            .findAll()
            .filter { it.id != source?.id }
            .flatMap { sources.findRecords(it.id) }
            .filter { it.kind == ImportRecordKind.PROFILE && it.read<ProfileRecord>()?.profile != null }
            .mapNotNullTo(mutableSetOf()) { it.localId }

    internal suspend fun plan(
        address: String,
        data: ProwlarrData,
        choices: ImportChoices,
    ): ImportPlan {
        val source = findSource(ImportProgram.PROWLARR, address)
        val records = source?.let { sources.findRecords(it.id) }.orEmpty()
        val sites = data.sites.map { it.toRemote(data.appProfiles) }
        val planner = planSites(ImportProgram.PROWLARR, records, choices)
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
        val (start, records) = start(ImportProgram.RADARR, address, data.settings, choices, data.movies.findMovieIds())
        if (start.asksIfSame) return start
        val known = data.movies.distinctBy { if (it.tmdbId > 0) it.tmdbId else -it.id }
        val (movies, ignored) = known.partition { movie ->
            movie.monitored || movie.hasAnyFile() || records.find(ImportRecordKind.MOVIE, movie.tmdbId)?.readTitle()?.values != null
        }
        onProgress("Comparing the profiles", 0, null)
        val usedProfiles = movies.mapTo(mutableSetOf()) { it.qualityProfileId }
        val comparison = compare(start, records, data.settings, choices, ArrValues.RADARR, MediaKind.MOVIE, usedProfiles)
        val planner = MoviePlanner(comparison.basics, metadata, wantedTitles, wantedItems, data.history, parser)
        return comparison.finish(
            planned = planner.plan(movies, onProgress),
            removed = planner.planRemoved(known.mapTo(mutableSetOf()) { "${it.tmdbId}" }),
            names = data.names.findUsable(),
            blocked = data.blocked,
            remoteIds = data.movies.associate { it.id to it.tmdbId },
            ignoredCount = ignored.size,
        )
    }

    /** @throws ImportException when it's another Sonarr. */
    internal suspend fun plan(
        address: String,
        data: SonarrData,
        choices: ImportChoices,
        onProgress: ProgramProgress,
    ): ImportPlan {
        val present = data.shows.map { it.show } + data.ignored
        val (start, records) = start(ImportProgram.SONARR, address, data.settings, choices, present.findShowIds())
        if (start.asksIfSame) return start
        onProgress("Comparing the profiles", 0, null)
        val usedProfiles = data.shows.mapTo(mutableSetOf()) { it.show.qualityProfileId }
        val comparison = compare(start, records, data.settings, choices, ArrValues.SONARR, MediaKind.TV, usedProfiles)
        val planner = ShowPlanner(comparison.basics, shows, data.history, parser, clock)
        return comparison.finish(
            planned = planner.plan(data.shows, onProgress),
            removed = planner.planRemoved(present.mapTo(mutableSetOf()) { "${it.tvdbId}" }),
            names = data.names.findUsable(),
            blocked = data.blocked,
            remoteIds = data.shows.associate { it.show.id to it.show.tvdbId },
            ignoredCount = data.ignored.size,
            showPlanner = planner,
        )
    }

    /** @param ids those of the program by the ones of its movies or shows. */
    private suspend fun start(
        program: ImportProgram,
        address: String,
        settings: ArrSettings,
        choices: ImportChoices,
        ids: Map<Int, Int>,
    ): Pair<ImportPlan, ImportRecords> {
        val source = findSource(program, address)
        val records = source?.let { sources.findRecords(it.id) }.orEmpty()
        // A second one can be a copy of the first one, with the same ids.
        val oldAddress = source?.address?.takeIf { it != address }
        val hasOtherTitles = looksLikeOtherProgram(records.findKnownIds(), ids)
        val isDifferent = oldAddress != null || hasOtherTitles
        if (isDifferent && choices.isSame == false) {
            throw ImportException(if (program == ImportProgram.SONARR) ONLY_ONE_SONARR else ONLY_ONE_RADARR)
        }
        val plan = ImportPlan(
            program = program,
            address = address,
            name = settings.status.instanceName?.ifEmpty { null } ?: program.label,
            version = settings.status.version,
            folders = choices.folders,
            source = source,
            asksIfSame = isDifferent && choices.isSame == null,
            warnings = listOfNotNull(
                oldAddress?.let { "${program.label} was at $it until now. The new address is $address." },
                "Many ${program.titles} are different from the last import.".takeIf { hasOtherTitles && choices.isSame == null },
            ),
        )
        return plan to ImportRecords(records)
    }

    /** What is the same for movies and shows, before they are compared themselves. */
    private class Comparison(
        val start: ImportPlan,
        val settings: ArrSettings,
        val values: ArrValues,
        val arr: ArrPlanner,
        val choices: ImportChoices,
        val libraries: TitleLibraries,
        val profiles: List<PlannedProfile>,
        val basics: PlannerBasics,
    )

    /** @param usedProfiles the ids of those that the titles have in the program. */
    private suspend fun compare(
        start: ImportPlan,
        records: ImportRecords,
        settings: ArrSettings,
        choices: ImportChoices,
        values: ArrValues,
        kind: MediaKind,
        usedProfiles: Set<Int>,
    ): Comparison {
        val arr = ArrPlanner(start.program, values, settings, choices, records, findOthersProfiles(start.source))
        val libraries = TitleLibraries.load(libraryDao, fileSystem, kind)
        val present = profiles.findAll()
        val planned = arr.planProfiles(usedProfiles, present)
        val basics = PlannerBasics(
            program = start.program,
            sourceId = start.source?.id,
            records = records,
            folders = TitleFolders(choices.folders, libraries, fileSystem),
            profiles = planned.associateBy { it.remoteId },
            // Titles can also have a profile that the program doesn't know.
            profileNames = present.associate { it.id to it.name } +
                planned.mapNotNull { profile -> profile.profile?.let { it.id to it.name } },
            store = store,
        )
        return Comparison(start, settings, values, arr, choices, libraries, planned, basics)
    }

    /**
     * @param planned the titles that the program has, and [removed] those that it doesn't have anymore.
     * @param remoteIds the TMDB or TheTVDB ids of the titles by those of the program.
     */
    private suspend fun Comparison.finish(
        planned: List<PlannedTitle>,
        removed: List<PlannedTitle>,
        names: RemoteNames,
        blocked: List<ArrBlocked>,
        remoteIds: Map<Int, Int>,
        ignoredCount: Int,
        showPlanner: ShowPlanner? = null,
    ): ImportPlan {
        val titles = planned + removed
        val libraryIds = planned.mapNotNullTo(mutableSetOf()) { it.target?.libraryId }
        val inUse = libraryIds.mapNotNull { libraries.libraries[it] }
        val sites = settings.sites.map { it.toRemote(values) }
        val sitePlanner = planSites(start.program, basics.records.all, choices)
        return ImportPlan(
            program = start.program,
            address = start.address,
            name = start.name,
            version = start.version,
            folders = start.folders,
            source = start.source,
            profiles = profiles,
            names = arr.planNames(libraryImports, inUse, names.patterns, names.problem, names.note),
            sites = sitePlanner.plan(sites),
            titles = titles.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.item.title }),
            showPlanner = showPlanner,
            blocked = arr.planBlocked(
                blocked = blocked,
                titles = remoteIds,
                // One that couldn't be added has nothing that they could be blocked for.
                possible = planned
                    .filter { it.target != null && (it.metadataId != null || it.presentRecord?.problem == null) }
                    .mapTo(mutableSetOf()) { it.remoteId },
            ),
            outdatedRecords = findOutdated(titles) + sitePlanner.findOutdated(sites),
            ignoredCount = ignoredCount,
            warnings = listOfNotNull(
                "${start.program.label} uses release profiles. They aren't imported.".takeIf { settings.hasReleaseProfiles },
            ),
        )
    }

    private suspend fun planSites(
        program: ImportProgram,
        records: List<ImportRecordRow>,
        choices: ImportChoices,
    ) = SitePlanner(program, factory, providers.findAll(), records, choices.sites) { row ->
        // One that can't be read is told elsewhere, and isn't turned off because of it.
        accounts.canSignIn(row, onlySearches = true) || accounts.areCredentialsUnreadable(row)
    }

    /** What was taken over isn't among them, except for what is gone on both sides. */
    private fun Comparison.findOutdated(titles: List<PlannedTitle>): List<ImportRecordRow> {
        val titleKeys = titles.mapNotNullTo(mutableSetOf()) { it.record?.remoteKey ?: it.presentRecord?.remoteKey }
        val fileKeys = titles.flatMapTo(mutableSetOf()) { title ->
            title.fileRecords.map { it.remoteKey } + title.presentFileRecords.map { it.remoteKey }
        }
        val profileKeys = settings.profiles.mapTo(mutableSetOf()) { "${it.id}" }
        return basics.records.all.filter { row ->
            when (row.kind) {
                ImportRecordKind.MOVIE, ImportRecordKind.SHOW -> row.remoteKey !in titleKeys
                ImportRecordKind.FILE -> row.remoteKey !in fileKeys
                ImportRecordKind.PROFILE -> row.localId == null && row.remoteKey !in profileKeys
                ImportRecordKind.SITE, ImportRecordKind.BLOCKED_RELEASE -> false
            }
        }
    }
}

/** How a program names files. */
private class RemoteNames(
    val patterns: FileNamePatterns,
    /** Why they can't be used. */
    val problem: String?,
    val note: String? = null,
)

private fun RadarrNames.findUsable(): RemoteNames {
    val patterns = toPatterns()
    val problem = when {
        !renameMovies -> "Radarr doesn't rename files, so there are no names to import."
        !patterns.areUsableForMovies() -> "AnyStream can't use these names. Choose others in the settings of the library."
        else -> null
    }
    return RemoteNames(patterns, problem)
}

private fun SonarrNames.findUsable(): RemoteNames {
    val patterns = toPatterns()
    val unusable = patterns.findUnusableForShows()
    val problem = when {
        !renameEpisodes -> {
            "Sonarr doesn't rename files, so there are no names to import."
        }

        unusable.isNotEmpty() -> {
            "AnyStream can't use the names for ${unusable.joinToString(", ") { it.describe() }}, so none of them are imported."
        }

        else -> {
            null
        }
    }
    val note = "Sonarr has its own replacement for colons. AnyStream uses the standard one.".takeIf { hasCustomColon }
    return RemoteNames(patterns, problem, note)
}

private fun FileNamePatternField.describe(): String =
    when (this) {
        FileNamePatternField.TITLE_FOLDER -> "the folder of a show"
        FileNamePatternField.FILE -> "episodes"
        FileNamePatternField.SEASON_FOLDER -> "the folder of a season"
        FileNamePatternField.SPECIALS_FOLDER -> "the folder of specials"
        FileNamePatternField.DAILY_FILE -> "daily episodes"
        FileNamePatternField.ANIME_FILE -> "episodes of anime"
    }
