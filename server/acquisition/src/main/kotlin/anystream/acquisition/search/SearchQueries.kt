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
package anystream.acquisition.search

import anystream.acquisition.importing.ImportEpisode
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseProviderAbilities
import anystream.acquisition.provider.ReleaseQuery
import anystream.acquisition.provider.canSearch
import anystream.acquisition.release.NumberedEpisode
import anystream.acquisition.release.searchText
import anystream.db.AnimeState
import anystream.models.ReleaseNumbering
import anystream.models.SearchCategory

/** So many episodes of a season are also searched one by one. */
private const val MAX_SINGLE_EPISODES = 3

/** Sites that only find a show and not its episodes have the newest on the first pages. */
private const val MAX_PAGES = 5

/** Nothing on them is of the right kind, although the site has more. */
internal const val MAX_EMPTY_PAGES = 2

/** Sites often list shows from there as anime, also those that aren't. */
private val ANIME_LANGUAGES = setOf("jpn", "zho", "kor")

/** Whether it's looked for where sites have their anime, unless a person says that it isn't any. */
internal fun AnimeState.canBeListedAsAnime(language: String?): Boolean = isAnime || (chosen == null && language in ANIME_LANGUAGES)

/** Queries that are asked together. The next step is only needed when they find nothing good. */
internal class SearchStep(
    val queries: List<SiteQuery>,
)

internal class SiteQuery(
    /** @param page starts with 1. */
    val create: (page: Int) -> ReleaseQuery,
    val pages: Int = 1,
)

