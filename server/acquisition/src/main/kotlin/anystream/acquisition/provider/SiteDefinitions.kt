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
package anystream.acquisition.provider

import anystream.models.DownloadProtocol
import anystream.models.api.SiteAccess
import anystream.models.api.SiteCredential
import io.ktor.http.Url
import torrentsearch.CategoryFiltering
import torrentsearch.ProviderAccess
import torrentsearch.ProviderDefinition
import torrentsearch.models.Category
import torrentsearch.models.CredentialField
import torrentsearch.models.Protocol
import torrentsearch.models.SearchParam
import torrentsearch.models.TorrentQuery
import kotlin.math.ceil
import kotlin.time.DurationUnit

/** Networks that need a program of their own. */
private val OTHER_NETWORKS = setOf("i2p", "onion")
private val SHOWS = setOf(ReleaseCategory.SHOWS, ReleaseCategory.ANIME)
private const val KNOWN_IMDB_ID = "tt0111161"

/** Only what the search library knows about the site, without a question to it. */
internal fun describe(definition: ProviderDefinition): ReleaseProviderDescription {
    val signIns = definition.authenticationOptions
        .map { it.credentials }
        .filter { CredentialField.CHALLENGE_SOLVER !in it }
        .map { fields -> fields.map { it.toModel() }.toSet() }
    return ReleaseProviderDescription(
        routeId = definition.id,
        siteId = definition.serviceId,
        name = definition.displayName,
        protocol = when (definition.protocol) {
            Protocol.TORRENT -> DownloadProtocol.TORRENT
            Protocol.USENET -> DownloadProtocol.USENET
        },
        addresses = definition.addresses,
        abilities = definition.findAbilities(definition::canSearch),
        signIns = signIns.ifEmpty { listOf(emptySet()) },
        optionalFields = definition.optionalCredentials
            .filter { it != CredentialField.CHALLENGE_SOLVER }
            .map { it.toModel() }
            .toSet(),
        access = when (definition.access) {
            ProviderAccess.PUBLIC -> SiteAccess.PUBLIC
            ProviderAccess.SEMI_PRIVATE -> SiteAccess.SEMI_PRIVATE
            ProviderAccess.PRIVATE -> SiteAccess.PRIVATE
            ProviderAccess.UNKNOWN -> SiteAccess.UNKNOWN
        },
        // Those for everything are the same as those that nobody knows.
        categories = ReleaseCategory.entries
            .filter { definition.has(it) && !definition.contentCategories.hasOnlyAll() }
            .toSet(),
        languages = definition.languages
            .map { it.substringBefore('-').lowercase() }
            .filter { it.isNotEmpty() }
            .distinct(),
        aliases = definition.aliases,
        needsThanks = definition.requiresTrackerThanks,
        needsThanksComment = definition.requiresThanksComment,
        problem = when {
            signIns.isEmpty() -> "This site checks the browser first, which the server can't do."
            definition.addresses.all(::isInOtherNetwork) -> "This site is only in another network, like I2P, which the server can't reach."
            else -> null
        },
    )
}

/** Such as I2P, which the server can't reach. */
fun isInOtherNetwork(address: String): Boolean = findHost(address)?.substringAfterLast('.') in OTHER_NETWORKS

internal fun findHost(address: String): String? =
    runCatching { Url(if ("://" in address) address else "https://$address").host }.getOrNull()?.lowercase()?.ifEmpty { null }

private fun CredentialField.toModel(): SiteCredential =
    when (this) {
        CredentialField.API_KEY -> SiteCredential.API_KEY
        CredentialField.PASSKEY -> SiteCredential.PASSKEY
        CredentialField.COOKIES -> SiteCredential.COOKIES
        CredentialField.USERNAME -> SiteCredential.USERNAME
        CredentialField.PASSWORD -> SiteCredential.PASSWORD
        CredentialField.PIN -> SiteCredential.PIN
        CredentialField.CSRF_TOKEN -> SiteCredential.CSRF_TOKEN
        CredentialField.CHALLENGE_SOLVER -> error("Nobody can enter that")
    }

