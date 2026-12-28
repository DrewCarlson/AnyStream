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

import anystream.acquisition.migration.CleanText
import anystream.acquisition.migration.RadarrFileQuality
import anystream.acquisition.migration.RadarrLanguage
import anystream.acquisition.migration.RadarrNames
import anystream.acquisition.migration.RadarrProfile
import anystream.models.ImportProgram
import anystream.service.imports.ImportException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val MAX_MOVIES = 50_000
private const val MAX_HISTORY = 100_000
private const val MAX_BLOCKED = 20_000
private const val PAGE_SIZE = 1000
private const val FILES_AT_ONCE = 100
private const val OLDEST_RADARR = 4
private const val EVENT_GRABBED = 1
private const val EVENT_IMPORTED = 3

/** The date of a file and of its entry in the history differ a bit. */
private val SAME_TIME: Duration = 10.minutes

@Serializable
internal class ProgramStatus(
    val appName: String,
    @Serializable(CleanText::class)
    val instanceName: String? = null,
    @Serializable(CleanText::class)
    val version: String,
)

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
    val originalLanguage: RadarrLanguage? = null,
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
    val quality: RadarrFileQuality? = null,
)

@Serializable
internal class RadarrDelay(
    val preferredProtocol: String = "",
    val enableUsenet: Boolean = true,
    val enableTorrent: Boolean = true,
    val usenetDelay: Int = 0,
    val torrentDelay: Int = 0,
    val order: Int = 0,
    val tags: List<Int> = emptyList(),
)

@Serializable
internal class RadarrFolder(
    val path: String,
)

@Serializable
internal class RadarrClient(
    @Serializable(CleanText::class)
    val name: String = "",
    val enable: Boolean = false,
    val protocol: String = "",
    val fields: ProgramFields = ProgramFields(),
)

@Serializable
internal class RadarrSite(
    val id: Int,
    @Serializable(CleanText::class)
    val name: String,
    val enableRss: Boolean = false,
    val enableAutomaticSearch: Boolean = false,
    val enableInteractiveSearch: Boolean = false,
    val priority: Int = 25,
    val protocol: String = "",
    val fields: ProgramFields = ProgramFields(),
)

@Serializable
internal class RadarrReleaseProfile(
    val enabled: Boolean = false,
)

@Serializable
internal class RadarrBlocked(
    val id: Int,
    val movieId: Int = 0,
    @Serializable(CleanText::class)
    val sourceTitle: String = "",
    val date: Instant? = null,
    val protocol: String = "",
)

@Serializable
private class RadarrPage<T>(
    val records: List<T>,
    val totalRecords: Int = 0,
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
    )
}

@Serializable
private class RadarrQueue(
    /** Without downloads that belong to no movie, which may never end. */
    val count: Int? = null,
    val totalCount: Int = 0,
)

/** Everything that is compared with the server. */
internal class RadarrData(
    val status: ProgramStatus,
    val movies: List<RadarrMovie>,
    val profiles: List<RadarrProfile>,
    val waitMinutes: Int,
    val hasReleaseProfiles: Boolean,
    val names: RadarrNames?,
    val sites: List<RadarrSite>,
    val blocked: List<RadarrBlocked>,
    /** The names of the downloads that files came from, by the ids of the files. */
    val downloadNames: Map<Int, List<String>>,
)

/** Called with what is done, and with the total when it is known. */
internal typealias ProgramProgress = (step: String, done: Int, total: Int?) -> Unit

