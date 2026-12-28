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

import anystream.acquisition.migration.ArrFileQuality
import anystream.acquisition.migration.ArrLanguage
import anystream.acquisition.migration.CleanText
import anystream.acquisition.migration.RadarrNames
import anystream.acquisition.migration.isDeletedByPerson
import anystream.models.ImportProgram
import anystream.service.imports.ImportException
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val MAX_MOVIES = 50_000
private const val MAX_HISTORY = 100_000
private const val FILES_AT_ONCE = 100
private const val OLDEST_RADARR = 4
private const val EVENT_GRABBED = 1
private const val EVENT_IMPORTED = 3
private const val EVENT_DELETED = 6

/** The date of a file and of its entry in the history differ a bit. */
private val SAME_TIME: Duration = 10.minutes

@Serializable
internal class RadarrMovie(
    val id: Int,
    @Serializable(CleanText::class)
    val title: String,
    val year: Int = 0,
    val tmdbId: Int = 0,
    val path: String = "",
    val monitored: Boolean,
    val minimumAvailability: String = "",
    val qualityProfileId: Int,
    val originalLanguage: ArrLanguage? = null,
    val hasFile: Boolean = false,
    val movieFileId: Int = 0,
    val movieFile: RadarrMovieFile? = null,
)

@Serializable
internal class RadarrMovieFile(
    val id: Int,
    val movieId: Int = 0,
    val path: String = "",
    /** From before it was renamed, below the folder of the download or of all movies. */
    val originalFilePath: String? = null,
    val size: Long,
    val dateAdded: Instant? = null,
    @Serializable(CleanText::class)
    val sceneName: String? = null,
    @Serializable(CleanText::class)
    val releaseGroup: String? = null,
    @Serializable(CleanText::class)
    val edition: String? = null,
    val quality: ArrFileQuality? = null,
)

/** It also has the address of the download, which can have the key of a site and is never read. */
@Serializable
private class RadarrEvent(
    val movieId: Int = 0,
    @Serializable(CleanText::class)
    val sourceTitle: String = "",
    val date: Instant? = null,
    val downloadId: String? = null,
    val data: Data = Data(),
) {
    @Serializable
    class Data(
        val fileId: String? = null,
        val reason: String? = null,
    )
}

/** Everything that is compared with the server. */
internal class RadarrData(
    val settings: ArrSettings,
    val movies: List<RadarrMovie>,
    val names: RadarrNames,
    val blocked: List<ArrBlocked>,
    val history: RadarrHistory,
)

internal class RadarrHistory(
    /** The names of the downloads that files came from, by the ids of the files. */
    val downloadNames: Map<Int, List<String>> = emptyMap(),
    /** The ids of the movies that have no file anymore because somebody deleted it. */
    val deletedMovies: Set<Int> = emptySet(),
)

