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
package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.db.MetadataDao
import anystream.db.ShowOrder
import anystream.db.ShowOrderDao
import anystream.db.isFromFile
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderOrder
import anystream.metadata.core.api.ProviderOrders
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.api.DEFAULT_EPISODE_ORDER
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The episodes of the files of a show, numbered like the files.
 *
 * @property order What the show has for each of the files.
 * @property absolute The same only for the files with absolute numbers, when they have an order of their own.
 * @property ofFiles Episodes that the provider doesn't have, but only the names of files.
 * @property waiting Why the episodes that aren't certain can't be told now.
 * @property waitsForAll Whether that includes all others.
 * @property hasChanged Whether the files turned out to be in another order than before.
 */
internal class SolvedShow(
    val stored: ShowOrder,
    private val order: EpisodeOrder,
    private val absolute: Map<NamedEpisode, FoundEpisodes>,
    val ofFiles: Set<MetadataId>,
    val waiting: WorkerOutcome.Failure?,
    private val waitsForAll: Boolean,
    val hasChanged: Boolean,
) {
    val isShowContradicted: Boolean get() = waiting == null && order.isShowContradicted

    operator fun get(file: NamedEpisode): FoundEpisodes? = absolute[file] ?: order[file]

    /** Whether the provider can be asked again by now. */
    fun isOutdated(now: Long): Boolean = waiting != null && (waiting !is WorkerOutcome.Failure.NotReady || now >= waiting.retryAt)

    fun isAbsolute(file: NamedEpisode): Boolean = file in absolute

    fun waitingFor(file: NamedEpisode): WorkerOutcome.Failure? = waiting?.takeIf { waitsForAll || get(file)?.isCertain != true }

    fun isConfirmed(file: NamedEpisode): Boolean = order.isConfirmed(file)

    fun isForeign(file: NamedEpisode): Boolean = file !in absolute && order.isForeign(file)
}

/**
 * Finds out in which order the files of a show are numbered, which can be another one than the show has here. The provider is only
 * asked for its orders when the files don't fit.
 */
