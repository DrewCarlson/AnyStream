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

import anystream.acquisition.download.parseTorrentHash
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.delay
import torrentsearch.TorrentProvider
import torrentsearch.models.Category
import torrentsearch.models.ProviderResult
import torrentsearch.models.ResolveResult
import torrentsearch.models.TorrentDescription
import torrentsearch.models.TorrentQuery
import kotlin.time.Duration.Companion.seconds

/** After an error of the server, as the only one that is often gone at once. */
private const val MORE_ATTEMPTS = 2
private const val MAX_TITLE_LENGTH = 500

/** Far more than any site has on a page. */
private const val MAX_RESULTS = 1000
private const val MAX_ID_LENGTH = 500
private const val MAX_ADDRESS_LENGTH = 2000

/** Magnet links can have many trackers. */
private const val MAX_LINK_LENGTH = 10_000
private val SERVER_ERRORS = 500..599
private val GONE = setOf(404, 410)
private val SECRET_PARAMETER = Regex("[?&](api_?key|pass_?key|rss_?key|auth_?key|token|key|r)=", RegexOption.IGNORE_CASE)

/** A site of the search library. */
internal class SearchLibraryProvider(
    override val id: String,
    override val name: String,
    override val protocol: ReleaseProtocol,
    override val abilities: ReleaseProviderAbilities,
    private val site: TorrentProvider,
    private val key: String?,
    private val files: ReleaseFileLoader,
    private val hosts: HostCheck,
) : ReleaseProvider {
    override suspend fun search(query: ReleaseQuery): List<ReleaseMatch> {
        if (!abilities.canSearch(query)) return emptyList()
        val request = query.toLibrary()
        return ask { site.search(request) }.toMatches()
    }

    override suspend fun findLatest(
        category: ReleaseCategory,
        page: Int,
    ): List<ReleaseMatch> {
        val wanted = category.toLibrary()
        if (wanted !in site.capabilities.latestCategories || (page > 1 && !site.capabilities.hasLatestPages)) return emptyList()
        return ask { site.latest(wanted, page) }.toMatches()
    }

    override suspend fun open(release: ReleaseMatch): DownloadSource {
        val link = release.link ?: throw failure(ReleaseProviderProblem.NOT_FOUND)
        val source = when {
            isMagnetLink(link) -> DownloadSource.ofMagnetLink(link)
            site.capabilities.requiresResolution -> DownloadSource.ofMagnetLink(findMagnetLink(release.title, link))
            else -> load(link)
        }
        if (source.protocol != protocol) throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
        val cleaned = when {
            source.magnetLink != null -> cleanMagnetLink(source.magnetLink, hosts)?.let(DownloadSource::ofMagnetLink)
            source.torrentFile != null -> cleanTorrentFile(source.torrentFile, hosts)?.let(DownloadSource::ofTorrentFile)
            else -> source
        }
        return cleaned ?: throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
    }

    private suspend fun load(link: String): DownloadSource =
        try {
            files.load(link)
        } catch (e: ReleaseProviderException) {
            // The present key can be right when the link was stored with an older one.
            val isOld = e.problem == ReleaseProviderProblem.LOGIN_REFUSED && key != null && !link.hasKey()
            throw if (isOld) failure(ReleaseProviderProblem.NOT_FOUND) else e
        }

    /** From the page of the torrent. */
    private suspend fun findMagnetLink(
        title: String,
        page: String,
    ): String {
        val torrent = TorrentDescription(site.name, title) { infoUrl = page }
        var error: ProviderResult.Error? = null
        for (attempt in 0..MORE_ATTEMPTS) {
            if (attempt > 0) {
                checkRequestLimit()
                delay(abilities.secondsBetweenRequests.seconds)
            }
            val result = site.resolve(listOf(torrent))
            result.torrents
                .firstOrNull()
                ?.magnetUrl
                ?.let { return it }
            error = (result as? ResolveResult.Error.ProviderError)?.error
            if (error?.isShort() != true) break
        }
        throw error?.toException(isDownload = true) ?: failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
    }

    private suspend fun ask(request: suspend () -> ProviderResult): ProviderResult.Success {
        var attempt = 0
        while (true) {
            when (val result = request()) {
                is ProviderResult.Success -> {
                    return result
                }

                is ProviderResult.Error -> {
                    if (attempt++ == MORE_ATTEMPTS || !result.isShort()) throw result.toException(isDownload = false)
                    checkRequestLimit()
                    delay(abilities.secondsBetweenRequests.seconds)
                }
            }
        }
    }

    /** Whether it can be gone in a moment, unless the site says how long it takes. */
    private fun ProviderResult.Error.isShort(): Boolean =
        this is ProviderResult.Error.RequestError && (httpStatusCode?.value ?: 0) in SERVER_ERRORS && retryAfter == null

    /** The messages of the library stay out, as they can have addresses. */
    private fun ProviderResult.Error.toException(isDownload: Boolean): ReleaseProviderException {
        val problem = when (this) {
            is ProviderResult.Error.NetworkError -> {
                ReleaseProviderProblem.UNREACHABLE
            }

            is ProviderResult.Error.Blocked -> {
                ReleaseProviderProblem.BLOCKED
            }

            is ProviderResult.Error.RateLimited -> {
                ReleaseProviderProblem.LIMIT_REACHED
            }

            is ProviderResult.Error.LoginRefused -> {
                ReleaseProviderProblem.LOGIN_REFUSED
            }

            is ProviderResult.Error.RequestError -> {
                val status = httpStatusCode?.value ?: 0
                when {
                    status in SERVER_ERRORS -> ReleaseProviderProblem.UNREACHABLE
                    isDownload && status in GONE -> ReleaseProviderProblem.NOT_FOUND
                    else -> ReleaseProviderProblem.UNEXPECTED_ANSWER
                }
            }

            is ProviderResult.Error.UnexpectedPage,
            is ProviderResult.Error.InvalidQueryError,
            is ProviderResult.Error.UnknownError,
            -> {
                ReleaseProviderProblem.UNEXPECTED_ANSWER
            }
        }
        return failure(problem, retryAfter?.inWholeSeconds)
    }

    private fun failure(
        problem: ReleaseProviderProblem,
        retryAfterSeconds: Long? = null,
    ): ReleaseProviderException = ReleaseProviderException(problem, "$name: ${problem.describe()}", retryAfterSeconds)

    /** Ids find all spellings, but only what the site knows the id of. So the text wins when there is one. */
    private fun ReleaseQuery.toLibrary(): TorrentQuery {
        val query = this
        val usesText = abilities.canSearchText(query)
        return TorrentQuery {
            category = query.category?.toLibrary() ?: Category.ALL
            page = query.page
            year = query.year
            airDate = query.airDate
            season = query.season
            episode = query.episode?.takeIf { query.season != null }
            if (usesText) {
                content = query.searchText()
            } else {
                imdbId = query.imdbId?.takeIf { abilities.canSearchImdbId(query) }
                tmdbId = query.tmdbId?.takeIf { abilities.canSearchTmdbId(query) }
                tvdbId = query.tvdbId?.takeIf { abilities.canSearchTvdbId(query) }
            }
        }
    }

    /** The library adds all other numbers. */
    private fun ReleaseQuery.searchText(): String {
        val number = absoluteEpisode?.takeIf { season == null && airDate == null } ?: return text.orEmpty().trim()
        return "${text.orEmpty().trim()} ${number.toString().padStart(2, '0')}"
    }

    private fun ProviderResult.Success.toMatches(): List<ReleaseMatch> =
        torrents
            .asSequence()
            .mapNotNull(::toMatch)
            .take(MAX_RESULTS)
            .toList()

    /** Null when it can't be downloaded. */
    private fun toMatch(torrent: TorrentDescription): ReleaseMatch? {
        val title = torrent.title
            .filterNot(Char::isISOControl)
            .trim()
            .take(MAX_TITLE_LENGTH)
        val link = findLink(torrent)
        if (title.isEmpty() || link == null || link.length > MAX_LINK_LENGTH) return null
        val hash = torrent.hash?.let(::parseTorrentHash)
        val releaseId = torrent.id?.takeUnless { it.hasKey() } ?: hash ?: title
        if (releaseId.length > MAX_ID_LENGTH) return null
        return ReleaseMatch(releaseId, title).apply {
            this.link = link
            category = torrent.category?.toRelease()
            sizeBytes = torrent.size
            publishedAt = torrent.publishedAt
            fileCount = torrent.fileCount
            detailsUrl = torrent.infoUrl?.takeIf { it.length <= MAX_ADDRESS_LENGTH && isPublishable(it) }
            grabs = torrent.grabs
            imdbId = torrent.imdbId
            tmdbId = torrent.themoviedbId
            tvdbId = torrent.tvdbId
            infoHash = hash
            seeders = torrent.seeds
            leechers = torrent.leechers
            minimumRatio = torrent.minimumRatio
            minimumSeedMinutes = torrent.minimumSeedMinutes
            hasPassword = torrent.hasPassword
        }
    }

    private fun findLink(torrent: TorrentDescription): String? {
        val links = when (protocol) {
            ReleaseProtocol.USENET -> listOf(torrent.nzbUrl)
            ReleaseProtocol.TORRENT -> listOf(torrent.magnetUrl, torrent.torrentUrl)
        }
        val page = torrent.infoUrl?.takeIf { site.capabilities.requiresResolution }
        return (links + page).firstOrNull { !it.isNullOrBlank() }
    }

    /** People open it in their browser and it's stored as it is. */
    private fun isPublishable(address: String): Boolean {
        val isWeb = address.startsWith("https://", ignoreCase = true) || address.startsWith("http://", ignoreCase = true)
        val url = runCatching { Url(address) }.getOrNull() ?: return false
        return isWeb && url.user == null && !address.hasKey() && !SECRET_PARAMETER.containsMatchIn(address)
    }

    private fun String.hasKey(): Boolean = !key.isNullOrEmpty() && (key in this || key.encodeURLParameter() in this)
}

