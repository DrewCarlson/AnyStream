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

import anystream.db.EpisodeNumber
import anystream.db.EpisodePlace
import anystream.db.defaultNumber
import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.metadata.core.api.ProviderOrder
import anystream.metadata.core.api.ProviderOrders
import anystream.metadata.core.episodeTitleKey
import anystream.metadata.core.episodeTitleKeys
import anystream.models.Metadata
import anystream.models.api.EpisodeOrderKind

/** So many files have to speak for another order at least. */
internal const val MIN_EVIDENCE = 3

/** With the numbers of the provider, however the show is arranged here. */
internal fun List<Metadata>.inDefaultOrder(): List<Metadata> =
    map { episode -> episode.defaultNumber?.let { episode.copy(parentIndex = it.season, index = it.episode) } ?: episode }

/** Where it has the episodes that the show has too. */
internal val ProviderOrder.places: List<EpisodePlace>
    get() = episodes.mapNotNull { place -> place.remoteId?.let { EpisodePlace(place.seasonNumber, place.episodeNumber, it.canonical) } }

/** Only the episodes that an order with these [places] has, and the specials when it doesn't have any. */
internal fun List<Metadata>.inOrder(places: List<EpisodePlace>): List<Metadata> {
    val episodes = associateBy { it.remoteId }
    val placed = places.mapNotNull { place -> episodes[place.remoteId]?.copy(parentIndex = place.season, index = place.episode) }
    if (places.any { it.season == 0 }) return placed
    val ids = placed.map { it.id }.toSet()
    return placed + inDefaultOrder().filter { it.parentIndex == 0 && it.id !in ids }
}

/**
 * The season behind the last one of an order, where the show has the episodes that aren't in it. Its numbers mean nothing in
 * the names of files. Null when the order has all of them.
 */
internal fun List<Metadata>.findSeasonOfOthers(places: List<EpisodePlace>): Int? {
    val regular = places.filter { it.season > 0 }
    val placed = places.map { it.remoteId }.toSet()
    val hasOthers = any { it.remoteId != null && it.remoteId !in placed && it.defaultNumber?.season != 0 } ||
        regular.distinctBy { it.season to it.episode }.size < regular.size
    return if (hasOthers) (regular.maxOfOrNull { it.season } ?: 0) + 1 else null
}

/** Whether the seasons of the [order] can be shown. One giant season with everything helps nobody to find an episode. */
internal fun ProviderOrders.isShowable(order: ProviderOrder): Boolean =
    order.kind != EpisodeOrderKind.ABSOLUTE && (order.seasonCount > 1 || default.seasonCount <= 1)

/** Whether the number counts through all seasons, like in "Show - 0123". */
internal val EpisodeFile.isAbsolute: Boolean get() = episodeNumber == null && absoluteNumber != null

/**
 * Compares the names of the [files] of a show with the ways to number its episodes. Specials are left out, as their numbers are
 * different everywhere.
 *
 * @param ignoredTitles aren't titles of episodes.
 */