/** Radarr 4 and newer. */
internal class RadarrProgram(
    private val connection: ProgramConnection,
) {
    /** @throws ImportException when it's something else. */
    suspend fun findStatus(): ProgramStatus =
        connection.get(ProgramPath.RADARR_STATUS, ProgramStatus.serializer()).also { it.require(ImportProgram.RADARR, OLDEST_RADARR) }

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

    suspend fun findProfiles(): List<RadarrProfile> = connection.getList(ProgramPath.PROFILES, RadarrProfile.serializer())

    suspend fun findFolders(): List<RadarrFolder> = connection.getList(ProgramPath.FOLDERS, RadarrFolder.serializer())

    suspend fun findClients(): List<RadarrClient> = connection.getList(ProgramPath.CLIENTS, RadarrClient.serializer())

    suspend fun countDownloads(): Int = connection.get(ProgramPath.QUEUE, RadarrQueue.serializer()).run { count ?: totalCount }

    /** How long it waits for a better release, by the rule for all movies. */
    suspend fun findWaitMinutes(): Int {
        val delay = connection
            .getList(ProgramPath.DELAYS, RadarrDelay.serializer())
            .filter { it.tags.isEmpty() }
            .maxByOrNull { it.order } ?: return 0
        val prefersUsenet = delay.preferredProtocol.equals("usenet", ignoreCase = true)
        val usesUsenet = if (prefersUsenet) delay.enableUsenet else !delay.enableTorrent
        return (if (usesUsenet) delay.usenetDelay else delay.torrentDelay).coerceAtLeast(0)
    }

    suspend fun readAll(onProgress: ProgramProgress): RadarrData {
        onProgress("Reading the settings", 0, null)
        val status = findStatus()
        val profiles = findProfiles()
        val waitMinutes = findWaitMinutes()
        val releaseProfiles = connection.getList(ProgramPath.RELEASE_PROFILES, RadarrReleaseProfile.serializer())
        val names = connection.get(ProgramPath.NAMES, RadarrNames.serializer())
        val sites = connection.getList(ProgramPath.RADARR_SITES, RadarrSite.serializer())
        onProgress("Reading the movies", 0, null)
        val movies = findMovies()
        val blocked = readPages(ProgramPath.BLOCKED, RadarrBlocked.serializer(), MAX_BLOCKED) { done, total ->
            onProgress("Reading the blocked releases", done, total)
        }
        return RadarrData(
            status = status,
            movies = movies,
            profiles = profiles,
            waitMinutes = waitMinutes,
            hasReleaseProfiles = releaseProfiles.any { it.enabled },
            names = names,
            sites = sites,
            blocked = blocked,
            downloadNames = findDownloadNames(movies, onProgress),
        )
    }

    /** Only keeps what belongs to a present file, as the history can be long. */
    private suspend fun findDownloadNames(
        movies: List<RadarrMovie>,
        onProgress: ProgramProgress,
    ): Map<Int, List<String>> {
        val files = movies.mapNotNull { movie -> movie.movieFile?.let { movie.id to it } }.toMap()
        if (files.isEmpty()) return emptyMap()
        val imports = mutableMapOf<Int, RadarrEvent>()
        forEachEvent(EVENT_IMPORTED, "Reading the history of the files", onProgress) { event ->
            val file = files[event.movieId] ?: return@forEachEvent
            val fileId = event.data.fileId?.toIntOrNull()
            if (fileId == file.id) {
                imports[file.id] = event
            } else if (fileId == null && file.id !in imports && isSameTime(event.date, file.dateAdded)) {
                imports[file.id] = event
            }
        }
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

    private suspend fun forEachEvent(
        type: Int,
        step: String,
        onProgress: ProgramProgress,
        block: (RadarrEvent) -> Unit,
    ) {
        var done = 0
        forEachPage(ProgramPath.HISTORY, RadarrEvent.serializer(), MAX_HISTORY, mapOf("eventType" to type)) { events, total ->
            events.forEach(block)
            done += events.size
            onProgress(step, done, total)
        }
    }

    private suspend fun <T> readPages(
        path: ProgramPath,
        element: KSerializer<T>,
        limit: Int,
        onProgress: (done: Int, total: Int) -> Unit,
    ): List<T> =
        buildList {
            forEachPage(path, element, limit) { records, total ->
                addAll(records)
                onProgress(size, total)
            }
        }

    /** The newest first. Older ones than the [limit] are left out. */
    private suspend fun <T> forEachPage(
        path: ProgramPath,
        element: KSerializer<T>,
        limit: Int,
        parameters: Map<String, Any> = emptyMap(),
        block: (records: List<T>, total: Int) -> Unit,
    ) {
        val answer: DeserializationStrategy<RadarrPage<T>> = RadarrPage.serializer(element)
        val order = mapOf("pageSize" to PAGE_SIZE, "sortKey" to "date", "sortDirection" to "descending")
        var read = 0
        var page = 1
        while (read < limit) {
            val result = connection.get(path, answer, parameters + order + ("page" to page))
            if (result.records.isEmpty()) return
            read += result.records.size
            block(result.records, result.totalRecords.coerceAtMost(limit))
            if (read >= result.totalRecords) return
            page++
        }
    }
}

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

/** @throws ImportException when another program answers, or one that is too old. */
internal fun ProgramStatus.require(
    program: ImportProgram,
    oldestVersion: Int,
) {
    if (!appName.equals(program.label, ignoreCase = true)) {
        throw ImportException("${appName.take(50)} is at this address, not ${program.label}.")
    }
    val major = version.substringBefore('.').toIntOrNull()
    if (major == null || major < oldestVersion) throw ImportException("This version of ${program.label} isn't supported yet.")
}
