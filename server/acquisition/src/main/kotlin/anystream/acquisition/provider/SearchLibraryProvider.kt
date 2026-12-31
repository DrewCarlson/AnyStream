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
import anystream.json
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import torrentsearch.ProviderDefinition
import torrentsearch.TorrentProvider
import torrentsearch.models.Category
import torrentsearch.models.CredentialField
import torrentsearch.models.DownloadRequest
import torrentsearch.models.MagnetDownload
import torrentsearch.models.Protocol
import torrentsearch.models.ProviderConfig
import torrentsearch.models.ProviderResult
import torrentsearch.models.ReleaseReference
import torrentsearch.models.ResolveResult
import torrentsearch.models.SearchParam
import torrentsearch.models.TorrentDescription
import torrentsearch.models.TorrentQuery
import torrentsearch.models.latestReference
import torrentsearch.models.reference
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/** After an error of the server, as the only one that is often gone at once. */
private const val MORE_ATTEMPTS = 2
private const val MAX_TITLE_LENGTH = 500

/** Far more than any site has on a page. */
private const val MAX_RESULTS = 1000
private const val MAX_ID_LENGTH = 500
private const val MAX_ADDRESS_LENGTH = 2000

/** Of a single release. */
private const val MAX_FILES = 100

/** Magnet links can have many trackers. */
private const val MAX_LINK_LENGTH = 10_000
private val SERVER_ERRORS = 500..599
private val GONE = setOf(404, 410)
private val SECRET_PARAMETER =
    Regex("[?&](api_?key|pass_?key|rss_?key|auth_?key|torrent_?pass|token|key|r)=", RegexOption.IGNORE_CASE)

/** Those that a [ReleaseReference] can have. */
private val FILE_ID = Regex("[a-zA-Z0-9_-]{1,128}")
private val EPISODE = Regex("""\bS(\d{1,2})(?:E(\d{1,3}))?""", RegexOption.IGNORE_CASE)
private val AIR_DATE = Regex("""\b(\d{4})[. _-](\d{2})[. _-](\d{2})\b""")

/** What a link that doesn't work anymore can be answered with. */
private val EXPIRED = setOf(ReleaseProviderProblem.NOT_FOUND, ReleaseProviderProblem.LOGIN_REFUSED)

/** What was found on a page, which can have links with a key. Another session has others. */
private class FoundTorrent(
    val site: TorrentProvider,
    val torrent: TorrentDescription,
) {
    /** All that there are, once the site was asked for them. */
    var files: List<TorrentDescription>? = null
}

