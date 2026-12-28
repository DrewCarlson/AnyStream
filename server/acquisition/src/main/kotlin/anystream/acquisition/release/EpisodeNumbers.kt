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
package anystream.acquisition.release

import anystream.models.MetadataId
import kotlinx.datetime.LocalDate

/** An episode with its numbers in one order of a show. */
data class NumberedEpisode(
    val id: MetadataId,
    /** 0 for specials. */
    val season: Int,
    val number: Int,
    /** Counted through all seasons. */
    val absolute: Int? = null,
    val airDate: LocalDate? = null,
    val title: String? = null,
)

/** So many ways to read several numbers are enough to know that nobody can tell. */
private const val MAX_READINGS = 16

/** One way to divide a show into seasons, like the default order of a database or the one in which it aired. */
class NumberedOrder(
    val id: String,
    episodes: List<NumberedEpisode>,
    /** The seasons and numbers of episodes that this order has and the server doesn't. */
    private val missing: Set<Pair<Int, Int>> = emptySet(),
) {
    val episodes: List<NumberedEpisode> = episodes.sortedWith(compareBy(NumberedEpisode::season, NumberedEpisode::number))
    internal val regular = this.episodes.filter { it.season > 0 }
    internal val seasons: Set<Int> = regular.map { it.season }.toSet()
    private val byNumber = this.episodes.groupBy { it.season to it.number }

    /** Counted here when the database has no such numbers. Null for an episode that the server doesn't have. */
    private val byAbsolute: Map<Int, List<NumberedEpisode?>> =
        if (regular.any { it.absolute != null }) {
            regular.filter { it.absolute != null }.groupBy { it.absolute!! }
        } else {
            val places = buildList<Pair<Pair<Int, Int>, NumberedEpisode?>> {
                regular.forEach { add((it.season to it.number) to it) }
                missing.filter { (season) -> season > 0 }.forEach { add(it to null) }
            }
            places
                .sortedWith(compareBy({ it.first.first }, { it.first.second }))
                .withIndex()
                .associate { (index, place) -> index + 1 to listOf(place.second) }
        }

    /** Several when episodes have the same number, empty when one of the numbers has none. */
    internal fun find(
        season: Int,
        numbers: List<Int>,
    ): List<List<NumberedEpisode>> = combine(numbers.map { byNumber[season to it].orEmpty() })

    internal fun findAbsolute(numbers: List<Int>): List<List<NumberedEpisode>> =
        combine(numbers.map { byAbsolute[it].orEmpty().filterNotNull() })

    internal fun findAbsoluteOf(id: MetadataId): Int? =
        byAbsolute.entries.firstOrNull { (_, episodes) -> episodes.any { it?.id == id } }?.key

    /** Whether one of the numbers belongs to an episode that the server doesn't have. */
    internal fun hasMissing(
        episodes: ReleaseEpisodes,
        namedSeason: Int?,
    ): Boolean {
        fun isMissing(absolute: Int) = byAbsolute[absolute]?.contains(null) == true
        return when (episodes) {
            is ReleaseEpisodes.Numbers -> {
                episodes.episodes.any { (episodes.season to it) in missing } || episodes.absolute.any(::isMissing)
            }

            is ReleaseEpisodes.Absolute -> {
                episodes.episodes.any { if (namedSeason == null) isMissing(it) else (namedSeason to it) in missing }
            }

            is ReleaseEpisodes.Parts -> {
                episodes.parts.any { part -> missing.any { it.first > 0 && it.second == part } }
            }

            // Without a number. The files of a season are looked at one by one.
            is ReleaseEpisodes.AirDate, is ReleaseEpisodes.Seasons, ReleaseEpisodes.CompleteSeries, is ReleaseEpisodes.Special -> {
                false
            }
        }
    }

    private fun combine(choices: List<List<NumberedEpisode>>): List<List<NumberedEpisode>> =
        choices.fold(listOf(emptyList())) { readings, episodes ->
            readings.flatMap { reading -> episodes.map { reading + it } }.take(MAX_READINGS)
        }

    internal fun findSeasons(seasons: List<Int>): List<NumberedEpisode>? =
        seasons.flatMap { season -> episodes.filter { it.season == season }.ifEmpty { return null } }
}

