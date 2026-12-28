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
package anystream.acquisition.migration

import anystream.models.ReleaseNumbering
import kotlinx.datetime.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val MAX_SHOWS = 5_000
private const val MAX_EPISODES = 200_000
private const val MAX_EVENTS = 300_000
private const val EVENT_GRABBED = 1
private const val EVENT_IMPORTED = 3
private const val EVENT_DELETED = 5
private const val EVENT_RENAMED = 6

/** The date of a file and of its entry in the history differ a bit. */
private val SAME_TIME: Duration = 10.minutes

enum class SonarrSource { SHOWS, EPISODES, FILES, HISTORY }

/** Asks the program. Nothing is ever changed there. */
interface SonarrRequests {
    /** Fails when there are more than [limit] entries. */
    suspend fun <T> getList(
        source: SonarrSource,
        element: KSerializer<T>,
        limit: Int,
        parameters: Map<String, Any> = emptyMap(),
    ): List<T>

    /** All pages, with the newest entry first. Older ones than the [limit] are left out. */
    suspend fun <T> forEachPage(
        source: SonarrSource,
        element: KSerializer<T>,
        limit: Int,
        parameters: Map<String, Any>,
        block: (records: List<T>, total: Int) -> Unit,
    )
}

@Serializable
class SonarrShow(
    val id: Int,
    @Serializable(CleanText::class)
    val title: String,
    val year: Int = 0,
    val path: String = "",
    val qualityProfileId: Int,
    val seriesType: String = "",
    val monitored: Boolean,
    /** Missing in some versions. */
    val monitorNewItems: String? = null,
    val tvdbId: Int = 0,
    val tmdbId: Int = 0,
    val imdbId: String? = null,
    val originalLanguage: ArrLanguage? = null,
    val seasons: List<SonarrSeason> = emptyList(),
    val statistics: SonarrStatistics? = null,
) {
    val numbering: ReleaseNumbering
        get() = when (seriesType.lowercase()) {
            "daily" -> ReleaseNumbering.DAILY
            "anime" -> ReleaseNumbering.ABSOLUTE
            else -> ReleaseNumbering.STANDARD
        }

    val monitorsNewSeasons: Boolean
        get() = when (monitorNewItems?.lowercase()) {
            "all" -> true
            "none" -> false
            else -> seasons.filter { it.seasonNumber > 0 }.maxByOrNull { it.seasonNumber }?.monitored == true
        }
}

@Serializable
class SonarrSeason(
    val seasonNumber: Int,
    /** Only for episodes that are added later, each one has its own value. */
    val monitored: Boolean = false,
)

@Serializable
class SonarrStatistics(
    val episodeFileCount: Int = 0,
    val episodeCount: Int = 0,
)

