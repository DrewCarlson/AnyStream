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
package anystream.presentation.settings.things

import anystream.models.DownloadProtocol
import anystream.models.LANGUAGES_WITH_SHORT_CODE
import anystream.models.SearchCategory
import anystream.models.api.CatalogSite
import anystream.models.api.SettingOption
import anystream.models.api.SiteRoute
import anystream.presentation.server.label

/** So many are drawn, as nobody reads more of them. */
internal const val SHOWN_SITES_MAX = 50

private const val LANGUAGES_SHOWN = 3

/** What a site is searched for. */
internal enum class SiteContent(
    val label: String,
    vararg val categories: SearchCategory,
) {
    WATCH("Movies and shows", SearchCategory.MOVIES, SearchCategory.SHOWS),
    ANIME(SearchCategory.ANIME.label, SearchCategory.ANIME),
    MUSIC(SearchCategory.MUSIC.label, SearchCategory.MUSIC),
    BOOKS("Books and audiobooks", SearchCategory.BOOKS, SearchCategory.AUDIOBOOKS),
    GAMES(SearchCategory.GAMES.label, SearchCategory.GAMES),
    SOFTWARE(SearchCategory.SOFTWARE.label, SearchCategory.SOFTWARE),
    ADULT(SearchCategory.ADULT.label, SearchCategory.ADULT),

    /** Except for sites that only have [ADULT]. */
    ALL("Everything"),
}

/** What the server says about sites with a single list, where nobody knows what is in it. */
private val ANYTHING = SearchCategory.entries.toSet() - SearchCategory.ADULT

/** @param language as an ISO 639-1 code. Null and [SiteContent.ALL] leave everything. */
internal data class SiteFilter(
    val protocol: DownloadProtocol? = null,
    val isWithoutAccount: Boolean = false,
    val content: SiteContent = SiteContent.WATCH,
    val language: String? = null,
)

/** A way to connect to a site, with what the filters need. */
private class IndexedRoute(
    val route: SiteRoute,
) {
    val isUsable = route.obstacle == null

    /** Empty when nobody knows, then it can have any. */
    val languages = route.languages.map { it.substringBefore('-').lowercase() }.toSet()
    private val categories = SearchCategory.entries.filter { it.name in route.categories }.toSet()

    /** Then it can have anything. */
    private val isUnknown = categories.isEmpty() || categories == ANYTHING
    private val isOnlyAdult = SearchCategory.ADULT in categories && (categories - SearchCategory.ADULT - SearchCategory.OTHER).isEmpty()

    /** Those that it surely has. */
    val contents: Set<SiteContent> = SiteContent.entries.filterTo(mutableSetOf()) { content ->
        when {
            content == SiteContent.ADULT -> SearchCategory.ADULT in categories
            isOnlyAdult -> false
            content == SiteContent.ALL -> true
            else -> !isUnknown && content.categories.any { it in categories }
        }
    }

    fun matches(filter: SiteFilter?): Boolean = filter == null || isInside(filter)

    /** Whether it surely has what is looked for. */
    fun hasContent(filter: SiteFilter?): Boolean = filter == null || filter.content in contents

    private fun isInside(filter: SiteFilter): Boolean =
        (isUnknown || filter.content in contents) &&
            (filter.protocol == null || route.protocol == filter.protocol) &&
            (!filter.isWithoutAccount || !route.needsAccount) &&
            (filter.language == null || languages.isEmpty() || filter.language in languages)
}

private class IndexedSite(
    val site: CatalogSite,
) {
    private val all = site.routes.map(::IndexedRoute)

    /** The others only count when there is nothing else. */
    val routes = all.filter { it.isUsable }.ifEmpty { all }
    private val name = site.name.squashed()
    private val words = site.name.lowercase().split(NO_LETTERS)
    private val others = (site.aliases + site.routes.flatMap { it.addresses }.map { it.host })
        .map { it.squashed() }

    /** The lowest is the best, null when it is another one. */
    fun findRank(query: String): Int? =
        when {
            query.isEmpty() || name.startsWith(query) -> 0
            words.any { it.startsWith(query) } -> 1
            query in name -> 2
            others.any { query in it } -> 3
            else -> null
        }
}