/**
 * Finds the episodes of a release in all [orders] of a show. Databases and groups number some shows in different ways. When the
 * orders disagree, the [confirmedOrderId] decides, then the title of the episode, and otherwise nobody.
 */
class EpisodeNumbers(
    private val orders: List<NumberedOrder>,
    /** The order that a person chose for the releases of this show, or that earlier ones had. */
    private val confirmedOrderId: String? = null,
) {
    /** The same orders, of which a person has chosen one. */
    fun withConfirmedOrder(id: String): EpisodeNumbers = EpisodeNumbers(orders, id)

    /** The episode in every order that has it, the confirmed one first. */
    internal fun findNumbers(id: MetadataId): List<NumberedEpisode> =
        orders.sortedByDescending { it.id == confirmedOrderId }.mapNotNull { order -> order.episodes.find { it.id == id } }

    /** Its numbers through all seasons, in the same order. */
    internal fun findAbsoluteNumbers(id: MetadataId): List<Int> =
        orders.sortedByDescending { it.id == confirmedOrderId }.mapNotNull { it.findAbsoluteOf(id) }.distinct()

    /** @param namedSeason The season that the title of the release is the name of, see [TitleMatcher.findSeason]. */
    fun match(
        release: ReleaseName,
        namedSeason: Int? = null,
    ): EpisodeMatch {
        val episodes = release.episodes ?: return EpisodeMatch.None
        // Something to look at by hand, like half an episode.
        val isUnclear = ReleasePart.EPISODES in release.unclear && episodes !is ReleaseEpisodes.Parts &&
            !(namedSeason != null && episodes is ReleaseEpisodes.CompleteSeries)
        val choices = orders.flatMap { order -> find(order, episodes, namedSeason).map { Choice(order.id, it) } }
        if (choices.isEmpty() && episodes is ReleaseEpisodes.Numbers && episodes.season == 1) {
            // Many call everything the first season when a database has several, but that is only a guess.
            val guesses = orders.flatMap { order -> order.findAbsolute(episodes.episodes).map { Choice(order.id, it) } }
            if (guesses.isNotEmpty()) return EpisodeMatch.Uncertain(guesses.toEpisodeChoices())
        }
        val match = choose(choices, release.episodeTitle, isPartialSeason = episodes is ReleaseEpisodes.Seasons && episodes.part != null)
        // Sites that count like this order mean an episode that isn't here, whatever the others say.
        val isOtherPossible = orders.any { it.hasMissing(episodes, namedSeason) } && !isConfirmed(episodes, namedSeason, choices)
        return if ((isUnclear || isOtherPossible) && match is EpisodeMatch.Certain) {
            EpisodeMatch.Uncertain(choices.toEpisodeChoices())
        } else {
            match
        }
    }

    private fun isConfirmed(
        episodes: ReleaseEpisodes,
        namedSeason: Int?,
        choices: List<Choice>,
    ): Boolean {
        val confirmed = orders.find { it.id == confirmedOrderId } ?: return false
        return !confirmed.hasMissing(episodes, namedSeason) && choices.any { it.orderId == confirmed.id }
    }

    private class Choice(
        val orderId: String,
        val episodes: List<NumberedEpisode>,
    ) {
        val ids: List<MetadataId> = episodes.map { it.id }.distinct()

        /** The order inside doesn't matter for a season. */
        val content: Set<MetadataId> = ids.toSet()
    }

    private fun List<Choice>.toEpisodeChoices(): List<EpisodeChoice> = distinctBy { it.content }.map { EpisodeChoice(it.orderId, it.ids) }

    private fun choose(
        choices: List<Choice>,
        title: String?,
        isPartialSeason: Boolean,
    ): EpisodeMatch {
        val different = choices.distinctBy { it.content }
        if (different.isEmpty()) return EpisodeMatch.None
        val confirmed = different.filter { choice -> choices.any { it.orderId == confirmedOrderId && it.content == choice.content } }
        val titled = different.filter { it.hasTitle(title) }
        val chosen = different.singleOrNull() ?: confirmed.singleOrNull() ?: titled.singleOrNull()
            ?: return EpisodeMatch.Uncertain(choices.toEpisodeChoices())
        val seasonCount = chosen.episodes
            .map { it.season }
            .distinct()
            .size
        return EpisodeMatch.Certain(chosen.ids, isPartialSeason, seasonCount)
    }

    private fun Choice.hasTitle(title: String?): Boolean {
        if (title == null || episodes.isEmpty()) return false
        val keys = titleKeys(title)
        val own = episodes.map { titleKeys(it.title.orEmpty()) }
        // Files with several episodes have the titles of all, or only the first.
        return own.first().any { it in keys } || (own.size > 1 && keys.any { key -> own.all { names -> names.any { it in key } } })
    }

    /** Several results mean that this order alone can't tell. */
    private fun find(
        order: NumberedOrder,
        episodes: ReleaseEpisodes,
        namedSeason: Int?,
    ): List<List<NumberedEpisode>> =
        when (episodes) {
            is ReleaseEpisodes.Numbers -> {
                findNumbers(order, episodes)
            }

            is ReleaseEpisodes.AirDate -> {
                findDate(order, episodes)
            }

            is ReleaseEpisodes.Absolute -> {
                val inSeason = namedSeason?.let { order.find(it, episodes.episodes) }.orEmpty()
                inSeason.ifEmpty { order.findAbsolute(episodes.episodes) }
            }

            is ReleaseEpisodes.Seasons -> {
                if (episodes.isExtras) emptyList() else listOfNotNull(order.findSeasons(episodes.seasons))
            }

            ReleaseEpisodes.CompleteSeries -> {
                listOfNotNull(
                    if (namedSeason == null) order.regular.ifEmpty { null } else order.findSeasons(listOf(namedSeason)),
                )
            }

            is ReleaseEpisodes.Parts -> {
                findParts(order, episodes)
            }

            is ReleaseEpisodes.Special -> {
                findSpecial(order, episodes)
            }
        }

    private fun findNumbers(
        order: NumberedOrder,
        episodes: ReleaseEpisodes.Numbers,
    ): List<List<NumberedEpisode>> {
        val byNumber = order.find(episodes.season, episodes.episodes)
        val byAbsolute = episodes.absolute
            .ifEmpty { null }
            ?.let(order::findAbsolute)
            .orEmpty()
        // When it has both, they have to say the same.
        return (byNumber + byAbsolute).distinct()
    }

    private fun findDate(
        order: NumberedOrder,
        episodes: ReleaseEpisodes.AirDate,
    ): List<List<NumberedEpisode>> {
        val aired = order.regular.filter { it.airDate == episodes.date }
        val part = episodes.part
        return if (part == null) aired.map { listOf(it) } else listOfNotNull(aired.getOrNull(part - 1)?.let { listOf(it) })
    }

    /** Only a show with a single season can count without naming it. */
    private fun findParts(
        order: NumberedOrder,
        episodes: ReleaseEpisodes.Parts,
    ): List<List<NumberedEpisode>> = order.seasons.flatMap { season -> order.find(season, episodes.parts) }

    /** Their numbers are different everywhere, so that only the title counts. */
    private fun findSpecial(
        order: NumberedOrder,
        episodes: ReleaseEpisodes.Special,
    ): List<List<NumberedEpisode>> {
        val keys = titleKeys(episodes.title ?: return emptyList())
        return order.episodes
            .filter { it.season == 0 && titleKeys(it.title.orEmpty()).any(keys::contains) }
            .map { listOf(it) }
    }
}
