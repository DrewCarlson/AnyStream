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

import anystream.metadata.core.episodeTitleKey
import anystream.metadata.core.episodeTitleKeys
import anystream.models.MetadataId
import anystream.models.OrderPlace
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus

private const val SPECIALS = 0
private const val FACTS_NEEDED = 2

/** An episode as the other program has it. */
internal class EpisodeThere(
    val id: Int,
    val season: Int,
    val number: Int,
    val title: String?,
    val airsOn: LocalDate?,
)

internal class EpisodeHere(
    val id: MetadataId,
    /** In the usual order, whatever is shown. */
    val season: Int,
    val number: Int,
    val title: String?,
    val airsOn: LocalDate?,
)

/** The episodes of a file that has the same path and size on both sides. */
internal class SharedFile(
    val there: Set<Int>,
    val here: Set<MetadataId>,
)

internal class EpisodeMap(
    /**
     * The episodes here by the ids of those there. Mostly it's one, and several when one file has them. Two of them can lead to the
     * same one for the same reason.
     */
    val certain: Map<Int, List<MetadataId>>,
    val unclear: List<UnclearEpisode>,
    /** Those that none there could be. */
    val onlyHere: Set<MetadataId>,
    /** Whether enough of the regular episodes are certain to believe the others. */
    val isPossible: Boolean,
    /** Whether TheTVDB's order could help. It's only worth a request then. */
    val needsAiredOrder: Boolean,
) {
    /** Those that could be one of the [unclear] ones. */
    val unclearHere: Set<MetadataId> = unclear.flatMapTo(mutableSetOf()) { it.candidates }
}

internal class UnclearEpisode(
    val episode: EpisodeThere,
    /** Everything that it could be, also when hardly anything says so. */
    val candidates: Set<MetadataId>,
    val reason: UnclearReason,
)

internal enum class UnclearReason(
    val text: String,
) {
    NOT_HERE("AnyStream doesn't have it."),
    NOT_ENOUGH("It isn't certain which episode it is in AnyStream."),
    CONTRADICTION("Not the same episode in AnyStream."),
    DIVIDED("Divided into other episodes in AnyStream."),
}

/**
 * Finds out which episodes of two programs are the same, as they can count them differently.
 *
 * It takes two facts that say the same, of the file, the number, the title and the date, and none that says something else. Everything else
 * is unclear, because a wrong episode would be downloaded or its file replaced later.
 */
internal object EpisodeMapper {
    /**
     * @param orders further ones of the library, like that of its files. The usual one always counts.
     * @param aired TheTVDB's order, which the program numbers by. Null when it wasn't loaded, see [EpisodeMap.needsAiredOrder].
     */
    fun map(
        there: List<EpisodeThere>,
        here: List<EpisodeHere>,
        files: List<SharedFile>,
        orders: List<List<OrderPlace>> = emptyList(),
        aired: List<OrderPlace>? = null,
    ): EpisodeMap = EpisodeMapping(there.distinctBy { it.id }, here.distinctBy { it.id }, files, orders, aired).solve()
}

private typealias Place = Pair<Int, Int>

