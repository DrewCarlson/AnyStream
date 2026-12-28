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

import anystream.acquisition.automation.ClockCheck
import anystream.models.DownloadProtocol
import anystream.models.ReleaseProviderId
import io.ktor.client.engine.HttpClientEngine
import torrentsearch.BuiltInProviders
import torrentsearch.TorrentProvider
import torrentsearch.models.Category
import torrentsearch.models.Protocol
import torrentsearch.models.ProviderCapabilities
import torrentsearch.models.ProviderConfig
import torrentsearch.models.SearchParam
import kotlin.time.Duration.Companion.seconds

/** What is known about a site before anybody has set it up. */
class ReleaseProviderDescription(
    /** Never changes, settings and blocked releases are stored with it. At most 24 characters. */
    val id: ReleaseProviderId,
    val name: String,
    val protocol: DownloadProtocol,
    /** Its known addresses, the usual one first. */
    val addresses: List<String>,
    val needsKey: Boolean,
    val abilities: ReleaseProviderAbilities,
)

class ReleaseProviderConfig(
    /** Without a slash at the end. */
    val address: String,
    val key: String?,
) {
    override fun toString(): String = "ReleaseProviderConfig($address)"
}

interface ReleaseProviderFactory {
    /** All that there are, in the order in which people see them. */
    val descriptions: List<ReleaseProviderDescription>

    /** Has none of the limits, see [ReleaseProviders]. */
    fun create(
        id: ReleaseProviderId,
        config: ReleaseProviderConfig,
    ): ReleaseProvider
}

/** Loads a torrent or NZB file, or follows an address to a magnet link. Never logs an address, as it can have a key. */
fun interface ReleaseFileLoader {
    /** Throws a [ReleaseProviderException] when that isn't possible. */
    suspend fun load(address: String): DownloadSource
}

/** What the search library doesn't know about its sites. */
private class BuiltInSite(
    /** Also the name of the library, which ignores the case. */
    val id: String,
    val name: String,
    /** Pages take the site more work than the answers of an API. */
    val hasPagesOnly: Boolean = false,
    /** Whether most of its results can be found by an id. */
    val hasImdbIds: Boolean = false,
    val showsNeedTvdbIds: Boolean = false,
    /** Whether every category is only a view of the same few ones. */
    val hasOneLatestList: Boolean = false,
)

private val SITES = listOf(
    BuiltInSite("piratebay", "The Pirate Bay"),
    BuiltInSite("yts", "YTS", hasImdbIds = true),
    BuiltInSite("eztv", "EZTV", hasImdbIds = true),
    BuiltInSite("1337x", "1337x", hasPagesOnly = true),
    BuiltInSite("nyaa", "Nyaa", hasPagesOnly = true, hasOneLatestList = true),
    BuiltInSite("nzbgeek", "NZBgeek", hasImdbIds = true, showsNeedTvdbIds = true),
)

private const val SECONDS_BETWEEN_PAGES = 3

/** Shorter than a search waits for a site, so that one that never answers is known as unreachable. */
private val REQUEST_TIMEOUT = 25.seconds

/** The sites that the server comes with, all from the search library. */
class BuiltInReleaseProviders(
    engine: HttpClientEngine,
    private val files: ReleaseFileLoader,
    private val hosts: HostCheck,
    private val clock: ClockCheck,
) : ReleaseProviderFactory {
    private val http = createSiteClient(engine, clock::report) { descriptions.map { it.addresses } }

    override val descriptions: List<ReleaseProviderDescription> by lazy {
        SITES.map { site ->
            val provider = createSite(site, ProviderConfig())
            ReleaseProviderDescription(
                id = ReleaseProviderId(site.id),
                name = site.name,
                protocol = when (provider.protocol) {
                    Protocol.TORRENT -> DownloadProtocol.TORRENT
                    Protocol.USENET -> DownloadProtocol.USENET
                },
                addresses = provider.knownBaseUrls,
                needsKey = provider.capabilities.requiresApiKey,
                abilities = findAbilities(site, provider.capabilities),
            )
        }
    }

    override fun create(
        id: ReleaseProviderId,
        config: ReleaseProviderConfig,
    ): ReleaseProvider {
        val site = requireNotNull(SITES.find { it.id == id.value }) { "There is no site $id" }
        val provider = createSite(site, ProviderConfig(baseUrl = config.address, apiKey = config.key, timeout = REQUEST_TIMEOUT))
        return SearchLibraryProvider(
            id = site.id,
            name = site.name,
            protocol = when (provider.protocol) {
                Protocol.TORRENT -> ReleaseProtocol.TORRENT
                Protocol.USENET -> ReleaseProtocol.USENET
            },
            abilities = findAbilities(site, provider.capabilities),
            site = provider,
            key = config.key,
            files = files,
            hosts = hosts,
        )
    }

    private fun createSite(
        site: BuiltInSite,
        config: ProviderConfig,
    ): TorrentProvider = BuiltInProviders.create(site.id, http, config)
}

private fun findAbilities(
    site: BuiltInSite,
    capabilities: ProviderCapabilities,
): ReleaseProviderAbilities {
    val parameters = capabilities.searchParams
    val seconds = capabilities.minimumDelay.inWholeSeconds.toInt()
    return ReleaseProviderAbilities().apply {
        categories = ReleaseCategory.entries.filter { it.toLibrary() in capabilities.categories }.toSet()
        hasAllCategories = Category.ALL in capabilities.categories
        hasTextSearch = SearchParam.QUERY in parameters
        latestCategories = ReleaseCategory.entries.filter { it.toLibrary() in capabilities.latestCategories }.toSet()
        hasOneLatestList = site.hasOneLatestList
        hasLatestPages = capabilities.hasLatestPages
        hasPages = capabilities.hasSearchPages
        findsImdbIds = site.hasImdbIds
        findsTmdbIds = SearchParam.TMDB_ID in parameters
        findsTvdbIds = SearchParam.TVDB_ID in parameters
        showsNeedTvdbIds = site.showsNeedTvdbIds
        findsEpisodeNumbers = SearchParam.EPISODE in parameters
        secondsBetweenRequests = if (site.hasPagesOnly) maxOf(seconds, SECONDS_BETWEEN_PAGES) else seconds
    }
}