private val NO_LETTERS = Regex("[^\\p{L}\\p{N}]+")

/** People don't know where a name has spaces, dots or capitals. */
private fun String.squashed(): String = lowercase().filter { it.isLetterOrDigit() }

internal class SitesFound(
    /** At most [SHOWN_SITES_MAX]. */
    val sites: List<CatalogSite>,
    val count: Int,
)

/** Everything that can be added. Prepared once, so that each letter of a search is quick with many hundred sites. */
internal class SiteIndex(
    sites: List<CatalogSite>,
    /** Of the server, as an ISO 639-1 code. */
    language: String? = null,
) {
    private val sites = sites.filter { it.routes.isNotEmpty() }.map(::IndexedSite)
    private val routes = this.sites.flatMap { it.routes }

    /** The choices that lead to at least one site. */
    val protocols: List<DownloadProtocol> = DownloadProtocol.entries.filter { protocol -> routes.any { it.route.protocol == protocol } }
    val contents: List<SiteContent> =
        SiteContent.entries.filter { content ->
            content == SiteContent.WATCH || content == SiteContent.ALL ||
                routes.any { content in it.contents }
        }
    val languages: List<SettingOption> = run {
        val present = routes.flatMap { it.languages }.toSet()
        LANGUAGES_WITH_SHORT_CODE.filterKeys { it in present }.map { (code, name) -> SettingOption(code, name) }
    }

    /** What the search starts with. Null when no site has it, or when it isn't known. */
    val serverLanguage: String? = language?.takeIf { code -> languages.any { it.value == code } }

    /** @param filter null for all, also those that are only for adults. */
    fun find(
        text: String,
        filter: SiteFilter?,
    ): SitesFound {
        val query = text.squashed()
        // Something like "?" isn't in any name.
        if (query.isEmpty() && text.isNotBlank()) return SitesFound(emptyList(), 0)
        val found = sites.mapNotNull { site ->
            site.findRank(query)?.takeIf { site.routes.any { it.matches(filter) } }?.let { it to site }
        }
        // What can't be added is only good to know. The sites are sorted by their name already.
        val sorted = found.sortedWith(
            compareBy(
                { (_, site) -> site.routes.none { it.isUsable } },
                { (_, site) -> site.routes.none { it.matches(filter) && it.hasContent(filter) } },
                { (rank, _) -> rank },
            ),
        )
        return SitesFound(sorted.take(SHOWN_SITES_MAX).map { (_, site) -> site.site }, found.size)
    }

    fun find(siteId: String): CatalogSite? = sites.find { it.site.id == siteId }?.site

    /** The one that suits what was searched, else the usual one. */
    fun findRoute(
        site: CatalogSite,
        filter: SiteFilter,
    ): SiteRoute? {
        val routes = sites
            .find { it.site === site }
            ?.routes
            .orEmpty()
            .filter { it.isUsable }
        val suitable = routes.filter { it.matches(filter) }
        return (suitable.find { it.hasContent(filter) } ?: suitable.firstOrNull() ?: routes.firstOrNull())?.route
    }
}

/** Like "French, English" or "French, English and 4 more". Null when nobody knows them. */
internal val CatalogSite.languagesText: String?
    get() {
        val names = routes
            .flatMap { it.languages }
            .map { it.substringBefore('-').lowercase() }
            .distinct()
            .mapNotNull { LANGUAGES_WITH_SHORT_CODE[it] }
        return when {
            names.isEmpty() -> null
            names.size <= LANGUAGES_SHOWN + 1 -> names.joinToString()
            else -> "${names.take(LANGUAGES_SHOWN).joinToString()} and ${names.size - LANGUAGES_SHOWN} more"
        }
    }
