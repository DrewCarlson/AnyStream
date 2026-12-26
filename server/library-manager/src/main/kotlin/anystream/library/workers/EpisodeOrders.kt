/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.library.workers

import anystream.commands.JobId
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.isFromFile
import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.media.file.titleFile
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.ProblemCode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * @property episodes Null when neither titles nor numbers tell the episode.
 * @property isForeign Whether the season of the file can be another show.
 * @property toCorrect Other files whose titles belong to another episode than the one they have, and those whose uncertain match
 * is certain by now. Only returned once.
 */
internal class OrderedEpisodes(
    val episodes: FoundEpisodes?,
    val isShowConfirmed: Boolean,
    val isForeign: Boolean,
    val isShowContradicted: Boolean,
    val toCorrect: List<Pair<MediaLink, EpisodeFile>>,
)

/** Keeps the [EpisodeOrder] of the shows that are being identified, whose files usually come one after another. */
internal class EpisodeOrders(
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val showLocator: ShowLocator,
    private val fs: FileSystem,
) {
    private data class Key(
        val showId: MetadataId,
        val folder: String,
    )

    /** @property refreshes The jobs that loaded the episodes, after which files were identified again. */
    private class Entry(
        val order: EpisodeOrder,
        val files: Map<MediaLinkId, NamedEpisode>,
        val revision: Int?,
        val createdAt: Long,
        val refreshes: Set<JobId>,
        var toCorrect: List<Pair<MediaLink, EpisodeFile>>,
    )

    private val lock = Mutex()
    private val entries = LinkedHashMap<Key, Entry>()

    /**
     * Null when the name of [link] doesn't say that it is the [episode], or it isn't in the folder of a show.
     *
     * @param refresh the job that loaded the show for this file.
     */
    suspend fun find(
        link: MediaLink,
        showId: MetadataId,
        episode: EpisodeFile,
        refresh: JobId?,
    ): OrderedEpisodes? =
        useEntry(link, showId, refresh) { entry, name ->
            if (name.episode != episode) return@useEntry null
            val toCorrect = entry.toCorrect.filter { (other, _) -> other.id != link.id }
            entry.toCorrect = emptyList()
            OrderedEpisodes(
                episodes = entry.order[name],
                isShowConfirmed = entry.order.isConfirmed(name),
                isForeign = entry.order.isForeign(name),
                isShowContradicted = entry.order.isShowContradicted,
                toCorrect = toCorrect,
            )
        }

    /** Whether the names of [link] and the files around it speak for another show than [showId]. */
    suspend fun isShowContradicted(
        link: MediaLink,
        showId: MetadataId,
    ): Boolean = useEntry(link, showId, refresh = null) { entry, _ -> entry.order.isShowContradicted } == true

    private suspend fun <T : Any> useEntry(
        link: MediaLink,
        showId: MetadataId,
        refresh: JobId?,
        use: (Entry, NamedEpisode) -> T?,
    ): T? {
        val file = fs.getPath(link.filePath ?: return null).titleFile()
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return null
        val folder = showLocator.folderOfShow(directory, file) ?: return null
        val show = metadataDao.find(showId) ?: return null
        val key = Key(showId, folder.toString())
        return lock.withLock {
            val now = System.currentTimeMillis()
            val known = entries.remove(key)
            val current = known?.takeIf {
                now - it.createdAt < MAX_AGE && it.revision == show.metadataRevision &&
                    it.files[link.id]?.path == link.filePath && (refresh == null || refresh in it.refreshes)
            }
            val entry = current
                ?: load(show, folder, showLocator.findEpisodeNames(directory, file), known?.refreshes.orEmpty() + setOfNotNull(refresh))
            entries[key] = entry
            if (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
            entry.files[link.id]?.takeIf { it.path == link.filePath }?.let { use(entry, it) }
        }
    }

    private suspend fun load(
        show: Metadata,
        folder: Path,
        files: List<Pair<MediaLink, NamedEpisode>>,
        refreshes: Set<JobId>,
    ): Entry {
        val createdAt = System.currentTimeMillis()
        val (ofFiles, episodes) = metadataDao.findAllByRootIdAndType(show.id, MediaType.TV_EPISODE).partition { it.isFromFile }
        val ofFileIds = ofFiles.map { it.id }.toSet()
        val uncertain = mediaLinkDao.findIdsWithProblem(folder.toString(), ProblemCode.UNCERTAIN_MATCH)
        val titles = listOf(show, metadataDao.findAsProvided(show)).mapNotNull { it.title }.distinct()
        val order = EpisodeOrder(files.map { (_, name) -> name }, episodes, titles)
        val toCorrect = files.filter { (link, name) ->
            val found = order[name]
            val canChange = link.metadataId != null && link.rootMetadataId == show.id && link.chosenAt == null && link.renamedAt == null
            if (!canChange || found == null || !found.isCertain) return@filter false
            val isOther = found.episodes.first().id != link.metadataId
            (isOther && (found.isByTitle || link.metadataId in ofFileIds)) || (link.id in uncertain && order.isConfirmed(name))
        }
        return Entry(
            order = order,
            files = files.associate { (link, name) -> link.id to name },
            revision = show.metadataRevision,
            createdAt = createdAt,
            refreshes = refreshes,
            toCorrect = toCorrect.map { (link, name) -> link to name.episode },
        )
    }

    private companion object {
        const val MAX_ENTRIES = 8
        val MAX_AGE = 30.seconds.inWholeMilliseconds
    }
}
