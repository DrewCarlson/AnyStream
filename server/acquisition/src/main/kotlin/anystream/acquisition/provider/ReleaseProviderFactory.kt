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
import anystream.models.api.CatalogSite
import anystream.models.api.SiteAccess
import anystream.models.api.SiteCredential
import anystream.models.api.SiteRoute
import anystream.models.api.SiteSignIn
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLParameter
import torrentsearch.BuiltInProviders
import torrentsearch.ProviderDefinition
import torrentsearch.models.Protocol
import torrentsearch.models.ProviderConfig
import torrentsearch.models.ProviderCredentials
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What is known about one way to connect to a site before anybody has an account there. */
class ReleaseProviderDescription(
    /** Never changes, accounts are stored with it. */
    val routeId: String,
    /** The same for all ways to connect to one site. */
    val siteId: String,
    val name: String,
    val protocol: DownloadProtocol,
    /** Its known addresses, the usual one first. */
    val addresses: List<String>,
    val abilities: ReleaseProviderAbilities,
    /** All fields of one of them are needed, the best one first. */
    val signIns: List<Set<SiteCredential>> = listOf(emptySet()),
    val optionalFields: Set<SiteCredential> = emptySet(),
    val access: SiteAccess = SiteAccess.UNKNOWN,
    /** What it's known to have. Empty when nobody knows. */
    val categories: Set<ReleaseCategory> = abilities.categories,
    /** As ISO 639-1 codes. */
    val languages: List<String> = emptyList(),
    /** Other names that people search for. */
    val aliases: Set<String> = emptySet(),
    /** Whether it posts thanks with the account before each download. */
    val needsThanks: Boolean = false,
    val needsThanksComment: Boolean = false,
    /** Why it can't be added, in words for people. */
    val problem: String? = null,
) {
    /** Whether an API key is all that an account needs. */
    val needsKey: Boolean get() = signIns.singleOrNull() == setOf(SiteCredential.API_KEY)
}

/** How the server connects to an account. */
data class ReleaseProviderConfig(
    /** Without a slash at the end. */
    val address: String,
    /** Cookies are in one text, like a browser sends them. */
    val credentials: Map<SiteCredential, String> = emptyMap(),
    val userAgent: String? = null,
    val allowsThanks: Boolean = false,
    val thanksComment: String? = null,
) {
    override fun toString(): String = "ReleaseProviderConfig($address)"
}

interface ReleaseProviderFactory : AutoCloseable {
    /** All that there are, in the order in which people see them. */
    val descriptions: List<ReleaseProviderDescription>

    /** Also by a name that it had before. */
    fun find(routeId: String): ReleaseProviderDescription? = descriptions.find { it.routeId == routeId }

    /**
     * What has this address. When there are several, a person has to choose one.
     *
     * @param hint the name of one of them, which wins when it has the address.
     * @param config what is known about the account. Only those that it fits are left when there are any.
     */
    fun findByAddress(
        address: String,
        protocol: DownloadProtocol? = null,
        hint: String? = null,
        config: ReleaseProviderConfig? = null,
    ): List<ReleaseProviderDescription> = emptyList()

    /** Whether nothing is missing. Some need more for a download than for a search. */
    fun canSignIn(
        routeId: String,
        config: ReleaseProviderConfig,
        onlySearches: Boolean,
    ): Boolean {
        val signIns = find(routeId)?.signIns ?: return false
        return signIns.any { fields -> fields.all { !config.credentials[it].isNullOrBlank() } }
    }

    /** Has none of the limits, see [ReleaseProviders]. Doesn't ask the site yet, and has to be closed. */
    fun create(
        routeId: String,
        config: ReleaseProviderConfig,
    ): ReleaseProvider

    /** Only after all providers were closed. */
    override fun close() {}
}

/** What a torrent or NZB file is loaded with. Everything in it can be a secret. */
class ReleaseFileRequest(
    val address: String,
    val headers: Map<String, String> = emptyMap(),
    val method: HttpMethod = HttpMethod.Get,
    /** What the site asks for between two requests. */
    val pause: Duration = Duration.ZERO,
) {
    override fun toString(): String = "ReleaseFileRequest(${method.value})"
}

/** Loads a torrent or NZB file, or follows an address to a magnet link. Never logs an address, as it can have a key. */
fun interface ReleaseFileLoader {
    /** Throws a [ReleaseProviderException] when that isn't possible. The headers are only for the origin of the address. */
    suspend fun load(request: ReleaseFileRequest): DownloadSource
}

/** Shorter than a search waits for a site, so that one that never answers is known as unreachable. */
private val REQUEST_TIMEOUT = 25.seconds