/** Radarr 4 and newer. */
internal class RadarrProgram(
    private val connection: ProgramConnection,
) {
    val arr = ArrProgram(connection, ImportProgram.RADARR, OLDEST_RADARR)

    /** @throws ImportException when it's something else. */
    suspend fun findStatus(): ProgramStatus = arr.findStatus()

    suspend fun findMovies(): List<RadarrMovie> {
        val movies = connection.getList(ProgramPath.MOVIES, RadarrMovie.serializer(), MAX_MOVIES).distinctBy { it.id }
        val missing = movies.filter { it.movieFile == null && (it.hasFile || it.movieFileId > 0) }.map { it.movieFileId }.filter { it > 0 }
        if (missing.isEmpty()) return movies
        val files = missing
            .chunked(FILES_AT_ONCE)
            .flatMap { ids ->
                connection.getList(ProgramPath.FILES, RadarrMovieFile.serializer(), parameters = mapOf("movieFileIds" to ids))
            }.associateBy { it.id }
        return movies.map { if (it.movieFile == null) it.withFile(files[it.movieFileId]) else it }
    }

    suspend fun readAll(onProgress: ProgramProgress): RadarrData {
        val settings = arr.readSettings(onProgress)
        val names = connection.get(ProgramPath.NAMES, RadarrNames.serializer())
        onProgress("Reading the movies", 0, null)
        val movies = findMovies()
        return RadarrData(
            settings = settings,
            movies = movies,
            names = names,
            blocked = arr.readBlocked(onProgress),
            history = readHistory(movies, onProgress),
        )
    }

    /** Only keeps what belongs to a present file or a movie without one, as the history can be long. */
    private suspend fun readHistory(
        movies: List<RadarrMovie>,
        onProgress: ProgramProgress,
    ): RadarrHistory {
        if (movies.isEmpty()) return RadarrHistory()
        val files = movies.mapNotNull { movie -> movie.movieFile?.let { movie.id to it } }.toMap()
        val withoutFile = movies.filterNot { it.hasAnyFile() }.mapTo(mutableSetOf()) { it.id }
        val imports = mutableMapOf<Int, RadarrEvent>()
        val lastImports = mutableMapOf<Int, Instant>()
        forEachEvent(EVENT_IMPORTED, "Reading the history of the files", onProgress) { event ->
            val date = event.date
            if (event.movieId in withoutFile && date != null) lastImports[event.movieId] = maxOf(date, lastImports[event.movieId] ?: date)
            val file = files[event.movieId] ?: return@forEachEvent
            val fileId = event.data.fileId?.toIntOrNull()
            if (fileId == file.id) {
                imports[file.id] = event
            } else if (fileId == null && file.id !in imports && isSameTime(event.date, file.dateAdded)) {
                imports[file.id] = event
            }
        }
        return RadarrHistory(findDownloadNames(imports, onProgress), findDeleted(withoutFile, lastImports, onProgress))
    }

    private suspend fun findDownloadNames(
        imports: Map<Int, RadarrEvent>,
        onProgress: ProgramProgress,
    ): Map<Int, List<String>> {
        val downloadIds = imports.values.mapNotNullTo(mutableSetOf()) { it.downloadId?.ifEmpty { null } }
        val grabbed = mutableMapOf<String, String>()
        if (downloadIds.isNotEmpty()) {
            forEachEvent(EVENT_GRABBED, "Reading the history of the downloads", onProgress) { event ->
                val id = event.downloadId
                if (id != null && id in downloadIds) grabbed.putIfAbsent(id, event.sourceTitle)
            }
        }
        return imports.mapValues { (_, event) ->
            listOfNotNull(grabbed[event.downloadId], event.sourceTitle).filter { it.isNotEmpty() }.distinct()
        }
    }

    /** Those whose last file was deleted by somebody, and not replaced by a better one. */
    private suspend fun findDeleted(
        movieIds: Set<Int>,
        lastImports: Map<Int, Instant>,
        onProgress: ProgramProgress,
    ): Set<Int> {
        if (movieIds.isEmpty()) return emptySet()
        val last = mutableMapOf<Int, RadarrEvent>()
        forEachEvent(EVENT_DELETED, "Reading the deleted files", onProgress) { event ->
            val date = event.date
            if (event.movieId !in movieIds || date == null) return@forEachEvent
            val present = last[event.movieId]?.date
            if (present == null || date > present) last[event.movieId] = event
        }
        return last
            .filter { (movieId, event) ->
                val importedAt = lastImports[movieId]
                val date = event.date
                isDeletedByPerson(event.data.reason) && (importedAt == null || (date != null && date >= importedAt))
            }.keys
    }

    private suspend fun forEachEvent(
        type: Int,
        step: String,
        onProgress: ProgramProgress,
        block: (RadarrEvent) -> Unit,
    ) {
        var done = 0
        arr.forEachPage(ProgramPath.HISTORY, RadarrEvent.serializer(), MAX_HISTORY, mapOf("eventType" to type)) { events, total ->
            events.forEach(block)
            done += events.size
            onProgress(step, done, total)
        }
    }
}

internal fun RadarrMovie.hasAnyFile(): Boolean = hasFile || movieFileId > 0 || movieFile != null

private fun RadarrMovie.withFile(file: RadarrMovieFile?) =
    RadarrMovie(
        id = id,
        title = title,
        year = year,
        tmdbId = tmdbId,
        path = path,
        monitored = monitored,
        minimumAvailability = minimumAvailability,
        qualityProfileId = qualityProfileId,
        originalLanguage = originalLanguage,
        hasFile = hasFile,
        movieFileId = movieFileId,
        movieFile = file,
    )

private fun isSameTime(
    first: Instant?,
    second: Instant?,
): Boolean = first != null && second != null && (first - second).absoluteValue < SAME_TIME