internal class FileOrders(
    private val metadataDao: MetadataDao,
    private val showOrderDao: ShowOrderDao,
    private val core: CoreMetadataService,
) {
    private class Answer(
        val outcome: WorkerOutcome<ProviderOrders?>,
        val at: Long,
    ) {
        fun isCurrent(now: Long): Boolean {
            if (outcome is WorkerOutcome.Failure.NotReady) return now < outcome.retryAt
            val maxAge = if (outcome is WorkerOutcome.Success) 10.minutes else 20.seconds
            return now - at < maxAge.inWholeMilliseconds
        }
    }

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Only used with the lock of [EpisodeOrders]. */
    private val answers = LinkedHashMap<MetadataId, Answer>()

    suspend fun solve(
        show: Metadata,
        files: List<NamedEpisode>,
    ): SolvedShow {
        val (stored, all) = readEpisodes(show.id)
        val (ofFiles, episodes) = all.partition { it.isFromFile }
        val titles = listOf(show, metadataDao.findAsProvided(show)).mapNotNull { it.title }.distinct()
        val finder = OrderFinder(files, titles)
        var order = stored
        var orders: ProviderOrders? = null
        var failure: WorkerOutcome.Failure? = null

        suspend fun loadOrders(): ProviderOrders? {
            when (val outcome = findOrders(show)) {
                is WorkerOutcome.Success -> orders = outcome.value
                is WorkerOutcome.Failure -> failure = outcome
            }
            return orders
        }

        val fileOrder = stored.files
        // The show can still have to be moved to it.
        var numbered = when {
            fileOrder == null -> episodes.inDefaultOrder()
            fileOrder == stored.applied -> episodes
            else -> loadOrders()?.find(fileOrder)?.let { episodes.inOrder(it) } ?: episodes.inDefaultOrder()
        }
        val waitsForAll = failure != null

        var hasChanged = false
        if (!waitsForAll && !stored.isChosen && finder.hasMisfits(numbered)) {
            val better = (orders ?: loadOrders())?.let { finder.findBetter(it, stored.files, episodes) }
            if (better != null) {
                val changed = stored.withFiles(better, orders!!)
                if (showOrderDao.saveFound(show.id, changed.display, changed.files)) {
                    logger.info("The files of {} are in the order {}", show.title, better.name)
                    order = changed
                    numbered = episodes.inOrder(better)
                    hasChanged = true
                }
            }
        }

        var solved = EpisodeOrder(files, numbered, titles, orders.findOtherTitles(episodes))
        val absolute = HashMap<NamedEpisode, FoundEpisodes>()
        val open = files.filter { it.episode.isAbsolute && solved[it]?.isCertain != true }
        if (!waitsForAll && open.isNotEmpty() && numbered
                .mapNotNull { it.parentIndex }
                .filter { it > 0 }
                .toSet()
                .size > 1
        ) {
            val wasLoaded = orders != null
            val found = (orders ?: loadOrders())?.let { finder.findAbsolute(it, episodes) }
            if (found != null) {
                val inOneSeason = open.associateBy { it.copy(episode = it.episode.copy(seasonNumber = null)) }
                val ordered = EpisodeOrder(inOneSeason.keys.toList(), episodes.inOrder(found), titles, orders.findOtherTitles(episodes))
                inOneSeason.forEach { (name, file) -> ordered[name]?.let { absolute[file] = it } }
            }
            if (!wasLoaded && orders != null) solved = EpisodeOrder(files, numbered, titles, orders.findOtherTitles(episodes))
        }
        return SolvedShow(
            stored = order,
            order = solved,
            absolute = absolute,
            ofFiles = ofFiles.map { it.id }.toSet(),
            // Without other orders, files are matched as well as possible.
            waiting = failure?.takeIf { waitsForAll || it is WorkerOutcome.Failure.NotReady },
            waitsForAll = waitsForAll,
            hasChanged = hasChanged,
        )
    }

    /** They can be moved to another order meanwhile. */
    private suspend fun readEpisodes(showId: MetadataId): Pair<ShowOrder, List<Metadata>> {
        while (true) {
            val order = showOrderDao.find(showId)
            val episodes = metadataDao.findAllByRootIdAndType(showId, MediaType.TV_EPISODE)
            if (showOrderDao.find(showId) == order) return order to episodes
        }
    }

    private suspend fun findOrders(show: Metadata): WorkerOutcome<ProviderOrders?> {
        val remoteId = show.remoteId?.let(RemoteId::parse) ?: return WorkerOutcome.Success(null)
        val now = System.currentTimeMillis()
        answers.remove(show.id)?.takeIf { it.isCurrent(now) }?.let {
            answers[show.id] = it
            return it.outcome
        }
        return core.findOrders(remoteId).also { outcome ->
            answers[show.id] = Answer(outcome, System.currentTimeMillis())
            if (answers.size > MAX_ANSWERS) answers.remove(answers.keys.first())
        }
    }

    private fun ProviderOrders?.findOtherTitles(episodes: List<Metadata>): Map<MetadataId, String> {
        if (this == null) return emptyMap()
        val titles = otherTitles.mapKeys { (id) -> id.canonical }
        return episodes.mapNotNull { episode -> titles[episode.remoteId]?.let { episode.id to it } }.toMap()
    }

    private companion object {
        const val MAX_ANSWERS = 20
    }
}

/** With files that are numbered in the [order]. The show gets it too, unless it can't be shown. */
internal fun ShowOrder.withFiles(
    order: ProviderOrder,
    orders: ProviderOrders,
): ShowOrder {
    val id = order.id.takeIf { it != DEFAULT_EPISODE_ORDER }
    return copy(display = if (id == null || orders.isShowable(order)) id else display, files = id)
}