/** The sites that the server comes with, all from the search library. */
class BuiltInReleaseProviders(
    engine: HttpClientEngine,
    private val files: ReleaseFileLoader,
    private val hosts: HostCheck,
    private val clock: ClockCheck,
) : ReleaseProviderFactory {
    private val definitions = BuiltInProviders.definitions.filterNot { it.isSample }
    private val http = createSiteClient(engine, clock::report)

    override val descriptions: List<ReleaseProviderDescription> by lazy {
        definitions.map(::describe).sortedWith(compareBy({ it.name.lowercase() }, { it.routeId }))
    }

    private val byRoute by lazy { descriptions.associateBy { it.routeId } }

    override fun find(routeId: String): ReleaseProviderDescription? = findDefinition(routeId)?.let { byRoute[it.id] }

    override fun findByAddress(
        address: String,
        protocol: DownloadProtocol?,
        hint: String?,
        config: ReleaseProviderConfig?,
    ): List<ReleaseProviderDescription> {
        val wanted = protocol?.toLibrary()
        val host = findHost(address) ?: return emptyList()
        val named = hint?.let(BuiltInProviders::find)?.let { BuiltInProviders.resolveByHost(host, wanted, providerId = it.id) }
        val found = named
            ?: BuiltInProviders.resolveByHost(host, wanted, config = config?.toLibrary())
            ?: BuiltInProviders.resolveByHost(host, wanted)
        val matches = if (found != null) listOf(found) else BuiltInProviders.candidatesByHost(host, wanted)
        return matches.mapNotNull { byRoute[it.id] }
    }

    override fun canSignIn(
        routeId: String,
        config: ReleaseProviderConfig,
        onlySearches: Boolean,
    ): Boolean = findDefinition(routeId)?.authenticationFor(config.toLibrary(), searchOnly = onlySearches) != null

    override fun create(
        routeId: String,
        config: ReleaseProviderConfig,
    ): ReleaseProvider {
        val definition = requireNotNull(findDefinition(routeId)) { "There is no site $routeId" }
        val settings = config.toLibrary()
        return SearchLibraryProvider(definition, settings, definition.create(http, settings), config.findSecrets(), files, hosts)
    }

    override fun close() = http.close()

    private fun findDefinition(routeId: String): ProviderDefinition? = BuiltInProviders.find(routeId)?.takeUnless { it.isSample }
}

private fun ReleaseProviderConfig.toLibrary(): ProviderConfig =
    ProviderConfig(
        credentials = ProviderCredentials(
            passkey = credentials[SiteCredential.PASSKEY],
            username = credentials[SiteCredential.USERNAME],
            password = credentials[SiteCredential.PASSWORD],
            pin = credentials[SiteCredential.PIN],
            csrfToken = credentials[SiteCredential.CSRF_TOKEN],
        ),
        baseUrl = address,
        apiKey = credentials[SiteCredential.API_KEY],
        cookies = splitCookies(credentials[SiteCredential.COOKIES].orEmpty()),
        userAgent = userAgent,
        timeout = REQUEST_TIMEOUT,
        challengeSolver = null,
        allowTrackerThanks = allowsThanks,
        trackerThanksComment = thanksComment,
    )

internal fun splitCookies(text: String): List<String> = text.split(';').map(String::trim).filter(String::isNotEmpty)

/**
 * What must not be in anything that is stored or shown, see [containsSecret]. The names of users are too often a part of something else,
 * and the codes of a second factor are too short.
 */
internal fun ReleaseProviderConfig.findSecrets(): List<String> =
    credentials
        .filterKeys { it != SiteCredential.USERNAME && it != SiteCredential.PIN }
        .flatMap { (field, value) ->
            if (field == SiteCredential.COOKIES) splitCookies(value).map { it.substringAfter('=') } + value else listOf(value)
        }.filter { it.length >= MIN_SECRET_LENGTH }

private const val MIN_SECRET_LENGTH = 4

/** Shorter ones, like the number of a user, are often a part of something harmless. */
private const val MIN_PART_LENGTH = 8

/** What is around a value in an address or in JSON. */
private const val VALUE_ENDS = "\"/?&=#;"

/** Whether one of the [secrets] is a part of the text, or a whole value of it when it's short. */
internal fun String.containsSecret(secrets: List<String>): Boolean = secrets.any { hasValue(it) || hasValue(it.encodeURLParameter()) }

private fun String.hasValue(secret: String): Boolean {
    if (secret.length >= MIN_PART_LENGTH) return secret in this
    return generateSequence(indexOf(secret)) { indexOf(secret, it + 1) }.takeWhile { it >= 0 }.any { start ->
        val before = getOrNull(start - 1)
        val after = getOrNull(start + secret.length)
        (before == null || before in VALUE_ENDS) && (after == null || after in VALUE_ENDS)
    }
}

private fun DownloadProtocol.toLibrary(): Protocol =
    when (this) {
        DownloadProtocol.TORRENT -> Protocol.TORRENT
        DownloadProtocol.USENET -> Protocol.USENET
    }

/** Every site once, with all ways to connect to it. */
fun ReleaseProviderFactory.findCatalog(): List<CatalogSite> =
    descriptions.groupBy { it.siteId }.map { (siteId, routes) ->
        // The one that the site has its id from is the usual one.
        val sorted = routes.sortedByDescending { it.routeId == siteId }
        val name = sorted.first().name
        CatalogSite(
            id = siteId,
            name = name,
            routes = sorted.map { it.toRoute(it.nameRoute(sorted)) },
            aliases = sorted.flatMap { it.aliases + it.name }.distinct() - name,
        )
    }

private fun ReleaseProviderDescription.nameRoute(routes: List<ReleaseProviderDescription>): String =
    when {
        routes.size == 1 -> name
        routes.map { it.protocol }.distinct().size == routes.size -> if (protocol == DownloadProtocol.USENET) "Usenet" else "Torrents"
        routes.count { it.usesApi == usesApi } > 1 -> name
        usesApi -> "API"
        else -> "Website"
    }

private val ReleaseProviderDescription.usesApi: Boolean
    get() = signIns.first().any { it == SiteCredential.API_KEY || it == SiteCredential.PASSKEY }

fun ReleaseProviderDescription.toRoute(routeName: String = name): SiteRoute =
    SiteRoute(
        id = routeId,
        name = routeName,
        protocol = protocol,
        addresses = addresses,
        access = access.name,
        languages = languages,
        categories = categories.map { it.name },
        signIns = signIns.map { fields -> SiteSignIn(fields.map { it.name }) },
        optionalFields = optionalFields.map { it.name },
        needsThanks = needsThanks,
        needsThanksComment = needsThanksComment,
        problem = problem,
    )