/** An account at a site of the search library. */
internal class SearchLibraryProvider(
    private val definition: ProviderDefinition,
    private val config: ProviderConfig,
    private val site: TorrentProvider,
    private val secrets: List<String>,
    private val files: ReleaseFileLoader,
    private val hosts: HostCheck,
) : ReleaseProvider {
    override val id: String get() = definition.id
    override val name: String get() = definition.displayName
    override val protocol: ReleaseProtocol = when (definition.protocol) {
        Protocol.TORRENT -> ReleaseProtocol.TORRENT
        Protocol.USENET -> ReleaseProtocol.USENET
    }
    override val abilities: ReleaseProviderAbilities = definition.findAbilities { definition.canSearch(it, config) }

    private val pause = abilities.secondsBetweenRequests.seconds

    /** Whether anything is sent that belongs to a person. */
    private val hasAccount = definition.authenticationFor(config, searchOnly = true)?.credentials?.isNotEmpty() == true ||
        secrets.isNotEmpty() || config.credentials.username != null

    /** Whether there is anything that a person could enter, also when nobody has. */
    private val takesAccount = (definition.authenticationOptions.flatMap { it.credentials } + definition.optionalCredentials)
        .any { it != CredentialField.CHALLENGE_SOLVER }

    /** Whether the search library can start a new session on its own. A code that was entered before isn't valid anymore. */
    private val canSignInAgain = config.cookies.isEmpty() &&
        config.credentials.run { !username.isNullOrBlank() && !password.isNullOrEmpty() && pin.isNullOrBlank() }

    override fun canSearch(query: ReleaseQuery): Boolean {
        if (!abilities.canSearch(query)) return false
        return definition.canSearch(query.toLibrary(), config)
    }

    override suspend fun search(query: ReleaseQuery): ReleasePage {
        if (!canSearch(query)) return ReleasePage(emptyList())
        val request = query.toLibrary()
        val filter = query.category
            ?.takeUnless { definition.filters(checkNotNull(request.category), isLatest = false) }
            ?.let { query.otherCategories + it }
        return visit { ask { site.search(request) } }.toPage(filter) { it.reference(request) }
    }

    override suspend fun findLatest(
        category: ReleaseCategory,
        page: Int,
    ): ReleasePage {
        val wanted = definition.findLatestCategory(category)
        val isPossible = category in abilities.latestCategories && (page == 1 || abilities.hasLatestPages)
        if (wanted == null || !isPossible) return ReleasePage(emptyList())
        // Such a list is only read once, for all categories.
        val filter = setOf(category).takeUnless { abilities.hasOneLatestList || definition.filters(wanted, isLatest = true) }
        return visit { ask { site.latest(wanted, page) } }.toPage(filter) { it.latestReference(wanted, page) }
    }

    override suspend fun open(
        release: ReleaseMatch,
        fileId: String?,
    ): DownloadSource = visit { load(release, fileId) }

    /** Everything that belongs to one question. */
    private suspend fun <T> visit(question: suspend () -> T): T =
        try {
            withContext(SiteVisit(config.credentials.password)) { question() }
        } catch (e: ReleaseProviderException) {
            if (e.problem != ReleaseProviderProblem.LOGIN_REFUSED || takesAccount) throw e
            // Waiting for a better account would never end.
            throw failure(ReleaseProviderProblem.BLOCKED, e.retryAfterSeconds)
        }

    private suspend fun load(
        release: ReleaseMatch,
        fileId: String?,
    ): DownloadSource {
        val link = release.link?.takeIf(::isMagnetLink)
        if (link != null) return DownloadSource.ofMagnetLink(link).clean()
        if (definition.requiresTrackerThanks && !config.allowTrackerThanks) throw failure(ReleaseProviderProblem.THANKS_NEEDED)
        val stored = release.reference?.let(::readReference)
        val found = (release.origin as? FoundTorrent)?.takeIf { it.site === site }
            ?: return findFiles(release, stored).let { load(choose(it, fileId), it) }
        var chosen: TorrentDescription? = null
        return try {
            val files = found.files ?: resolve(found.torrent).also { found.files = it }
            chosen = choose(files, fileId)
            load(chosen, files)
        } catch (e: ReleaseProviderException) {
            // It was found some time ago, so its link can have expired.
            if (e.problem !in EXPIRED || stored == null) throw e
            // Finding it again would send the same password.
            if (e.problem == ReleaseProviderProblem.LOGIN_REFUSED && findVisit().hasSentPassword) throw e
            found.files = null
            // Finding it again would post the thanks again.
            if (definition.requiresTrackerThanks) throw e
            waitForSite()
            val files = findFiles(release, chosen?.let { stored.select(it) } ?: stored)
            load(choose(files, fileId), files, isOneOfSeveral = fileId != null)
        }
    }

    override fun close() = site.close()

    /** @param isOneOfSeveral whether only this one of all [files] was asked for. */
    private suspend fun load(
        file: TorrentDescription,
        files: List<TorrentDescription>,
        isOneOfSeveral: Boolean = files.count { it.isResolved } > 1,
    ): DownloadSource {
        val source = load(file)
        val id = file.id
        if (isOneOfSeveral && id != null) source.file = ReleaseFile(id, file.title.clean(), file.size)
        return source
    }

    private suspend fun load(file: TorrentDescription): DownloadSource =
        when (val download = site.download(file)) {
            is MagnetDownload -> {
                DownloadSource.ofMagnetLink(download.url)
            }

            is DownloadRequest -> {
                if (download.headers[HttpHeaders.Authorization]?.startsWith("Basic ") == true) findVisit().hasSentPassword = true
                waitForSite()
                // The loader counts each attempt itself.
                files.load(ReleaseFileRequest(download.url, download.headers, download.method, pause))
            }

            null -> {
                throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
            }
        }.clean()

    /** The search library only waits between its own requests. */
    private suspend fun waitForSite() {
        if (hasAskedSite()) delay(pause)
    }

    private suspend fun DownloadSource.clean(): DownloadSource {
        if (protocol != this@SearchLibraryProvider.protocol) throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
        val cleaned = when {
            magnetLink != null -> cleanMagnetLink(magnetLink, hosts)?.let(DownloadSource::ofMagnetLink)
            torrentFile != null -> cleanTorrentFile(torrentFile, hosts)?.let(DownloadSource::ofTorrentFile)
            else -> this
        }
        return cleaned ?: throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
    }

    /** The one that was chosen, or the only one. */
    private fun choose(
        files: List<TorrentDescription>,
        chosen: String?,
    ): TorrentDescription {
        val present = files.filter { it.isResolved }.ifEmpty { throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER) }
        if (chosen == null) {
            present.singleOrNull()?.let { return it }
            val choices = present.take(MAX_FILES).mapNotNull { file ->
                file.id?.takeUnless { it.hasSecret() }?.let { ReleaseFile(it, file.title.clean(), file.size) }
            }
            if (choices.map { it.id }.distinct().size < choices.size || choices.size < 2) {
                throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
            }
            throw SeveralFilesException(choices)
        }
        return present.singleOrNull { it.id == chosen } ?: throw failure(ReleaseProviderProblem.NOT_FOUND)
    }

    /** Only this file from now on. */
    private fun ReleaseReference.select(file: TorrentDescription): ReleaseReference =
        if (file.id?.let(FILE_ID::matches) == true) selectVariant(file) else this

    /** With the present account, as its key can be another one by now. */
    private suspend fun findFiles(
        release: ReleaseMatch,
        stored: ReleaseReference?,
    ): List<TorrentDescription> {
        val files = stored?.let { resolve(it) }
        // The page that it was on has changed, or it was stored by an older server.
        return files ?: resolve(findAgain(release) ?: throw failure(ReleaseProviderProblem.NOT_FOUND))
    }

    /** Null when it can't be used, like one from before the site had its present name. */
    private fun readReference(text: String): ReleaseReference? =
        try {
            json.decodeFromString<ReleaseReference>(text).takeIf { it.providerId == definition.id && it.protocol == definition.protocol }
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private suspend fun findAgain(release: ReleaseMatch): TorrentDescription? {
        val byName = TorrentQuery {
            category = if (Category.ALL in definition.capabilities.categories) {
                Category.ALL
            } else {
                release.category?.let(definition::findCategory)
            }
            content = release.title.replace('.', ' ').replace('_', ' ')
        }
        // Some sites have no search for names, or only know those of the movies and not those of their releases.
        val queries = listOfNotNull(
            byName.takeIf { abilities.hasTextSearch },
            release.toIdQuery().toLibrary().takeIf { release.imdbId != null || release.tmdbId != null || release.tvdbId != null },
        )
        for (query in queries.filter { definition.canSearch(it, config) }) {
            checkRequestLimit()
            val found = ask { site.search(query) }.torrents
            val match = found.find { it.findId() == release.id && (it.id != null || it.title.clean() == release.title) }
                ?: found.filter { it.isSameAs(release) }.singleOrNull()
            if (match != null) return match
        }
        return null
    }

    /** For a site that can't find it by its name. */
    private fun ReleaseMatch.toIdQuery(): ReleaseQuery {
        val release = this
        val date = AIR_DATE.find(title)?.destructured?.let { (year, month, day) -> "$year-$month-$day" }
        val place = EPISODE.find(title)?.takeIf { date == null }?.groupValues
        return ReleaseQuery(category).apply {
            imdbId = release.imdbId
            tmdbId = release.tmdbId
            tvdbId = release.tvdbId
            airDate = date
            season = place?.get(1)?.toIntOrNull()
            episode = place?.get(2)?.toIntOrNull()
        }
    }

    private fun TorrentDescription.isSameAs(release: ReleaseMatch): Boolean {
        val hash = hash?.let(::parseTorrentHash)
        if (hash != null && release.infoHash != null) return hash == release.infoHash
        val hasOtherSize = size != null && release.sizeBytes != null && size != release.sizeBytes
        return title.clean().equals(release.title, ignoreCase = true) && !hasOtherSize
    }

    private suspend fun resolve(torrent: TorrentDescription): List<TorrentDescription> {
        if (torrent.isResolved) return listOf(torrent)
        return askForFiles { site.resolve(listOf(torrent)) } ?: throw failure(ReleaseProviderProblem.NOT_FOUND)
    }

    private suspend fun resolve(reference: ReleaseReference): List<TorrentDescription>? = askForFiles { site.resolve(reference) }

    /** Null when the site doesn't have it anymore. */
    private suspend fun askForFiles(request: suspend () -> ResolveResult): List<TorrentDescription>? {
        var attempt = 0
        var hasSignedIn = !canSignInAgain
        while (true) {
            val error = when (val result = request()) {
                is ResolveResult.Success -> return result.torrents.also { findVisit().hasSentPassword = false }
                is ResolveResult.Error.Unavailable -> return null
                is ResolveResult.Error.ProviderError -> result.error
                is ResolveResult.Error.RequestError -> ProviderResult.Error.RequestError(name, result.httpStatusCode, body = null)
                is ResolveResult.Error.UnknownError -> throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
            }
            val signsIn = !hasSignedIn && error.isExpiredSession()
            // Each attempt could post the thanks again. The search library only remembers them while it renews a session.
            val isLast = definition.requiresTrackerThanks || attempt++ == MORE_ATTEMPTS || !error.isShort()
            if (!signsIn && isLast) throw error.toException(isDownload = true)
            hasSignedIn = hasSignedIn || signsIn
            checkRequestLimit()
            delay(pause)
        }
    }

    private suspend fun ask(request: suspend () -> ProviderResult): ProviderResult.Success {
        var attempt = 0
        var hasSignedIn = !canSignInAgain
        while (true) {
            when (val result = request()) {
                is ProviderResult.Success -> {
                    findVisit().hasSentPassword = false
                    return result
                }

                is ProviderResult.Error -> {
                    val signsIn = !hasSignedIn && result.isExpiredSession()
                    if (!signsIn && (attempt++ == MORE_ATTEMPTS || !result.isShort())) throw result.toException(isDownload = false)
                    hasSignedIn = hasSignedIn || signsIn
                    checkRequestLimit()
                    delay(pause)
                }
            }
        }
    }

    private suspend fun findVisit(): SiteVisit = checkNotNull(currentCoroutineContext()[SiteVisit])

    /** The search library signs in with the next request then. Not when it just has, as the password is wrong then. */
    private suspend fun ProviderResult.Error.isExpiredSession(): Boolean =
        this is ProviderResult.Error.LoginRefused && !findVisit().hasSentPassword

    /** Whether it can be gone in a moment, unless the site says how long it takes. */
    private fun ProviderResult.Error.isShort(): Boolean =
        this is ProviderResult.Error.RequestError && (httpStatusCode?.value ?: 0) in SERVER_ERRORS && retryAfter == null

    /** The messages of the library stay out, as they can have addresses. */
    private suspend fun ProviderResult.Error.toException(isDownload: Boolean): ReleaseProviderException {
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

                    // The page of a single release says nothing about the site.
                    !isDownload && findVisit().isSentAway -> ReleaseProviderProblem.MOVED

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
        // A part of a second is still too early.
        return failure(problem, retryAfter?.let { (it + 1.seconds - 1.nanoseconds).inWholeSeconds })
    }

    private fun failure(
        problem: ReleaseProviderProblem,
        retryAfterSeconds: Long? = null,
    ): ReleaseProviderException = ReleaseProviderException(problem, "$name: ${problem.describe()}", retryAfterSeconds)

    /** Ids find all spellings, but only what the site knows the id of. So the text wins when there is one. */
    private fun ReleaseQuery.toLibrary(): TorrentQuery {
        val query = this
        val parameters = definition.capabilities.searchParams
        // What the site has no field for is a part of the text. Only with ids, nothing else can be found then.
        val usesText = abilities.canSearchText(query)
        val hasSeason = !usesText || SearchParam.SEASON in parameters
        val hasAirDate = !usesText || SearchParam.AIR_DATE in parameters
        return TorrentQuery {
            category = query.category?.let(definition::findCategory) ?: Category.ALL
            page = query.page
            year = query.year
            airDate = query.airDate?.takeIf { hasAirDate }
            season = query.season?.takeIf { hasSeason }
            episode = query.episode?.takeIf { hasSeason && query.season != null }
            if (usesText) {
                content = listOfNotNull(
                    query.searchText(),
                    query.airDate?.takeUnless { hasAirDate }?.replace('-', ' '),
                    query.season?.takeUnless { hasSeason }?.let { nameEpisode(it, query.episode) },
                ).joinToString(" ")
            } else {
                // Others would change what kind of title is searched.
                imdbId = query.imdbId?.takeIf { abilities.canSearchImdbId(query) }
                tmdbId = query.tmdbId?.takeIf { abilities.canSearchTmdbId(query) }
                tvdbId = query.tvdbId?.takeIf { abilities.canSearchTvdbId(query) }
            }
        }
    }

    private fun nameEpisode(
        season: Int,
        episode: Int?,
    ): String = "S${season.toString().padStart(2, '0')}" + episode?.let { "E${it.toString().padStart(2, '0')}" }.orEmpty()

    /** The library adds all other numbers. */
    private fun ReleaseQuery.searchText(): String {
        val number = absoluteEpisode?.takeIf { season == null && airDate == null } ?: return text.orEmpty().trim()
        return "${text.orEmpty().trim()} ${number.toString().padStart(2, '0')}"
    }

    /** @param only when the site also gives others, which are left out then. */
    private fun ProviderResult.Success.toPage(
        only: Set<ReleaseCategory>?,
        refer: (TorrentDescription) -> ReleaseReference,
    ): ReleasePage =
        ReleasePage(
            releases = torrents
                .asSequence()
                .filter { torrent -> only == null || torrent.category?.toRelease()?.let { only.any(it::fits) } != false }
                .mapNotNull { toMatch(it, refer) }
                .take(MAX_RESULTS)
                .toList(),
            hasMore = hasMoreResults,
        )

    /** Null when it can't be stored. */
    private fun toMatch(
        torrent: TorrentDescription,
        refer: (TorrentDescription) -> ReleaseReference,
    ): ReleaseMatch? {
        val title = torrent.title.clean()
        val releaseId = torrent.findId()
        if (title.isEmpty() || torrent.protocol != definition.protocol || releaseId.length > MAX_ID_LENGTH) return null
        return ReleaseMatch(releaseId, title).apply {
            link = torrent.magnetUrl?.takeIf { !hasAccount && it.length <= MAX_LINK_LENGTH && isPreferred(torrent) }
            origin = FoundTorrent(site, torrent)
            reference = json.encodeToString(refer(torrent)).takeUnless { it.hasSecret() }
            category = torrent.category?.toRelease()
            sizeBytes = torrent.size
            publishedAt = torrent.publishedAt
            fileCount = torrent.fileCount
            detailsUrl = torrent.infoUrl?.takeIf { it.length <= MAX_ADDRESS_LENGTH && isPublishable(it) }
            grabs = torrent.grabs
            imdbId = torrent.imdbId
            tmdbId = torrent.themoviedbId
            tvdbId = torrent.tvdbId
            infoHash = torrent.hash?.let(::parseTorrentHash)
            seeders = torrent.seeds
            leechers = torrent.leechers
            minimumRatio = torrent.minimumRatio
            minimumSeedMinutes = torrent.minimumSeedMinutes
            downloadFactor = torrent.downloadFactor
            hasPassword = torrent.hasPassword
        }
    }

    /** Whether it's downloaded with its magnet link. */
    private fun isPreferred(torrent: TorrentDescription): Boolean =
        torrent.preferredDownloadUrl(definition.access) == torrent.magnetUrl && !torrent.magnetUrl.isNullOrBlank()

    private fun TorrentDescription.findId(): String = id?.takeUnless { it.hasSecret() } ?: hash?.let(::parseTorrentHash) ?: title.clean()

    private fun String.clean(): String = filterNot(Char::isISOControl).trim().take(MAX_TITLE_LENGTH)

    /** People open it in their browser and it's stored as it is. */
    private fun isPublishable(address: String): Boolean {
        val isWeb = address.startsWith("https://", ignoreCase = true) || address.startsWith("http://", ignoreCase = true)
        val url = runCatching { Url(address) }.getOrNull() ?: return false
        return isWeb && url.user == null && !address.hasSecret() && !SECRET_PARAMETER.containsMatchIn(address)
    }

    private fun String.hasSecret(): Boolean = containsSecret(secrets)
}

internal fun ReleaseProviderProblem.describe(): String =
    when (this) {
        ReleaseProviderProblem.UNREACHABLE -> "The site couldn't be reached"
        ReleaseProviderProblem.BLOCKED -> "The site refuses requests of the server"
        ReleaseProviderProblem.MOVED -> "The site redirects to another address"
        ReleaseProviderProblem.LIMIT_REACHED -> "No more requests are allowed for now"
        ReleaseProviderProblem.LOGIN_REFUSED -> "The site refused the account"
        ReleaseProviderProblem.UNEXPECTED_ANSWER -> "The answer of the site can't be read"
        ReleaseProviderProblem.NOT_FOUND -> "The release isn't there anymore"
        ReleaseProviderProblem.THANKS_NEEDED -> "The site needs thanks before a download"
    }