@Serializable
class SonarrEpisode(
    val id: Int,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val absoluteEpisodeNumber: Int? = null,
    @Serializable(CleanText::class)
    val title: String = "",
    val airDate: String? = null,
    val episodeFileId: Int = 0,
    val hasFile: Boolean = false,
    val monitored: Boolean = false,
) {
    /** The day in its country, as the time of the program is only calculated. */
    val airsOn: LocalDate?
        get() = airDate?.let { date ->
            try {
                LocalDate.parse(date.take(ISO_DATE_LENGTH))
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    fun hasAnyFile(): Boolean = hasFile || episodeFileId > 0
}

private const val ISO_DATE_LENGTH = 10

@Serializable
class SonarrFile(
    val id: Int,
    val seasonNumber: Int = 0,
    val relativePath: String = "",
    val path: String = "",
    val size: Long,
    val dateAdded: Instant? = null,
    @Serializable(CleanText::class)
    val sceneName: String? = null,
    @Serializable(CleanText::class)
    val releaseGroup: String? = null,
    val quality: ArrFileQuality? = null,
)

class SonarrShowDetails(
    val show: SonarrShow,
    val episodes: List<SonarrEpisode>,
    val files: List<SonarrFile>,
)

/** What its history says about present files, and about those that somebody has deleted. */
class SonarrHistory(
    /** The names of the downloads that files came from, by the ids of the files. */
    val downloadNames: Map<Int, List<String>>,
    /** The names that files had before the program renamed them for the first time, by their ids. */
    val originalNames: Map<Int, String>,
    /** The ids of the episodes that have no file anymore because somebody deleted it. */
    val deletedEpisodes: Set<Int>,
)

/** It also has the address of the download and of its page, which can have the key of a site and are never read. */
@Serializable
internal class SonarrEvent(
    val episodeId: Int = 0,
    val seriesId: Int = 0,
    /** For a deleted or renamed file, it's its path. */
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
        val sourceRelativePath: String? = null,
        val relativePath: String? = null,
    )
}

/** Whether a file was deleted on purpose or outside of the program, and not because of a better one. */
fun isDeletedByPerson(reason: String?): Boolean =
    reason.equals("Manual", ignoreCase = true) || reason.equals("MissingFromDisk", ignoreCase = true)

/** Reads shows, episodes and files of Sonarr 4 and newer. */
class SonarrReader(
    private val requests: SonarrRequests,
) {
    suspend fun findShows(): List<SonarrShow> =
        requests.getList(SonarrSource.SHOWS, SonarrShow.serializer(), MAX_SHOWS).distinctBy { it.id }

    suspend fun findEpisodes(showId: Int): List<SonarrEpisode> = findEpisodes(showId, MAX_EPISODES)

    private suspend fun findEpisodes(
        showId: Int,
        limit: Int,
    ): List<SonarrEpisode> =
        requests
            .getList(SonarrSource.EPISODES, SonarrEpisode.serializer(), limit, mapOf("seriesId" to showId))
            .distinctBy { it.id }

    suspend fun findFiles(showId: Int): List<SonarrFile> =
        requests
            .getList(SonarrSource.FILES, SonarrFile.serializer(), MAX_EPISODES, mapOf("seriesId" to showId))
            .distinctBy { it.id }

    /** One show after the other, so that the program can still do its work. */
    suspend fun readShows(
        shows: List<SonarrShow>,
        onProgress: (step: String, done: Int, total: Int?) -> Unit,
    ): List<SonarrShowDetails> {
        var left = MAX_EPISODES
        return shows.mapIndexed { index, show ->
            onProgress("Reading episodes", index, shows.size)
            val episodes = findEpisodes(show.id, left)
            left -= episodes.size
            val files = if (episodes.any { it.hasAnyFile() }) findFiles(show.id) else emptyList()
            SonarrShowDetails(show, episodes, files)
        }
    }

    /** Only keeps what belongs to a present file or an episode without one, as the history can be long. */
    suspend fun readHistory(
        shows: List<SonarrShowDetails>,
        onProgress: (step: String, done: Int, total: Int?) -> Unit,
    ): SonarrHistory {
        if (shows.all { it.episodes.isEmpty() }) return SonarrHistory(emptyMap(), emptyMap(), emptySet())
        val collector = SonarrHistoryCollector(shows)
        forEachEvent(EVENT_IMPORTED, "Reading the history of the files", onProgress, collector::addImport)
        forEachEvent(EVENT_DELETED, "Reading the deleted files", onProgress, collector::addDeletion)
        forEachEvent(EVENT_RENAMED, "Reading the renamed files", onProgress, collector::addRenaming)
        if (collector.needsDownloads) {
            forEachEvent(EVENT_GRABBED, "Reading the history of the downloads", onProgress, collector::addDownload)
        }
        return collector.collect()
    }

    private suspend fun forEachEvent(
        type: Int,
        step: String,
        onProgress: (step: String, done: Int, total: Int?) -> Unit,
        block: (SonarrEvent) -> Unit,
    ) {
        var done = 0
        requests.forEachPage(SonarrSource.HISTORY, SonarrEvent.serializer(), MAX_EVENTS, mapOf("eventType" to type)) { events, total ->
            events.forEach(block)
            done += events.size
            onProgress(step, done, total)
        }
    }
}

/** Gets the newest events of each kind first. */
internal class SonarrHistoryCollector(
    shows: List<SonarrShowDetails>,
) {
    private class PresentFile(
        val file: SonarrFile,
    ) {
        /** What its path was before the renamings that were found so far. */
        var path: String = file.relativePath
        var renamedAt: Instant? = null
        var import: SonarrEvent? = null
    }

    private class LastEvent(
        val date: Instant,
        val isDeletion: Boolean,
    )

    private val files = shows.flatMap { it.files }.associate { it.id to PresentFile(it) }
    private val filesByEpisode = shows
        .flatMap { it.episodes }
        .mapNotNull { episode -> files[episode.episodeFileId]?.let { episode.id to it } }
        .toMap()
    private val episodesWithoutFile = shows.flatMap { it.episodes }.filterNot { it.hasAnyFile() }.mapTo(mutableSetOf()) { it.id }
    private val lastEvents = mutableMapOf<Int, LastEvent>()
    private val grabbed = mutableMapOf<String, String>()
    private val downloadIds by lazy { files.values.mapNotNullTo(mutableSetOf()) { it.import?.downloadId?.ifEmpty { null } } }

    /** Only known after all imports. */
    val needsDownloads: Boolean get() = downloadIds.isNotEmpty()

    fun addImport(event: SonarrEvent) {
        addLastEvent(event, isDeletion = false)
        val present = filesByEpisode[event.episodeId] ?: return
        val fileId = event.data.fileId?.toIntOrNull()
        val isExact = fileId == present.file.id
        val isLikely = fileId == null && isSameTime(event.date, present.file.dateAdded)
        val isKnownExactly = present.import
            ?.data
            ?.fileId
            ?.toIntOrNull() == present.file.id
        if ((isExact && !isKnownExactly) || (isLikely && present.import == null)) present.import = event
    }

    fun addDeletion(event: SonarrEvent) = addLastEvent(event, isDeletion = isDeletedByPerson(event.data.reason))

    /** Goes back from the present name. A renaming from before the file was added belongs to an earlier one with the same path. */
    fun addRenaming(event: SonarrEvent) {
        addLastEvent(event, isDeletion = false)
        val present = filesByEpisode[event.episodeId] ?: return
        val date = event.date ?: return
        val addedAt = present.file.dateAdded ?: return
        val source = event.data.sourceRelativePath?.ifEmpty { null } ?: return
        val isOlder = present.renamedAt?.let { date <= it } ?: true
        if (date < addedAt || !isOlder || event.data.relativePath != present.path) return
        present.path = source
        present.renamedAt = date
    }

    fun addDownload(event: SonarrEvent) {
        val id = event.downloadId
        if (id != null && id in downloadIds && event.sourceTitle.isNotEmpty()) grabbed.putIfAbsent(id, event.sourceTitle)
    }

    private fun addLastEvent(
        event: SonarrEvent,
        isDeletion: Boolean,
    ) {
        val date = event.date ?: return
        if (event.episodeId !in episodesWithoutFile) return
        val last = lastEvents[event.episodeId]
        // In doubt it's deleted, so that it isn't downloaded again.
        if (last == null || date > last.date || (date == last.date && isDeletion)) lastEvents[event.episodeId] = LastEvent(date, isDeletion)
    }

    fun collect(): SonarrHistory =
        SonarrHistory(
            downloadNames = files
                .mapValues { (_, present) ->
                    listOfNotNull(grabbed[present.import?.downloadId], present.import?.sourceTitle).filter { it.isNotEmpty() }.distinct()
                }.filterValues { it.isNotEmpty() },
            originalNames = files.filterValues { it.renamedAt != null }.mapValues { (_, present) -> present.path.toFileName() },
            deletedEpisodes = lastEvents.filterValues { it.isDeletion }.keys.toSet(),
        )
}

/** @param titles of the show, and of the episodes in this file. */
fun SonarrFile.toInfo(
    history: SonarrHistory,
    titles: List<String>,
): ArrFileInfo =
    ArrFileInfo(
        sceneName = sceneName?.ifEmpty { null },
        downloadNames = history.downloadNames[id].orEmpty(),
        originalNames = listOfNotNull(history.originalNames[id]),
        fileName = path.ifEmpty { relativePath }.toFileName(),
        quality = quality,
        edition = null,
        releaseGroup = releaseGroup,
        titles = titles,
    )

/** Windows has other separators. */
private fun String.toFileName(): String = substringAfterLast('/').substringAfterLast('\\')

private fun isSameTime(
    first: Instant?,
    second: Instant?,
): Boolean = first != null && second != null && (first - second).absoluteValue < SAME_TIME