internal class OrderFinder(
    files: List<NamedEpisode>,
    ignoredTitles: List<String>,
) {
    /** The titles by number. Each episode has an id, by which orders can be compared. */
    private class Numbering(
        val episodes: Map<EpisodeNumber, List<Place>>,
    ) {
        val titles: Set<String> = episodes.values.flatMap { places -> places.flatMap { it.titles } }.toSet()
        val lastNumber: Int = episodes.keys.maxOfOrNull { it.episode } ?: 0
    }

    private class Place(
        val id: String,
        val titles: Set<String>,
        /** Whether the show has it, and not only the order. */
        val isKnown: Boolean,
    )

    private inner class File(
        val numbers: List<EpisodeNumber>,
        /** Of its folder or name, also when the numbers count through all seasons. */
        val season: Int?,
        names: List<NamedEpisode>,
    ) {
        /** What the title can stand for: one episode, or all of several. Copies of a file can have different ones. */
        val titles: List<List<String>> = names
            .flatMap { name -> listOfNotNull(episodeTitleKey(name.title)?.let(::listOf)) + episodeTitleKeys(name.title) }
            .filter { keys -> keys.none { it in ignored } }
            .distinct()
    }

    /** @property places the ids of the episodes that each file would have. */
    private class Fit(
        val missing: Set<File>,
        val known: Set<File>,
        val confirmed: Set<File>,
        val places: List<List<String>>,
        val found: Set<File>,
    ) {
        val score: Int get() = confirmed.size - missing.size
    }

    private val ignored = ignoredTitles.mapNotNull(::episodeTitleKey).toSet()
    private val numbered = files.toFiles { episode ->
        val season = episode.seasonNumber?.takeIf { it > 0 }
        val number = episode.episodeNumber
        if (season == null || number == null) null else season to number
    }
    private val absolute = files.toFiles { episode -> episode.absoluteNumber?.takeIf { episode.isAbsolute }?.let { 1 to it } }

    private fun List<NamedEpisode>.toFiles(numberOf: (EpisodeFile) -> Pair<Int, Int>?): List<File> =
        mapNotNull { name ->
            val (season, first) = numberOf(name.episode) ?: return@mapNotNull null
            val last = maxOf(first, name.episode.lastEpisodeNumber ?: first)
            (first..last).map { EpisodeNumber(season, it) } to name
        }.groupBy({ (numbers, name) -> numbers to name.episode.seasonNumber }, { it.second })
            .map { (key, names) -> File(key.first, key.second, names) }

    /** Whether enough files have a number that isn't there, or the title of another one of the [episodes]. */
    fun hasMisfits(episodes: List<Metadata>): Boolean {
        if (numbered.size < MIN_EVIDENCE) return false
        val fit = numbered.fit(episodes.toNumbering(emptyMap()))
        return (fit.missing + (fit.known - fit.confirmed)).size >= MIN_EVIDENCE
    }

    /**
     * Another order that clearly fits better than the one with the id [currentId], going by the titles in the names, or by the
     * numbers when only a single order has all of them. Null without enough evidence, or when several orders fit alike. No
     * file loses an episode that has its title.
     *
     * @param episodes of the show in any order.
     */
    fun findBetter(
        orders: ProviderOrders,
        currentId: String?,
        episodes: List<Metadata>,
    ): ProviderOrder? {
        val currentOrder = currentId?.let(orders::find) ?: orders.default
        val titles = orders.findTitles(episodes)
        val current = numbered.fit(currentOrder.toNumbering(titles))
        val candidates = (listOf(orders.default) + orders.others)
            .filter { it !== currentOrder }
            .map {
                it to
                    numbered.fit(it.toNumbering(titles))
            }.filter { (_, fit) ->
                fit.confirmed.containsAll(current.confirmed) && fit.missing.size <= current.missing.size &&
                    fit.isBelievable()
            }

        val titled = candidates.filter { (_, fit) ->
            fit.confirmed.size - current.confirmed.size >= MIN_EVIDENCE && fit.confirmed.size * 5 >= fit.known.size * 4
        }
        if (titled.isNotEmpty()) {
            val most = titled.maxOf { (_, fit) -> fit.confirmed.size }
            return titled.filter { (_, fit) -> fit.confirmed.size == most }.singleOrder()
        }
        val complete = candidates.filter { (_, fit) ->
            val gained = current.missing.count { it in fit.found }
            fit.missing.isEmpty() && gained >= MIN_EVIDENCE && gained * 10 >= numbered.size
        }
        // An order with episodes that the show doesn't have is one of another version.
        val most = complete.maxOfOrNull { (_, fit) -> fit.found.size }
        return complete.filter { (_, fit) -> fit.found.size == most }.singleOrder()
    }

    /**
     * How many more files fit the order [next] than the one with the id [currentId], negative when it has fewer of their numbers
     * and titles. What [findBetter] returns always gains at least [MIN_EVIDENCE].
     *
     * @param episodes of the show in any order.
     */
    fun findGain(
        orders: ProviderOrders,
        currentId: String?,
        next: ProviderOrder,
        episodes: List<Metadata>,
    ): Int {
        val current = currentId?.let(orders::find) ?: orders.default
        val titles = orders.findTitles(episodes)
        return numbered.fit(next.toNumbering(titles)).score - numbered.fit(current.toNumbering(titles)).score
    }

    /**
     * The order that the files with absolute numbers follow, as a single season. Null when there is none, or when several
     * number these files differently and their titles don't tell which one is right. Then it only has the episodes that all of
     * them agree about.
     *
     * @param numbered the [episodes] with the numbers that the other files have. A folder of a season only has its episodes.
     */
    fun findAbsolute(
        orders: ProviderOrders,
        episodes: List<Metadata>,
        numbered: List<Metadata>,
    ): ProviderOrder? {
        val titles = orders.findTitles(episodes)
        val seasons = numbered.groupBy({ it.remoteId }, { it.parentIndex })
        val numbers = numbered.map { it.parentIndex to it.index }.toSet()
        // The numbers of some seasons start again.
        val files = absolute.filter { file -> file.season == null || (file.season to file.numbers.first().episode) !in numbers }
        val candidates = orders.others
            .filter { it.kind == EpisodeOrderKind.ABSOLUTE }
            .mapNotNull { it.toSingleSeason() }
            .mapNotNull { order ->
                val numbering = order.toNumbering(titles)
                val fit = files.filterNot { it.isOfOtherSeason(numbering, seasons) }.fit(numbering)
                // The newest episodes can be missing.
                val hasGaps = fit.missing.any { file -> file.numbers.first().episode <= numbering.lastNumber }
                if (hasGaps || fit.found.isEmpty() || fit.confirmed.size * 2 < fit.known.size) null else order to fit
            }
        candidates.singleOrder()?.let { return it }
        val best = candidates.maxByOrNull { (_, fit) -> fit.confirmed.size } ?: return null
        val alike = candidates.filter { (_, fit) -> best.second.confirmed.size - fit.confirmed.size < MIN_EVIDENCE }
        return alike.singleOrder() ?: alike.map { it.first }.commonOrder()
    }

    /** What orders that only differ in a few episodes have in common. */
    private fun List<ProviderOrder>.commonOrder(): ProviderOrder? {
        val numbers = map { order -> order.episodes.associate { it.episodeNumber to it.remoteId } }
        val shared = numbers
            .map { it.entries }
            .reduce { all, entries -> all.filter { it in entries }.toSet() }
            .map { it.key }
            .toSet()
        if (numbers.any { shared.size * 10 < it.size * 9 }) return null
        return first().let { order -> order.copy(episodes = order.episodes.filter { it.episodeNumber in shared }) }
    }

    private fun File.isOfOtherSeason(
        numbering: Numbering,
        seasons: Map<String?, List<Int?>>,
    ): Boolean =
        season != null && numbers.any { number -> numbering.episodes[number].orEmpty().any { season !in seasons[it.id].orEmpty() } }

    /** Files with many titles that this show doesn't have are probably of another one. */
    private fun Fit.isBelievable(): Boolean {
        val titled = numbered.count { it.titles.isNotEmpty() }
        return titled < MIN_EVIDENCE || (known.size * 4 >= titled && confirmed.size * 2 >= known.size)
    }

    /** Different orders can have the same episodes for all files. */
    private fun List<Pair<ProviderOrder, Fit>>.singleOrder(): ProviderOrder? =
        takeIf { map { (_, fit) -> fit.places }.distinct().size == 1 }?.first()?.first

    private fun List<File>.fit(numbering: Numbering): Fit {
        val places = associateWith { file -> file.numbers.map { numbering.episodes[it].orEmpty() } }
        val known = filter { file -> file.titles.any { keys -> keys.all { it in numbering.titles } } }
        val confirmed = known.filter { file ->
            val titles = places
                .getValue(file)
                .flatten()
                .flatMap { it.titles }
                .toSet()
            file.titles.any { titles.containsAll(it) }
        }
        return Fit(
            missing = filter { file -> places.getValue(file).any { it.isEmpty() } }.toSet(),
            known = known.toSet(),
            confirmed = confirmed.toSet(),
            places = places.values.map { found -> found.flatten().map { it.id } },
            found = filter { file -> places.getValue(file).all { found -> found.any { it.isKnown } } }.toSet(),
        )
    }

    private fun List<Metadata>.toNumbering(otherTitles: Map<String, Set<String>>): Numbering =
        Numbering(
            filter { it.parentIndex != null && it.index != null }.groupBy(
                { EpisodeNumber(it.parentIndex!!, it.index!!) },
                { episode ->
                    val key = episode.remoteId ?: episode.id.value
                    Place(key, otherTitles[key].orEmpty() + setOfNotNull(episodeTitleKey(episode.title)), isKnown = true)
                },
            ),
        )

    private fun ProviderOrder.toNumbering(titles: Map<String, Set<String>>): Numbering =
        Numbering(
            episodes.groupBy({ EpisodeNumber(it.seasonNumber, it.episodeNumber) }) { place ->
                val remoteId = place.remoteId?.canonical
                val title = episodeTitleKey(place.title)
                Place(remoteId ?: "extra/$title", titles[remoteId].orEmpty() + setOfNotNull(title), isKnown = remoteId in titles)
            },
        )

    /** All titles of the [episodes] by the id that the provider has for them. */
    private fun ProviderOrders.findTitles(episodes: List<Metadata>): Map<String, Set<String>> {
        val others = otherTitles.mapKeys { (id) -> id.canonical }
        return episodes.filter { it.remoteId != null }.associate { episode ->
            episode.remoteId!! to listOfNotNull(episodeTitleKey(episode.title), episodeTitleKey(others[episode.remoteId])).toSet()
        }
    }

    /** Null when its numbers start again in every season. */
    private fun ProviderOrder.toSingleSeason(): ProviderOrder? {
        val regular = episodes.filter { it.seasonNumber > 0 }
        val isContinuous = regular.groupBy { it.episodeNumber }.values.all { places -> places.distinctBy { it.seasonNumber }.size == 1 }
        return if (isContinuous) copy(episodes = regular.map { it.copy(seasonNumber = 1) }) else null
    }
}