internal fun ReleaseCategory.toLibrary(): Category =
    when (this) {
        ReleaseCategory.MOVIES -> Category.MOVIES
        ReleaseCategory.SHOWS -> Category.TV
        ReleaseCategory.ANIME -> Category.ANIME
        ReleaseCategory.MUSIC -> Category.MUSIC
        ReleaseCategory.BOOKS -> Category.BOOKS
        ReleaseCategory.AUDIOBOOKS -> Category.AUDIOBOOKS
        ReleaseCategory.GAMES -> Category.GAMES
        ReleaseCategory.SOFTWARE -> Category.APPS
        ReleaseCategory.ADULT -> Category.XXX
        ReleaseCategory.OTHER -> Category.OTHER
    }

/** Null for those that have more than one kind. */
private fun Category.toRelease(): ReleaseCategory? =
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

internal fun ReleaseProviderProblem.describe(): String =
    when (this) {
        ReleaseProviderProblem.UNREACHABLE -> "The site couldn't be reached"
        ReleaseProviderProblem.BLOCKED -> "The site refuses requests of the server"
        ReleaseProviderProblem.LIMIT_REACHED -> "No more requests are allowed for now"
        ReleaseProviderProblem.LOGIN_REFUSED -> "The key was refused"
        ReleaseProviderProblem.UNEXPECTED_ANSWER -> "The answer of the site can't be read"
        ReleaseProviderProblem.NOT_FOUND -> "The release isn't there anymore"
    }
