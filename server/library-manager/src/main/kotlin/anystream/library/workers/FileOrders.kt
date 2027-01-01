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
import anystream.metadata.core.episodeTitleKey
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
 * @property others Episodes that the order of the files doesn't have.
 * @property ofFiles Episodes that the provider doesn't have, but only the names of files.
 * @property isOfFolder Whether only this folder has the order of these files, because those in other folders of the show have
 * a different one.
 * @property waiting Why the episodes that aren't certain can't be told now.
 */
internal class SolvedShow(
    val stored: ShowOrder,
    private val order: EpisodeOrder,
    private val absolute: Map<NamedEpisode, FoundEpisodes>,
    private val others: Map<NamedEpisode, FoundEpisodes>,
    val ofFiles: Set<MetadataId>,
    val isOfFolder: Boolean,
    val waiting: WorkerOutcome.Failure?,
) {
    val isShowContradicted: Boolean get() = waiting == null && order.isShowContradicted

    operator fun get(file: NamedEpisode): FoundEpisodes? = absolute[file] ?: others[file] ?: order[file]

    /** Whether the provider can be asked again by now. */
    fun isOutdated(now: Long): Boolean = waiting != null && (waiting !is WorkerOutcome.Failure.NotReady || now >= waiting.retryAt)

    fun isAbsolute(file: NamedEpisode): Boolean = file in absolute

    fun waitingFor(file: NamedEpisode): WorkerOutcome.Failure? = waiting?.takeIf { get(file)?.isCertain != true }

    fun isConfirmed(file: NamedEpisode): Boolean = order.isConfirmed(file)

    fun isForeign(file: NamedEpisode): Boolean = file !in absolute && file !in others && order.isForeign(file)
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
        /** Of the show. A new one can have new episodes, which the orders have as well. */
        val revision: Int?,
    ) {
        fun isCurrent(
            now: Long,
            revision: Int?,
        ): Boolean {
            if (outcome is WorkerOutcome.Failure.NotReady) return now < outcome.retryAt
            if (revision != this.revision) return false
            val maxAge = if (outcome is WorkerOutcome.Success) 10.minutes else 20.seconds
            return now - at < maxAge.inWholeMilliseconds
        }
    }

    private val logger = LoggerFactory.getLogger(this::class.java)

    private val answers = LinkedHashMap<MetadataId, Answer>()

    /**
     * @param files of the [show] in one folder.
     * @param findOtherFiles those in each of its other folders, which only matter when [files] are in another order than the show.
     */
    suspend fun solve(
        show: Metadata,
        files: List<NamedEpisode>,
        findOtherFiles: suspend () -> List<List<NamedEpisode>>,
    ): SolvedShow {
        val (stored, all) = readEpisodes(show.id)
        val (ofFiles, episodes) = all.partition { it.isFromFile }
        val titles = listOf(show, metadataDao.findAsProvided(show)).mapNotNull { it.title }.distinct()
        val finder = OrderFinder(files, titles)
        var order = stored
        var isOfFolder = false
        var orders: ProviderOrders? = null
        var failure: WorkerOutcome.Failure? = null

        suspend fun loadOrders(): ProviderOrders? {
            when (val outcome = findOrders(show)) {
                is WorkerOutcome.Success -> orders = outcome.value
                is WorkerOutcome.Failure -> failure = outcome
            }
            return orders
        }

        // The show can be arranged differently, or still have to be moved to the order of the files.
        val places = showOrderDao.findFilePlaces(show.id)
        var numbered = if (places == null) episodes.inDefaultOrder() else episodes.inOrder(places)
        val fileOrder = stored.files
        if (fileOrder != null && files.any { numbered.findEpisodes(it.episode) == null }) {
            // The order can have got new episodes. The places stay when the provider doesn't have it anymore.
            val current = loadOrders()?.find(fileOrder)?.places
            if (current != null && current != places) {
                showOrderDao.saveFilePlaces(show.id, fileOrder, current)
                numbered = episodes.inOrder(current)
            }
        }

        if (!stored.isChosen && finder.hasMisfits(numbered)) {
            val better = (orders ?: loadOrders())?.let { finder.findBetter(it, stored.files, episodes) }
            if (better != null) {
                val known = orders!!
                val gain = finder.findGain(known, stored.files, better, episodes)
                val gains = findOtherFiles().map { OrderFinder(it, titles).findGain(known, stored.files, better, episodes) }
                // Editions can have different orders, and the show would change between them forever. It only gets one that
                // fits more of all its files than before.
                isOfFolder = gains.any { it <= -MIN_EVIDENCE } || gain + gains.sum() <= 0
                val changed = stored.withFiles(better, known)
                if (isOfFolder) {
                    numbered = episodes.inOrder(better.places)
                } else if (showOrderDao.saveFound(show.id, changed.display, changed.files, better.places)) {
                    logger.info("The files of {} are in the order {}", show.title, better.name)
                    order = changed
                    numbered = episodes.inOrder(better.places)
                }
            }
        }

        var solved = EpisodeOrder(files, numbered, titles, orders.findOtherTitles(episodes))
        val absolute = HashMap<NamedEpisode, FoundEpisodes>()
        val open = files.filter { it.episode.isAbsolute && solved[it]?.isCertain != true }
        val hasSeasons = numbered
            .mapNotNull { it.parentIndex }
            .filter { it > 0 }
            .distinct()
            .size > 1
        if (open.isNotEmpty() && hasSeasons) {
            val wasLoaded = orders != null
            val found = (orders ?: loadOrders())?.let { finder.findAbsolute(it, episodes, numbered) }
            if (found != null) {
                val seasons = numbered.groupBy({ it.id }, { it.parentIndex })
                val inOneSeason = open.associateBy { it.copy(episode = it.episode.copy(seasonNumber = null)) }
                val regular = episodes.inOrder(found.places).filter { it.parentIndex != 0 }
                val ordered = EpisodeOrder(inOneSeason.keys.toList(), regular, titles, orders.findOtherTitles(episodes))
                inOneSeason.forEach { (name, file) ->
                    val season = file.episode.seasonNumber
                    val match = ordered[name] ?: return@forEach
                    // The folder of a season doesn't have the episodes of others.
                    if (season == null || match.episodes.all { season in seasons[it.id].orEmpty() }) absolute[file] = match
                }
            }
            if (!wasLoaded && orders != null) solved = EpisodeOrder(files, numbered, titles, orders.findOtherTitles(episodes))
        }
        return SolvedShow(
            stored = order,
            order = solved,
            absolute = absolute,
            others = if (order.files == null && !isOfFolder) emptyMap() else findOthers(files, episodes, numbered, solved),
            ofFiles = ofFiles.map { it.id }.toSet(),
            isOfFolder = isOfFolder,
            // Without other orders, files are matched as well as possible.
            waiting = failure?.takeIf { it is WorkerOutcome.Failure.NotReady },
        )
    }

    /**
     * What the open [files] are among the [episodes] that aren't [numbered] in their order. Only a title is certain. A season that
     * the order doesn't have yet is probably numbered like the default one.
     */
    private fun findOthers(
        files: List<NamedEpisode>,
        episodes: List<Metadata>,
        numbered: List<Metadata>,
        solved: EpisodeOrder,
    ): Map<NamedEpisode, FoundEpisodes> {
        val placed = numbered.map { it.id }.toSet()
        val others = episodes.filter { it.id !in placed }.inDefaultOrder()
        if (others.isEmpty()) return emptyMap()
        val knownTitles = numbered.mapNotNull { episodeTitleKey(it.title) }.toSet()
        val byTitle = others.groupBy { episodeTitleKey(it.title) }.filterKeys { it != null && it !in knownTitles }
        val filesByTitle = files.groupBy { episodeTitleKey(it.title) }
        val lastSeason = numbered.maxOfOrNull { it.parentIndex ?: 0 } ?: 0

        fun findByTitle(file: NamedEpisode): FoundEpisodes? {
            val title = episodeTitleKey(file.title)?.takeIf { it.isDistinctiveTitle() || solved.isConfirmed(file) } ?: return null
            // A title of several numbers isn't the one of an episode.
            if (filesByTitle.getValue(title).distinctBy { it.episode }.size > 1) return null
            return byTitle[title]?.singleOrNull()?.let {
                FoundEpisodes(listOf(it), isCertain = true, isByTitle = true, hasSameTitle = true)
            }
        }

        fun findByNumber(file: NamedEpisode): FoundEpisodes? {
            val season = file.episode.seasonNumber?.takeIf { it == 0 || it > lastSeason } ?: return null
            return others
                .takeIf { solved[file] == null && file.episode.episodeNumber != null }
                ?.filter { it.parentIndex == season }
                ?.findEpisodes(file.episode)
                ?.copy(isCertain = false, canBeOutdated = true)
        }
        return files
            .filter { solved[it]?.isCertain != true }
            .mapNotNull { file -> (findByTitle(file) ?: findByNumber(file))?.let { file to it } }
            .toMap()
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
        val known = synchronized(answers) { answers[show.id] }
        if (known?.isCurrent(now, show.metadataRevision) == true) return known.outcome
        val latest = core.findOrders(remoteId)
        // An older answer is better than none while the provider can't be reached.
        val isOlderUsed = latest is WorkerOutcome.Failure.ProviderFailure &&
            known?.outcome is WorkerOutcome.Success && known.revision == show.metadataRevision
        return (if (isOlderUsed) known.outcome else latest).also { outcome ->
            synchronized(answers) {
                answers.remove(show.id)
                answers[show.id] = Answer(outcome, System.currentTimeMillis(), show.metadataRevision)
                if (answers.size > MAX_ANSWERS) answers.remove(answers.keys.first())
            }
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