/** @param canSearch of the definition, for everybody or for one account. */
internal fun ProviderDefinition.findAbilities(canSearch: (TorrentQuery) -> Boolean): ReleaseProviderAbilities {
    val parameters = capabilities.searchParams

    fun findsId(
        category: ReleaseCategory,
        addId: TorrentQuery.() -> Unit,
    ): Boolean {
        val searched = findCategory(category)?.takeIf { has(category) } ?: return false
        return canSearch(
            TorrentQuery {
                this.category = searched
                addId()
            },
        )
    }

    fun findsImdbId(category: ReleaseCategory) = findsId(category) { imdbId = KNOWN_IMDB_ID }
    val titles = SHOWS + ReleaseCategory.MOVIES
    val present = ReleaseCategory.entries.filter(::has)
    val asked = present.associateWith { findCategory(it) }.filterValues { it != null }
    val latest = present.associateWith { findLatestCategory(it) }.filterValues { it != null }
    val latestList = latest.values.distinct().singleOrNull()
    return ReleaseProviderAbilities().apply {
        categories = asked.keys
        unfilteredCategories = asked.filterValues { it == Category.ALL }.keys
        hasAllCategories = Category.ALL in capabilities.categories
        hasTextSearch = SearchParam.QUERY in parameters
        latestCategories = latest.keys
        hasOneLatestList = sharedLatest || latestList == Category.ALL || (latestList != null && latest.size > 1)
        hasLatestPages = capabilities.hasLatestPages
        hasPages = capabilities.hasSearchPages
        // A site that knows few ids is only searched by name.
        findsImdbIds = (preferImdb || !hasTextSearch) && titles.any(::findsImdbId)
        showsNeedTvdbIds = findsImdbIds && SHOWS.none(::findsImdbId)
        findsTmdbIds = titles.any { category -> findsId(category) { tmdbId = 1 } }
        findsTvdbIds = SHOWS.any { category -> findsId(category) { tvdbId = 1 } }
        findsEpisodeNumbers = SearchParam.EPISODE in parameters
        secondsBetweenRequests = ceil(capabilities.minimumDelay.toDouble(DurationUnit.SECONDS)).toInt()
    }
}

/** Whether it can be there. Only decides if the site is asked, as its requests can have other categories. */
private fun ProviderDefinition.has(category: ReleaseCategory): Boolean = contentCategories.findFor(category) != null

/** The one that is searched for it. Null when the site doesn't have it. */
internal fun ProviderDefinition.findCategory(category: ReleaseCategory): Category? = capabilities.categories.findFor(category, this)

internal fun ProviderDefinition.findLatestCategory(category: ReleaseCategory): Category? =
    capabilities.latestCategories.findFor(category, this)

/** Everything when the [site] has it, but can't be asked for it alone. */
private fun Set<Category>.findFor(
    category: ReleaseCategory,
    site: ProviderDefinition,
): Category? = findFor(category) ?: Category.ALL.takeIf { it in this && site.has(category) }

private fun Set<Category>.findFor(category: ReleaseCategory): Category? =
    category.toLibrary().find { it in this && !(it == Category.VIDEO && hasOnlyOther(category)) } ?: Category.ALL.takeIf { it in this }

/** Whether its videos are only movies or only shows, so that they aren't the other ones. */
private fun Set<Category>.hasOnlyOther(category: ReleaseCategory): Boolean =
    (if (category == ReleaseCategory.MOVIES) Category.TV else Category.MOVIES) in this

/** Such a site can have anything, and nobody knows it before. */
private fun Set<Category>.hasOnlyAll(): Boolean = this == setOf(Category.ALL)

/** Whether the site only shows this category. Otherwise there can be anything else between it. */
internal fun ProviderDefinition.filters(
    category: Category,
    isLatest: Boolean,
): Boolean = categoryFiltering(category, isLatest).let { it == CategoryFiltering.SERVER || it == CategoryFiltering.LOCAL }

/** The best one first, as many sites have wider ones only. */
private fun ReleaseCategory.toLibrary(): List<Category> =
    when (this) {
        ReleaseCategory.MOVIES -> listOf(Category.MOVIES, Category.VIDEO)
        ReleaseCategory.SHOWS -> listOf(Category.TV, Category.VIDEO, Category.DOCUMENTARIES)
        ReleaseCategory.ANIME -> listOf(Category.ANIME)
        ReleaseCategory.MUSIC -> listOf(Category.MUSIC, Category.AUDIO)
        ReleaseCategory.BOOKS -> listOf(Category.BOOKS, Category.COMICS)
        ReleaseCategory.AUDIOBOOKS -> listOf(Category.AUDIOBOOKS)
        ReleaseCategory.GAMES -> listOf(Category.GAMES)
        ReleaseCategory.SOFTWARE -> listOf(Category.APPS)
        ReleaseCategory.ADULT -> listOf(Category.XXX)
        ReleaseCategory.OTHER -> listOf(Category.OTHER)
    }

/** Null for those that have more than one kind. */
internal fun Category.toRelease(): ReleaseCategory? =
    when (this) {
        Category.ALL, Category.VIDEO -> null
        Category.MOVIES -> ReleaseCategory.MOVIES
        Category.TV, Category.DOCUMENTARIES -> ReleaseCategory.SHOWS
        Category.ANIME -> ReleaseCategory.ANIME
        Category.AUDIO, Category.MUSIC -> ReleaseCategory.MUSIC
        Category.BOOKS, Category.COMICS -> ReleaseCategory.BOOKS
        Category.AUDIOBOOKS -> ReleaseCategory.AUDIOBOOKS
        Category.GAMES -> ReleaseCategory.GAMES
        Category.APPS -> ReleaseCategory.SOFTWARE
        Category.XXX -> ReleaseCategory.ADULT
        Category.OTHER -> ReleaseCategory.OTHER
    }

/** Sites sort anime in different ways. */
internal fun ReleaseCategory.fits(wanted: ReleaseCategory): Boolean =
    this == wanted || this == ReleaseCategory.OTHER || (this in SHOWS && wanted in SHOWS)