private class EpisodeMapping(
    private val there: List<EpisodeThere>,
    private val here: List<EpisodeHere>,
    files: List<SharedFile>,
    orders: List<List<OrderPlace>>,
    aired: List<OrderPlace>?,
) {
    private val thereById = there.associateBy { it.id }
    private val hereById = here.associateBy { it.id }

    private val keysThere = there.associate { it.id to episodeTitleKey(it.title) }
    private val keysHere = here.associate { it.id to episodeTitleKey(it.title) }
    private val thereByTitle = there.groupBy({ keysThere[it.id] }, { it.id })
    private val hereByTitle = here.groupBy({ keysHere[it.id] }, { it.id })
    private val thereByDate = there.groupBy({ it.airsOn }, { it.id })
    private val hereByDate = here.groupBy({ it.airsOn }, { it.id })

    private val airedPlaces: Map<Place, List<MetadataId?>>? = aired?.byPlace()
    private val airedIds = aired.orEmpty().mapNotNullTo(mutableSetOf()) { it.episodeId }
    private val otherPlaces: List<Map<Place, List<MetadataId?>>> =
        listOf(here.groupBy({ Place(it.season, it.number) }, { it.id })) + orders.map { it.byPlace() }

    private val filesThere = mutableMapOf<Int, MutableSet<MetadataId>>()
    private val filesHere = mutableMapOf<MetadataId, MutableSet<Int>>()

    private val certain = mutableMapOf<Int, List<MetadataId>>()

    /** What isn't one episode on both sides. */
    private val dividedThere = mutableMapOf<Int, MutableSet<MetadataId>>()
    private val dividedHere = mutableSetOf<MetadataId>()

    init {
        findDividedTitles()
        files.forEach(::addFile)
    }

    fun solve(): EpisodeMap {
        val found = there
            .filter { it.id !in dividedThere }
            .mapNotNull { episode -> findPartner(episode)?.let { episode.id to it } }
        addUnique(found)
        there
            .filter { it.season != SPECIALS }
            .groupBy { it.season }
            .values
            .forEach(::addUnknownOnes)

        val certainHere = certain.values.flatten().toSet()
        val unclear = there.filter { it.id !in certain }.map { describe(it, certainHere) }
        val couldBe = unclear.flatMapTo(mutableSetOf()) { it.candidates }
        // Episodes that were only announced say nothing about how the show is numbered.
        val regular = there.filter { it.season != SPECIALS && !isBlank(it) }
        return EpisodeMap(
            certain = certain.toMap(),
            unclear = unclear,
            onlyHere = here.map { it.id }.filterTo(mutableSetOf()) { it !in certainHere && it !in couldBe },
            isPossible = regular.count { it.id in certain } * 2 >= regular.size,
            needsAiredOrder = airedPlaces == null && regular.any { it.id !in certain },
        )
    }

    private fun addFile(file: SharedFile) {
        val sideThere = file.there.mapNotNull(thereById::get).sortedWith(compareBy({ it.season }, { it.number }))
        val sideHere = file.here.mapNotNull(hereById::get).sortedWith(compareBy({ it.season }, { it.number }))
        // Its episodes aren't known on one of the sides.
        if (sideThere.size != file.there.size || sideHere.size != file.here.size || sideThere.isEmpty() || sideHere.isEmpty()) return
        if (sideThere.size == sideHere.size) {
            sideThere.zip(sideHere).forEach { (episode, other) -> addFilePair(episode.id, other.id) }
            return
        }
        for (episode in sideThere) for (other in sideHere) addFilePair(episode.id, other.id)
        val idsHere = sideHere.map { it.id }
        val isSame = when {
            sideThere.size == 1 -> hasTitlesOf(sideThere.single().title, sideHere.map { keysHere[it.id] })
            sideHere.size == 1 -> hasTitlesOf(sideHere.single().title, sideThere.map { keysThere[it.id] })
            else -> false
        }
        for (episode in sideThere) dividedThere.getOrPut(episode.id) { mutableSetOf() } += idsHere
        dividedHere += idsHere
        if (isSame && sideThere.none { it.id in certain } && certain.values.none { ids -> ids.any(idsHere::contains) }) {
            for (episode in sideThere) certain[episode.id] = idsHere
        }
    }

    private fun addFilePair(
        there: Int,
        here: MetadataId,
    ) {
        filesThere.getOrPut(there) { mutableSetOf() } += here
        filesHere.getOrPut(here) { mutableSetOf() } += there
    }

    /** "The Trial" can be "The Trial (1)" and "The Trial (2)" on the other side, or one that names both. */
    private fun findDividedTitles() {
        for (episode in there) {
            val parts = findParts(episode.title, hereByTitle, thereByTitle.keys) ?: continue
            dividedThere.getOrPut(episode.id) { mutableSetOf() } += parts
            dividedHere += parts
        }
        for (episode in here) {
            val parts = findParts(episode.title, thereByTitle, hereByTitle.keys) ?: continue
            for (part in parts) dividedThere.getOrPut(part) { mutableSetOf() } += episode.id
            dividedHere += episode.id
        }
    }

    private fun <T> findParts(
        title: String?,
        others: Map<String?, List<T>>,
        ownKeys: Set<String?>,
    ): List<T>? {
        val key = episodeTitleKey(title)
        if (key != null && key in others) return null
        return partsOf(title).find { parts -> parts.all { it in others && it !in ownKeys } }?.flatMap { others.getValue(it) }
    }

    private fun hasTitlesOf(
        title: String?,
        others: List<String?>,
    ): Boolean = null !in others && partsOf(title, others.size).any { it == others }

    /** What the titles would be if it was several episodes. */
    private fun partsOf(
        title: String?,
        count: Int = 2,
    ): List<List<String>> {
        val numbered = episodeTitleKey(title)?.let { key -> (1..count).map { "$key$it" } }
        return episodeTitleKeys(title).filter { it.distinct().size > 1 } + listOfNotNull(numbered)
    }

    /** Null when none or several are as good. */
    private fun findPartner(episode: EpisodeThere): MetadataId? =
        findStated(episode)
            .filter { !isContradicted(episode, it) && hasEnoughFacts(episode, hereById.getValue(it)) }
            .singleOrNull()

    /** All that at least one fact is for. */
    private fun findStated(episode: EpisodeThere): Set<MetadataId> =
        filesThere[episode.id].orEmpty() +
            findByNumber(episode) +
            keysThere[episode.id]?.let(hereByTitle::get).orEmpty() +
            findNear(episode)

    private fun findNear(episode: EpisodeThere): List<MetadataId> =
        episode.airsOn
            ?.around()
            ?.flatMap { hereByDate[it].orEmpty() }
            .orEmpty()

    private fun hasEnoughFacts(
        episode: EpisodeThere,
        other: EpisodeHere,
    ): Boolean {
        val hasFile = other.id in filesThere[episode.id].orEmpty()
        val hasNumber = other.id in findByNumber(episode)
        val hasTitle = isOnlyOneWithTitle(episode, other)
        val hasDate = isOnlyOneAtDate(episode, other)
        val facts = listOf(hasFile, hasNumber, hasTitle, hasDate).count { it }
        // The file was found by its name, so it can have the same wrong number.
        val isOnlyNumbered = hasFile && hasNumber && facts == FACTS_NEEDED
        return facts >= FACTS_NEEDED && !(isOnlyNumbered && looksDifferent(episode, other))
    }

    private fun isOnlyOneWithTitle(
        episode: EpisodeThere,
        other: EpisodeHere,
    ): Boolean {
        val key = keysThere[episode.id] ?: return false
        return key == keysHere[other.id] && thereByTitle[key]?.size == 1 && hereByTitle[key]?.size == 1
    }

    /** Some have the day of another time zone. In shows with an episode each day only the same day says something. */
    private fun isOnlyOneAtDate(
        episode: EpisodeThere,
        other: EpisodeHere,
    ): Boolean {
        val date = episode.airsOn ?: return false
        val otherDate = other.airsOn ?: return false
        if (date == otherDate) return thereByDate[date]?.size == 1 && hereByDate[date]?.size == 1
        return otherDate in date.around() &&
            date.around().sumOf { hereByDate[it].orEmpty().size } == 1 &&
            otherDate.around().sumOf { thereByDate[it].orEmpty().size } == 1
    }

    private fun looksDifferent(
        episode: EpisodeThere,
        other: EpisodeHere,
    ): Boolean {
        val title = keysThere[episode.id]
        val otherTitle = keysHere[other.id]
        val otherDate = other.airsOn
        return title != null && otherTitle != null && title != otherTitle &&
            episode.airsOn != null && otherDate != null && otherDate !in episode.airsOn.around()
    }

    /** Whether the file or the title of one of them is that of another episode. Another date alone says nothing. */
    private fun isContradicted(
        episode: EpisodeThere,
        other: MetadataId,
    ): Boolean {
        val titledHere = keysThere[episode.id]?.let(hereByTitle::get).orEmpty()
        val titledThere = keysHere[other]?.let(thereByTitle::get).orEmpty()
        val fileHere = filesThere[episode.id].orEmpty()
        val fileThere = filesHere[other].orEmpty()
        return other in dividedHere ||
            (titledHere.isNotEmpty() && other !in titledHere) ||
            (titledThere.isNotEmpty() && episode.id !in titledThere) ||
            (fileHere.isNotEmpty() && other !in fileHere) ||
            (fileThere.isNotEmpty() && episode.id !in fileThere)
    }

    /** Specials have other numbers everywhere. */
    private fun findByNumber(episode: EpisodeThere): Set<MetadataId> =
        if (episode.season == SPECIALS) {
            emptySet()
        } else {
            (listOfNotNull(airedPlaces) + otherPlaces).mapNotNullTo(mutableSetOf()) { findIn(it, episode) }
        }

    /** The program counts by TheTVDB's order, so what that one says about a number or an episode can't be replaced by another order. */
    private fun findIn(
        places: Map<Place, List<MetadataId?>>,
        episode: EpisodeThere,
    ): MetadataId? {
        val place = Place(episode.season, episode.number)
        val isOther = airedPlaces != null && places !== airedPlaces
        if (isOther && place in airedPlaces.orEmpty()) return null
        val id = places[place]?.singleOrNull()?.takeIf { (hereById[it]?.season ?: SPECIALS) != SPECIALS }
        return id?.takeUnless { isOther && it in airedIds }
    }

    /** Two that lead to the same one are both unclear. */
    private fun addUnique(found: List<Pair<Int, MetadataId>>) {
        val count = found.groupingBy { it.second }.eachCount()
        for ((episode, other) in found) if (count[other] == 1) certain[episode] = listOf(other)
    }

    /**
     * Announced episodes have neither a title nor a date. They're certain when all others of their season are, and have the same numbers
     * in the same order.
     */
    private fun addUnknownOnes(season: List<EpisodeThere>) {
        val taken = certain.values.flatten().toSet()
        for (places in listOfNotNull(airedPlaces) + otherPlaces) {
            val (known, unknown) = season.partition { episode ->
                episode.id in certain || !(isBlank(episode) || findIn(places, episode)?.let { isBlank(hereById.getValue(it)) } == true)
            }
            if (unknown.isEmpty() || known.isEmpty()) continue
            val isSameOrder = known.all { episode -> certain[episode.id]?.singleOrNull()?.let { it == findIn(places, episode) } == true }
            if (!isSameOrder) continue
            val found = unknown.mapNotNull { episode ->
                findIn(places, episode)
                    ?.takeIf { it !in taken && episode.id !in dividedThere && !isContradicted(episode, it) }
                    ?.let { episode.id to it }
            }
            addUnique(found)
            return
        }
    }

    private fun isBlank(episode: EpisodeThere): Boolean = keysThere[episode.id] == null && episode.airsOn == null

    private fun isBlank(episode: EpisodeHere): Boolean = keysHere[episode.id] == null && episode.airsOn == null

    private fun describe(
        episode: EpisodeThere,
        certainHere: Set<MetadataId>,
    ): UnclearEpisode {
        val divided = dividedThere[episode.id].orEmpty()
        val place = Place(episode.season, episode.number)
        val numbered = (listOfNotNull(airedPlaces) + otherPlaces).flatMap { it[place].orEmpty() }.filterNotNull().filter { it in hereById }
        val stated = findStated(episode)
        val candidates = divided + stated + numbered - certainHere
        val reason = when {
            divided.isNotEmpty() -> UnclearReason.DIVIDED
            candidates.isEmpty() -> UnclearReason.NOT_HERE
            stated.any { hasEnoughFacts(episode, hereById.getValue(it)) && isContradicted(episode, it) } -> UnclearReason.CONTRADICTION
            else -> UnclearReason.NOT_ENOUGH
        }
        return UnclearEpisode(episode, candidates, reason)
    }
}

private fun List<OrderPlace>.byPlace(): Map<Place, List<MetadataId?>> = groupBy({ Place(it.season, it.number) }, { it.episodeId })

private fun LocalDate.around(): List<LocalDate> = listOf(minus(1, DateTimeUnit.DAY), this, plus(1, DateTimeUnit.DAY))
