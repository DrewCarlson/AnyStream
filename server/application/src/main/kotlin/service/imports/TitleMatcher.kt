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
package anystream.service.imports

import anystream.db.ImportDao
import anystream.db.ImportableFile
import anystream.db.ImportableTitle
import anystream.models.MetadataId
import java.text.Normalizer

/** Folders and the file name that show files have in common, like "Dark/Season 1/S01E01.mkv". */
private const val SHOW_PATH_LENGTH = 3

/** Like "Memento (2000)/movie.mkv". */
private const val MOVIE_PATH_LENGTH = 2

/** Discs are stored as these folders, other servers can name the one around them. */
private val DISC_FOLDERS = setOf("bdmv", "video_ts")

/** Finds titles of another server in AnyStream by their ids, then by the names of their files. It never guesses. */
internal class TitleMatcher(
    titles: List<ImportableTitle>,
    private val dao: ImportDao,
) {
    private class File(
        val segments: List<String>,
        val titleId: MetadataId,
        val isShow: Boolean,
    )

    private val titlesById = titles.associateBy { it.id }
    private val movies = Ids(titles.filter { !it.isShow })
    private val shows = Ids(titles.filter { it.isShow })

    /** By their id on the other server. */
    private val matchedShows = HashMap<String, MetadataId>()
    private val episodes = HashMap<MetadataId, Map<Pair<Int, Int>, MetadataId>>()

    /** By their name, only read when it is needed. */
    private var files: Map<String, List<File>>? = null

    /** @return several ones for a file with several episodes, none when the title is unknown. */
    suspend fun find(title: RemoteTitle): List<MetadataId> =
        when (title) {
            is RemoteMovie -> listOfNotNull(movies.find(title.ids) ?: findByFile(title.path, title.name, title.ids, isShow = false))
            is RemoteShow -> listOfNotNull(findShow(title, path = null))
            is RemoteEpisode -> findEpisodes(title)
        }

    fun isKnown(show: RemoteShow): Boolean = show.id in matchedShows

    private suspend fun findShow(
        show: RemoteShow,
        path: String?,
    ): MetadataId? {
        matchedShows[show.id]?.let { return it }
        val id = shows.find(show.ids) ?: findByFile(path, show.name, show.ids, isShow = true)
        if (id != null) matchedShows[show.id] = id
        return id
    }

    private suspend fun findEpisodes(episode: RemoteEpisode): List<MetadataId> {
        val showId = findShow(episode.show, episode.path) ?: return emptyList()
        val season = episode.season ?: return emptyList()
        val known = episodes[showId] ?: dao.findEpisodes(showId).also { episodes[showId] = it }
        return episode.numbers?.mapNotNull { known[season to it] }.orEmpty()
    }

    /**
     * The same name isn't enough when it could belong to anything, like "S01E01.mkv", or when the ids tell that it is
     * another title with the same name. Then the folders have to be the same as well.
     */
    private suspend fun findByFile(
        path: String?,
        name: String,
        ids: RemoteIds,
        isShow: Boolean,
    ): MetadataId? {
        val segments = path?.toSegments()?.ifEmpty { null } ?: return null
        val candidates = loadFiles()[segments.last()].orEmpty().filter { it.isShow == isShow }
        val (length, best) = candidates.groupBy { it.segments.countCommonEnd(segments) }.maxByOrNull { it.key } ?: return null
        val id = best.map(File::titleId).distinct().singleOrNull() ?: return null
        val hasSameFolders = length >= (if (isShow) SHOW_PATH_LENGTH else MOVIE_PATH_LENGTH)
        val hasOtherIds = titlesById[id]?.contradicts(ids) == true
        return id.takeIf { hasSameFolders || (!hasOtherIds && segments.last().containsTitle(name)) }
    }

    private fun ImportableTitle.contradicts(ids: RemoteIds): Boolean =
        (tmdbId != null && ids.tmdb != null && tmdbId != ids.tmdb) ||
            (!imdbId.isNullOrBlank() && ids.imdb != null && imdbId != ids.imdb)

    private suspend fun loadFiles(): Map<String, List<File>> =
        files ?: dao
            .findFiles()
            .map { it.toFile() }
            // A disc can be mounted without a folder around it.
            .filter { it.segments.isNotEmpty() }
            .groupBy { it.segments.last() }
            .also { files = it }

    private fun ImportableFile.toFile() = File(path.toSegments().takeLast(SHOW_PATH_LENGTH), titleId, isShow)

    /** Compares only letters and digits, as file names have other separators than titles. */
    private fun String.containsTitle(title: String): Boolean {
        val text = title.lettersAndDigits()
        return text.isNotEmpty() && text in lettersAndDigits()
    }

    private fun String.lettersAndDigits(): String = normalize().filter(Char::isLetterOrDigit)

    private fun List<String>.countCommonEnd(other: List<String>): Int =
        asReversed().zip(other.asReversed()).takeWhile { (own, others) -> own == others }.size

    private fun String.toSegments(): List<String> {
        val segments = normalize().split('/', '\\').filter(String::isNotEmpty)
        return if (segments.lastOrNull() in DISC_FOLDERS) segments.dropLast(1) else segments
    }

    /** Disks of a Mac store accents in another way. */
    private fun String.normalize(): String = Normalizer.normalize(this, Normalizer.Form.NFC).lowercase()

    private class Ids(
        titles: List<ImportableTitle>,
    ) {
        private val byTmdb = titles.filter { it.tmdbId != null }.associate { it.tmdbId to it.id }
        private val byImdb = titles.filter { !it.imdbId.isNullOrBlank() }.associate { it.imdbId to it.id }

        fun find(ids: RemoteIds): MetadataId? = ids.tmdb?.let { byTmdb[it] } ?: ids.imdb?.let { byImdb[it] }
    }
}