/** What a site is asked for, empty when it can't have anything. */
internal class SearchQueries(
    private val abilities: ReleaseProviderAbilities,
    private val request: ReleaseSearchRequest,
    private val subject: SearchedTitle?,
) {
    private val names = subject?.searchNames
    private val numbering = subject?.numbering
    private val isShow = subject?.wanted?.isShow == true
    private val episodes: List<ImportEpisode> =
        subject?.run { found.items.mapNotNull(title::findEpisode) }.orEmpty()
    private val season: Int? = episodes.map { it.season }.distinct().singleOrNull()

    fun create(): List<SearchStep> {
        val chosenText = request.text?.trim()?.ifEmpty { null }
        val steps = when {
            chosenText != null -> {
                listOf(findTextCategories().map { query(it) { text = chosenText } })
            }

            names == null -> {
                emptyList()
            }

            else -> {
                val others = if (request.usesOtherNames) names.others else emptyList()
                listOf(createIdQueries(names), createNameQueries(names.title), others.flatMap(::createNameQueries))
            }
        }
        return steps
            .map { queries -> SearchStep(queries.filter { abilities.canSearch(it.create(1)) }.merge()) }
            .filter { it.queries.isNotEmpty() }
    }

    /** The answer is the same for all categories that the site has no filter for. */
    private fun List<SiteQuery>.merge(): List<SiteQuery> =
        groupBy { query -> query.create(1).takeIf { it.category in abilities.unfilteredCategories }?.toQuestion() ?: query }
            .values
            .map { same ->
                val others = same.drop(1).mapNotNull { it.create(1).category }.toSet()
                if (others.isEmpty()) same.first() else same.first().with(others)
            }

    /** Everything but the category. */
    private fun ReleaseQuery.toQuestion(): List<Any?> =
        listOf(text, year, season, episode, absoluteEpisode, airDate, imdbId, tmdbId, tvdbId)

    private fun SiteQuery.with(others: Set<ReleaseCategory>): SiteQuery =
        SiteQuery(create = { page -> create(page).apply { otherCategories = others } }, pages = pages)

    /** All at once when the site can do that. */
    private fun findTextCategories(): List<ReleaseCategory?> =
        when {
            request.category != null || subject != null -> findCategories()
            abilities.hasAllCategories -> listOf(null)
            else -> abilities.categories.toList()
        }

    private fun findCategories(): List<ReleaseCategory> {
        val chosen = request.category
        if (chosen != null) return listOf(chosen.toProvider()).filter { it in abilities.categories }
        val main = if (isShow) ReleaseCategory.SHOWS else ReleaseCategory.MOVIES
        val language = names?.originalLanguage
        val anime = subject?.anime ?: AnimeState()
        val isAnime = numbering == ReleaseNumbering.ABSOLUTE || anime.canBeListedAsAnime(language) ||
            (anime.chosen == null && language == null && main !in abilities.categories)
        return listOfNotNull(main, ReleaseCategory.ANIME.takeIf { isAnime }).filter { it in abilities.categories }
    }

    /** Ids find releases with any spelling of the title. */
    private fun createIdQueries(names: SearchNames): List<SiteQuery> {
        fun ReleaseQuery.addIds(place: Place = Place()) {
            addPlace(place)
            imdbId = names.imdbId
            tmdbId = names.tmdbId
            tvdbId = names.tvdbId
        }
        return findCategories().flatMap { category ->
            when {
                !isShow -> listOf(query(category) { addIds() })
                !abilities.findsEpisodeNumbers -> listOf(query(category, MAX_PAGES) { addIds() })
                else -> findPlaces().map { place -> query(category) { addIds(place) } }
            }
        }
    }

    private fun createNameQueries(name: String): List<SiteQuery> {
        val title = searchText(name).ifEmpty { return emptyList() }
        return findCategories().flatMap { category ->
            if (!isShow) {
                val years = listOf(names?.year) + names?.otherYears.orEmpty().sorted()
                years.map { year -> query(category) { text = listOfNotNull(title, year).joinToString(" ") } }
            } else {
                findPlaces(category).map { place ->
                    query(category) {
                        val hasOwnFields = abilities.findsEpisodeNumbers && place.text == null
                        text = if (hasOwnFields) title else listOfNotNull(title, place.toText()).joinToString(" ")
                        if (hasOwnFields) addPlace(place)
                    }
                }
            }
        }
    }

    /** How the searched episodes can be numbered, without repetitions. */
    private fun findPlaces(category: ReleaseCategory? = null): List<Place> {
        val single = episodes.singleOrNull()
        val hasOwnSeason = season != null && season > 0
        val isDaily = numbering == ReleaseNumbering.DAILY
        // Releases of anime mostly count through all seasons, but not all of them.
        val isAbsolute = category != null && (numbering == ReleaseNumbering.ABSOLUTE || category == ReleaseCategory.ANIME)
        val places = when {
            single != null -> {
                buildList {
                    if (isDaily) single.airDate?.let { add(Place(airDate = it.toString())) }
                    if (isAbsolute) findAbsoluteNumbers(single).forEach { add(Place(text = it.toString().padStart(2, '0'))) }
                    if (!(isDaily && isNotEmpty())) findNumbers(single).forEach { add(Place(it.season, it.number)) }
                    // Every site has other numbers for specials.
                    if (single.season == 0 && category != null) single.title?.let { add(Place(text = searchText(it))) }
                }
            }

            hasOwnSeason && !isDaily -> {
                val few = episodes.takeIf { it.size <= MAX_SINGLE_EPISODES }.orEmpty()
                buildList {
                    if (isAbsolute) add(Place())
                    episodes.flatMap(::findNumbers).filter { it.season > 0 }.forEach { add(Place(it.season)) }
                    few.flatMap(::findNumbers).forEach { add(Place(it.season, it.number)) }
                }
            }

            // Several seasons, or a year of a show with a new episode each day.
            else -> {
                listOf(Place())
            }
        }
        return places.distinct().ifEmpty { listOf(Place()) }
    }

    private fun findNumbers(episode: ImportEpisode): List<NumberedEpisode> =
        subject?.numbers?.findNumbers(episode.id)?.ifEmpty { null } ?: listOf(NumberedEpisode(episode.id, episode.season, episode.number))

    private fun findAbsoluteNumbers(episode: ImportEpisode): List<Int> =
        subject?.numbers?.findAbsoluteNumbers(episode.id)?.ifEmpty { null } ?: listOfNotNull(episode.absolute)

    private fun query(
        category: ReleaseCategory?,
        pages: Int = 1,
        change: ReleaseQuery.() -> Unit,
    ): SiteQuery =
        SiteQuery(
            create = { page ->
                ReleaseQuery(category).apply {
                    change()
                    this.page = page
                }
            },
            pages = if (abilities.hasPages) pages else 1,
        )

    private fun ReleaseQuery.addPlace(place: Place) {
        season = place.season
        episode = place.episode
        airDate = place.airDate
    }
}

/** Where an episode or a season is, everything is null for the whole show. */
private data class Place(
    val season: Int? = null,
    val episode: Int? = null,
    val airDate: String? = null,
    /** For what no site has a field. */
    val text: String? = null,
) {
    fun toText(): String? =
        when {
            text != null -> text
            airDate != null -> airDate.replace('-', ' ')
            season != null && episode != null -> "S${season.twoDigits()}E${episode.twoDigits()}"
            season != null -> "S${season.twoDigits()}"
            else -> null
        }

    private fun Int.twoDigits(): String = toString().padStart(2, '0')
}

internal fun SearchCategory.toProvider(): ReleaseCategory = ReleaseCategory.valueOf(name)

internal fun ReleaseCategory.toSearch(): SearchCategory = SearchCategory.valueOf(name)
