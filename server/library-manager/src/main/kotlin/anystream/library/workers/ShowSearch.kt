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
import anystream.commands.WorkerOutcome
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.QueriedEpisode
import anystream.models.MediaKind
import anystream.models.RemoteId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Asks for a show once per run, no matter how many of its files are identified. */
internal class ShowSearch(
    private val core: CoreMetadataService,
) {
    private data class Key(
        val folder: ShowFolder,
        val rootJobId: JobId,
        val relatedTo: RemoteId? = null,
        val season: Int? = null,
    )

    private class Answer(
        val outcome: WorkerOutcome<List<ProviderMatch>>,
        val at: Long,
    ) {
        fun isCurrent(now: Long): Boolean {
            // All files of the show wait for the same time.
            if (outcome is WorkerOutcome.Failure.NotReady) return now < outcome.retryAt
            // The files of a show fail together, their next attempts are later.
            val maxAge = if (outcome is WorkerOutcome.Success) 10.minutes else 20.seconds
            return now - at < maxAge.inWholeMilliseconds
        }
    }

    private class Search {
        val lock = Mutex()
        var answer: Answer? = null
    }

    private val lock = Mutex()
    private val searches = LinkedHashMap<Key, Search>()

    /** @param episodes what the names of the files in [folder] tell, only used for a new search. */
    suspend fun find(
        folder: ShowFolder,
        rootJobId: JobId,
        episodes: suspend () -> List<QueriedEpisode>,
    ): WorkerOutcome<List<ProviderMatch>> =
        find(Key(folder, rootJobId)) {
            ProviderQuery(
                mediaKind = MediaKind.TV,
                text = folder.name,
                year = folder.year,
                firstResultOnly = true,
                episodes = episodes(),
            )
        }

    /**
     * Another show that has the [episodes] of a season, which the one with the id [relatedTo] and the [title] doesn't have.
     *
     * @param folder of the season.
     */
    suspend fun findRelated(
        title: String,
        relatedTo: RemoteId,
        folder: Path,
        season: Int?,
        rootJobId: JobId,
        episodes: List<QueriedEpisode>,
    ): WorkerOutcome<List<ProviderMatch>> =
        find(Key(ShowFolder(folder, title, year = null), rootJobId, relatedTo, season)) {
            ProviderQuery(
                mediaKind = MediaKind.TV,
                text = title,
                firstResultOnly = true,
                episodes = episodes,
                relatedTo = relatedTo,
            )
        }

    private suspend fun find(
        key: Key,
        query: suspend () -> ProviderQuery,
    ): WorkerOutcome<List<ProviderMatch>> {
        val search = lock.withLock {
            val known = searches.remove(key) ?: Search()
            searches[key] = known
            if (searches.size > MAX_SEARCHES) searches.remove(searches.keys.first())
            known
        }
        return search.lock.withLock {
            search.answer?.takeIf { it.isCurrent(System.currentTimeMillis()) }?.let { return@withLock it.outcome }
            core.search(query()).also { search.answer = Answer(it, System.currentTimeMillis()) }
        }
    }

    private companion object {
        const val MAX_SEARCHES = 100
    }
}
