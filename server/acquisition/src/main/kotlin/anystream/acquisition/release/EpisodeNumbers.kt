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

/** One way to divide a show into seasons, like the default order of a database or the one in which it aired. */
class NumberedOrder(
    val id: String,
    episodes: List<NumberedEpisode>,
) {
    val episodes: List<NumberedEpisode> = episodes.sortedWith(compareBy(NumberedEpisode::season, NumberedEpisode::number))
    internal val regular = this.episodes.filter { it.season > 0 }
    internal val seasons: Set<Int> = regular.map { it.season }.toSet()
    private val byNumber = this.episodes.associateBy { it.season to it.number }

    /** Counted here when the database has no such numbers. */
    private val byAbsolute: Map<Int, NumberedEpisode> =
        if (regular.any { it.absolute != null }) {
            regular.filter { it.absolute != null }.associateBy { it.absolute!! }
        } else {
            regular.withIndex().associate { (index, episode) -> index + 1 to episode }
        }

    internal fun find(
        season: Int,
        numbers: List<Int>,
    ): List<NumberedEpisode>? = numbers.map { byNumber[season to it] ?: return null }

    internal fun findAbsolute(numbers: List<Int>): List<NumberedEpisode>? = numbers.map { byAbsolute[it] ?: return null }

    internal fun findAbsoluteOf(id: MetadataId): Int? = byAbsolute.entries.firstOrNull { it.value.id == id }?.key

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
            val guesses = orders.mapNotNull { order -> order.findAbsolute(episodes.episodes)?.let { Choice(order.id, it) } }
            if (guesses.isNotEmpty()) return EpisodeMatch.Uncertain(guesses.toEpisodeChoices())
        }
        val match = choose(choices, release.episodeTitle, isPartialSeason = episodes is ReleaseEpisodes.Seasons && episodes.part != null)
        return if (isUnclear && match is EpisodeMatch.Certain) {
            EpisodeMatch.Uncertain(choices.toEpisodeChoices())
        } else {
            match
        }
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
                listOfNotNull(
                    namedSeason?.let { order.find(it, episodes.episodes) } ?: order.findAbsolute(episodes.episodes),
                )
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
        val byAbsolute = episodes.absolute.ifEmpty { null }?.let(order::findAbsolute)
        // When it has both, they have to say the same.
        return listOfNotNull(byNumber, byAbsolute).distinct()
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
    ): List<List<NumberedEpisode>> = order.seasons.flatMap { season -> listOfNotNull(order.find(season, episodes.parts)) }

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
