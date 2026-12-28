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

import anystream.acquisition.migration.ArrFileInfo
import anystream.acquisition.migration.ArrValues
import anystream.acquisition.migration.ValueChange
import anystream.acquisition.migration.readRelease
import anystream.acquisition.migration.toCleanText
import anystream.acquisition.release.ReleaseParser
import anystream.db.MetadataDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.json
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordRow
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.ReleaseOrigin
import anystream.models.TitleAvailability
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.ProgramPreviewItem
import anystream.util.ObjectId
import kotlinx.serialization.encodeToString

private const val IDS_AT_ONCE = 500

/** What the server has of a movie. */
private class MovieHere(
    val title: Metadata?,
    val wanted: WantedTitle?,
    /** The one of the program. */
    val file: KnownFileRow?,
    /** The versions for which a person has chosen a file. */
    val withChosenFile: Set<WantedVersionId>,
)

/** Compares movies with the server. Doesn't change anything. */
internal class MoviePlanner(
    basics: PlannerBasics,
    private val metadata: MetadataDao,
    private val wantedTitles: WantedTitleDao,
    private val wantedItems: WantedItemDao,
    private val history: RadarrHistory,
    private val parser: ReleaseParser,
) : TitlePlanner<PlannedMovie>(basics, ImportRecordKind.MOVIE, titleName = "movie", itemName = "movie") {
    suspend fun plan(
        movies: List<RadarrMovie>,
        onProgress: ProgramProgress,
    ): List<PlannedMovie> =
        movies.chunked(IDS_AT_ONCE).flatMapIndexed { index, chunk ->
            onProgress("Comparing the movies", index * IDS_AT_ONCE, movies.size)
            plan(chunk)
        }

    private suspend fun plan(movies: List<RadarrMovie>): List<PlannedMovie> {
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
                movie.movieFile?.let { file -> basics.folders.toServer(file.path)?.let { file.id to "$it" } }
            }.toMap()
        val files = basics.store.findFiles(paths.values.toSet())
        return movies.map { movie ->
            val title = titles[movie.tmdbId]
            val file = movie.movieFile?.let { paths[it.id] }?.let { files[it] }
            plan(movie, MovieHere(title, wanted[title?.id], file, withChosenFile))
        }
    }

    private fun plan(
        movie: RadarrMovie,
        here: MovieHere,
    ): PlannedMovie {
        val there = movie.toTitle()
        val id = here.title?.id
        val wanted = here.wanted
        val file = here.file
        val fileName = movie.movieFile?.path?.let { splitPath(it).lastOrNull()?.toCleanText() }
        val place = basics.folders.findPlace(movie.path)
        val problem = if (movie.tmdbId <= 0) "Radarr has no TMDB id for it." else findProblem(there, place)
        if (problem != null || place == null) return planImpossible(there, id, problem, fileName)

        val found = findVersion(there, place, wanted, setOfNotNull(file?.release?.versionId))
        if (found.problem != null) return planImpossible(there, id, found.problem, fileName)
        val row = findRecord(there)
        val known = row?.read<MovieRecord>()?.values
        val version = found.version
        val merged = MergedMovie(
            known = known.takeIf { found.taken != null },
            title = merge(there, place, found, known),
            remote = movie.findAvailability(),
            present = wanted?.title?.availability,
        )
        val presentFileRecords = findFileRecords(there)
        val fileRow = presentFileRecords.singleOrNull()
        val fileProblem = findFileProblem(movie, here, found)
        val fileRecord = createFileRecord(movie, file, fileProblem, fileRow)
        val hasNewFile = if (fileRecord == null) fileRow != null else !fileRecord.isSame(fileRow)
        val group = findGroup(known, found, merged.changes + if (hasNewFile) ValueChange.THERE else ValueChange.NONE)
        val versionId = version?.id ?: WantedVersionId(ObjectId.next())
        val isFileTaken = fileProblem == null && hasNewFile && file?.release?.origin != ReleaseOrigin.IMPORTED
        return PlannedMovie(
            item = createItem(
                there = there,
                group = group,
                metadataId = id,
                values = merged.describe(ValueTexts(basics.program, isFirst = known == null), basics.profileNames),
                problem = fileProblem ?: otherLibrary.takeIf { found.isInOtherLibrary },
                fileName = fileName,
                isPreselected = isPreselected(group, version),
            ),
            remoteId = movie.tmdbId,
            metadataId = id,
            versionId = versionId,
            version = version,
            title = wanted?.title,
            target = merged.toTarget(version?.libraryId ?: place.libraryId),
            files = if (isFileTaken && file != null && fileRecord != null) listOf(createFile(movie, file, fileRecord)) else emptyList(),
            record = PlannedRecord(
                kind = ImportRecordKind.MOVIE,
                remoteKey = there.key,
                localId = versionId.value,
                value = json.encodeToString(MovieRecord(movie.title, movie.year, movie.id, merged.toKnown())),
            ),
            fileRecords = listOfNotNull(fileRecord),
            presentRecord = row,
            presentFileRecords = presentFileRecords,
        )
    }

    private fun findFileProblem(
        movie: RadarrMovie,
        here: MovieHere,
        found: VersionHere,
    ): String? {
        val size = movie.movieFile?.size ?: return null
        val chosenFor = "the movie".takeIf { found.version?.id in here.withChosenFile }
        return findFileProblem(here.file, size, here.file?.link?.metadataId, here.title?.id, found)
            ?: findChoice(here.file, found.version, here.wanted, chosenFor)
    }

    private fun createFile(
        movie: RadarrMovie,
        file: KnownFileRow,
        record: PlannedRecord,
    ): PlannedFile {
        val remote = checkNotNull(movie.movieFile)
        val downloadNames = history.downloadNames[remote.id].orEmpty()
        return PlannedFile(
            linkId = file.link.id,
            path = checkNotNull(file.link.filePath),
            sizeBytes = remote.size,
            titleIds = setOfNotNull(file.link.metadataId),
            release = remote.toInfo(downloadNames).readRelease(parser, ArrValues.RADARR),
            originalLanguage = movie.originalLanguage?.let { language -> ArrValues.RADARR.findLanguage(language.id) },
            importedAt = remote.dateAdded,
            present = file.release,
            record = record,
        )
    }

    private fun createFileRecord(
        movie: RadarrMovie,
        file: KnownFileRow?,
        problem: String?,
        present: ImportRecordRow?,
    ): PlannedRecord? {
        val remote = movie.movieFile

        fun record(
            value: FileRecord,
            problem: String? = null,
            linkId: String? = null,
        ) = PlannedRecord(ImportRecordKind.FILE, "${movie.tmdbId}", linkId, json.encodeToString(value), problem)

        return when {
            remote != null -> {
                val linkId = file?.link?.id?.value
                record(FileRecord(movie.title, remote.id, remote.size), problem, linkId.takeIf { problem == null })
            }

            // Radarr says that there is a file, but not which.
            movie.hasAnyFile() -> {
                record(FileRecord(movie.title, movie.movieFileId, 0), unknownFile)
            }

            // Once somebody has deleted its file there, it stays deleted, also when Radarr has forgotten its history.
            movie.id in history.deletedMovies || present?.read<FileRecord>()?.isDeleted == true -> {
                record(FileRecord(movie.title, id = 0, sizeBytes = 0, isDeleted = true))
            }

            else -> {
                null
            }
        }
    }

    override fun createUntaken(
        remoteId: Int,
        item: ProgramPreviewItem,
        version: WantedVersionRow?,
        versionId: WantedVersionId,
        record: PlannedRecord?,
        fileRecords: List<PlannedRecord>,
        presentRecord: ImportRecordRow?,
        presentFileRecords: List<ImportRecordRow>,
    ) = PlannedMovie(
        item = item,
        remoteId = remoteId,
        metadataId = item.metadataId,
        versionId = versionId,
        version = version,
        record = record,
        fileRecords = fileRecords,
        presentRecord = presentRecord,
        presentFileRecords = presentFileRecords,
    )

    override fun createValue(
        there: TitleThere,
        known: TitleRecord?,
    ): String = json.encodeToString(MovieRecord(there.title, there.year, there.id, (known as? MovieRecord)?.values))
}

private fun RadarrMovie.toTitle() =
    TitleThere(
        key = if (tmdbId > 0) "$tmdbId" else "id-$id",
        id = id,
        title = title,
        year = year,
        path = path,
        isMonitored = monitored,
        profileId = qualityProfileId,
    )

private fun RadarrMovie.findAvailability(): TitleAvailability =
    when (minimumAvailability.lowercase()) {
        "incinemas" -> TitleAvailability.CINEMA
        "announced", "tba" -> TitleAvailability.ANY_TIME
        else -> TitleAvailability.DIGITAL_OR_DISC
    }

private fun RadarrMovieFile.toInfo(downloadNames: List<String>) =
    ArrFileInfo(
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

internal fun List<RadarrMovie>.findMovieIds(): Map<Int, Int> = filter { it.tmdbId > 0 }.associate { it.tmdbId to it.id }
