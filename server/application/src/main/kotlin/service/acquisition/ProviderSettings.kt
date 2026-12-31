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
package anystream.service.acquisition

import anystream.acquisition.provider.ReleaseProviderDescription
import anystream.acquisition.provider.ReleaseProviderFactory
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.acquisition.provider.findCatalog
import anystream.acquisition.provider.findNames
import anystream.acquisition.provider.findOrigin
import anystream.acquisition.provider.findSite
import anystream.acquisition.provider.isInOtherNetwork
import anystream.db.ReleaseProviderDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.api.NewReleaseProviderBody
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.SeedingGoalSettings
import anystream.models.api.SiteCatalog
import anystream.models.api.SiteCredential
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.Url
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val MAX_TEXT_LENGTH = 1024
private const val MAX_COOKIES_LENGTH = 8192
private const val MAX_NAME_LENGTH = 100
private const val MAX_LANGUAGES = 20
private const val COOKIE_HEADER = "Cookie:"
private const val NOT_ENCRYPTED =
    "The address starts with http://, so others in the network can read the account. Use one with https:// if the site has it."
private val PRIORITIES = 1..100
private val WEB_ADDRESS = Regex("https?://[^/?#\\s]+(/[^?#\\s]*)?", RegexOption.IGNORE_CASE)
private val LANGUAGE = Regex("[a-z]{3}")

private const val HAS_MOVED =
    "The site has another address now. Enter your account again, as the present one is only for the address before."

/** What can be sent as a header. */
private val PRINTABLE = ' '..'~'

/** Without what is only needed inside of the server. */
private val smallJson = Json { encodeDefaults = false }

/** Stores the settings of the sites that are searched. [StoredReleaseProviders] uses them. */
@SingleIn(ServerScope::class)
@Inject
class ProviderSettings(
    private val dao: ReleaseProviderDao,
    private val factory: ReleaseProviderFactory,
    private val providers: StoredReleaseProviders,
) {
    private val sites by lazy { factory.findCatalog() }

    /** By their ids, with the names that they have next to each other. */
    private val routes by lazy { sites.flatMap { it.routes }.associateBy { it.id } }

    @Volatile
    private var lastCatalog: Pair<String, String>? = null

    /**
     * A [SiteCatalog] with everything that can be added. It's the same until the server is updated or gets another language.
     *
     * @param language of the server.
     */
    fun findCatalogJson(language: String): String {
        lastCatalog?.let { (known, json) -> if (known == language) return json }
        return smallJson.encodeToString(SiteCatalog(sites, language)).also { lastCatalog = language to it }
    }

    /** Two new accounts of a site must not get the same id. */
    private val adding = Mutex()

    /** Has to run before anything is logged about the sites. */
    suspend fun start() {
        providers.start()
    }

    /** Only those that somebody has added, also when they are off. */
    suspend fun findAll(): List<ReleaseProviderInfo> {
        val rows = dao.findAll()
        val names = factory.findNames(rows)
        return rows.map { it.toInfo(names.getValue(it.id)) }.sortedBy { it.name.lowercase() }
    }

    /** What somebody wants to save or to try. */
    private class Change(
        val site: ReleaseProviderDescription,
        /** Null for a new account. */
        val stored: ReleaseProviderRow?,
        val settings: ReleaseProviderSettings,
        /** By the name of the field. Those that are missing stay, and empty ones are removed. */
        entered: Map<String, String>,
        val isOlderApp: Boolean = false,
    ) {
        val hasUnknownFields: Boolean = entered.keys.any { name -> SiteCredential.entries.none { it.name == name } }

        /** Without what the site doesn't use. */
        val credentials: Map<SiteCredential, String> = SiteCredential.entries
            .filter { field -> field in site.optionalFields || site.signIns.any { field in it } }
            .mapNotNull { field -> entered[field.name]?.let { field to clean(field, it) } }
            .toMap()

        private fun clean(
            field: SiteCredential,
            value: String,
        ): String {
            // Spaces can be a part of it.
            if (field == SiteCredential.PASSWORD) return value
            val text = value.trim()
            // People also copy the name of the header.
            val isHeader = field == SiteCredential.COOKIES && text.startsWith(COOKIE_HEADER, ignoreCase = true)
            return if (isHeader) text.drop(COOKIE_HEADER.length).trim() else text
        }
    }

    /**
     * What is wrong with the settings, in words for the person. The account has to be entered again for another address, else it
     * could be sent anywhere.
     *
     * @param isOlderApp whether it's from an app that doesn't know accounts yet, see [ReleaseProviderBody.credentials].
     */
    suspend fun findProblem(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
        isOlderApp: Boolean = false,
    ): String? = findChange(id, body, isOlderApp)?.let(::findProblem)

    suspend fun findProblem(body: NewReleaseProviderBody): String? {
        val change = findChange(body) ?: return "AnyStream doesn't know this site"
        return findProblem(change)
    }

    private fun findProblem(change: Change): String? {
        val site = change.site
        val settings = change.settings
        val address = settings.address?.trim().orEmpty()
        val texts = listOfNotNull(address, settings.userAgent, settings.thanksComment)
        val headers = listOfNotNull(settings.userAgent, change.credentials[SiteCredential.COOKIES])
        val goals = listOfNotNull(settings.seedingGoal, settings.packSeedingGoal)
        val limits = listOfNotNull(settings.searchLimit, settings.downloadLimit)
        val isTooLong = texts.any { it.length > MAX_TEXT_LENGTH } ||
            change.credentials.any { (field, value) ->
                value.length > if (field == SiteCredential.COOKIES) MAX_COOKIES_LENGTH else MAX_TEXT_LENGTH
            }
        return when {
            site.problem != null && (change.stored == null || settings.isEnabled) -> {
                site.problem
            }

            change.hasUnknownFields -> {
                "One of the fields isn't known"
            }

            isTooLong || (texts + change.credentials.values).any { it.any(Char::isISOControl) } ||
                headers.any { text -> text.any { it !in PRINTABLE } } -> {
                "One of the values is too long or has characters that aren't allowed"
            }

            settings.name.orEmpty().let { it.length > MAX_NAME_LENGTH || it.any(Char::isISOControl) } -> {
                "The name is too long or has characters that aren't allowed"
            }

            address.isNotEmpty() && (!WEB_ADDRESS.matches(address) || runCatching { Url(address) }.isFailure) -> {
                "The address must start with http:// or https:// and can't have parameters"
            }

            // It would be shown with the address.
            address.isNotEmpty() && Url(address).user != null -> {
                "The address can't have a user name or password"
            }

            address.isNotEmpty() && isInOtherNetwork(address) -> {
                "The server can't reach addresses in other networks, like I2P"
            }

            settings.priority !in PRIORITIES -> {
                "The priority must be between ${PRIORITIES.first} and ${PRIORITIES.last}"
            }

            settings.minimumSeeders < 0 -> {
                "The minimum number of seeders can't be negative"
            }

            goals.any { goal -> goal.ratio?.let { it.isFinite() && it >= 0 } == false || (goal.minutes ?: 0) < 0 } -> {
                "The seeding goals can't be negative"
            }

            limits.any { it < 1 } -> {
                "The limits must be at least 1"
            }

            settings.multiLanguages.size > MAX_LANGUAGES || !settings.multiLanguages.all { LANGUAGE.matches(it.trim().lowercase()) } -> {
                "One of the languages isn't known"
            }

            site.needsThanksComment && settings.allowsThanks && settings.thanksComment.isNullOrBlank() -> {
                "Enter the comment that is posted with the thanks"
            }

            else -> {
                findAccountProblem(change)
            }
        }
    }

    private fun findAccountProblem(change: Change): String? {
        val site = change.site
        val stored = change.stored
        if (stored != null && !site.keepsAccount(change.settings, stored)) {
            val missing = providers.readSavedCredentials(stored).keys - change.credentials.keys
            if (missing == setOf(SiteCredential.API_KEY)) return "Enter the key again, as the present one is only for the present address"
            if (missing.isNotEmpty()) return "Enter the account again, as the present one is only for the present address"
        }
        val row = change.toRow(ReleaseProviderId(site.routeId))
        if (!change.settings.isEnabled || providers.canSignIn(row, onlySearches = true)) return null
        val missing = site.signIns
            .singleOrNull()
            ?.minus(providers.readCredentials(row).keys)
            .orEmpty()
        return when {
            stored != null && change.credentials.isEmpty() && providers.hasOtherAddress(row) -> HAS_MOVED
            site.needsKey -> "Enter the key of your account at ${site.name}"
            missing.isEmpty() -> "Enter your account at ${site.name}"
            else -> "Enter the ${missing.joinToString(" and ") { it.label }} of your account at ${site.name}"
        }
    }

    /** The settings must be valid, see [findProblem]. Null when there is no such site. */
    suspend fun update(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
        isOlderApp: Boolean = false,
    ): ReleaseProviderInfo? {
        val change = findChange(id, body, isOlderApp) ?: return null
        val row = change.toRow(id)
        if (change.stored == null) {
            dao.save(row)
        } else if (!dao.update(row)) {
            return null
        }
        return finish(row)
    }

    /** Adds an account. The settings must be valid, see [findProblem]. */
    suspend fun add(body: NewReleaseProviderBody): ReleaseProviderInfo? {
        val change = findChange(body) ?: return null
        val row = adding.withLock { change.toRow(providers.createId(change.site.routeId)).also { dao.save(it) } }
        return finish(row)
    }

    private suspend fun finish(row: ReleaseProviderRow): ReleaseProviderInfo {
        providers.forget(row.id)
        return row.toInfo(factory.findNames(dao.findAll().filter { it.id != row.id } + row).getValue(row.id))
    }

    /** Tries settings without saving them. Null when there is no such site. */
    suspend fun check(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
        isOlderApp: Boolean = false,
    ): ReleaseProviderCheck? = findChange(id, body, isOlderApp)?.toRow(id)?.let { check(it) }

    /** The same for a new account. */
    suspend fun check(body: NewReleaseProviderBody): ReleaseProviderCheck? {
        val change = findChange(body) ?: return null
        return check(change.toRow(providers.createId(change.site.routeId)))
    }

    private suspend fun check(row: ReleaseProviderRow): ReleaseProviderCheck {
        val check = providers.test(row)
        return ReleaseProviderCheck(check.isWorking, check.problem, check.resultCount, findWarning(row))
    }

    /**
     * Removes an account with everything that was found with it. Waits for its running requests. Downloads and files stay.
     *
     * @return false when there is no such account.
     */
    suspend fun remove(id: ReleaseProviderId): Boolean = providers.remove(id) != null

    /** Older apps have all sites in their list, so that they also change those that aren't added yet. These have the id of the site. */
    private suspend fun findChange(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
        isOlderApp: Boolean,
    ): Change? {
        val stored = dao.find(id)
        val site = when {
            stored != null -> factory.findSite(stored)
            isOlderApp -> factory.find(id.value)?.takeIf { it.routeId == id.value }
            else -> null
        } ?: return null
        val key = body.key?.let { mapOf(SiteCredential.API_KEY.name to it) }.orEmpty()
        return Change(site, stored, body.settings, key + body.credentials, isOlderApp)
    }

    private fun findChange(body: NewReleaseProviderBody): Change? =
        factory.find(body.routeId)?.let { Change(it, stored = null, body.settings, body.credentials) }

    /** Whether the account is for the address of the [settings], or nobody has changed that. It isn't used while the site has moved. */
    private fun ReleaseProviderDescription.keepsAccount(
        settings: ReleaseProviderSettings,
        stored: ReleaseProviderRow,
    ): Boolean {
        val origin = findOrigin(cleanAddress(settings) ?: addresses.first())
        return origin == findOrigin(stored.address ?: addresses.first()) || origin == stored.credentialsOrigin
    }

    /** Null for the usual one, so that a new version of the server can change it. */
    private fun ReleaseProviderDescription.cleanAddress(settings: ReleaseProviderSettings): String? =
        settings.address
            ?.trim()
            ?.trimEnd('/')
            ?.takeUnless { it.isEmpty() || it == addresses.first() }

    private fun Change.toRow(id: ReleaseProviderId): ReleaseProviderRow {
        // Whatever signs in is only for the address that it was entered for.
        val present = stored?.takeIf { site.keepsAccount(settings, it) }
        val others = stored?.takeIf { isOlderApp }
        val row = ReleaseProviderRow(
            id = id,
            routeId = site.routeId,
            isEnabled = settings.isEnabled,
            address = site.cleanAddress(settings),
            secret = present?.secret,
            credentials = present?.credentials,
            credentialsOrigin = present?.credentialsOrigin,
            name = if (others == null) settings.name.clean() else others.name,
            userAgent = if (others == null) settings.userAgent.clean() else others.userAgent,
            allowsThanks = if (others == null) settings.allowsThanks && site.needsThanks else others.allowsThanks,
            thanksComment = if (others == null) settings.thanksComment.clean() else others.thanksComment,
            priority = settings.priority,
            minimumSeeders = settings.minimumSeeders,
            ratioGoal = settings.seedingGoal?.ratio,
            seedMinutesGoal = settings.seedingGoal?.minutes,
            needsBothGoals = settings.seedingGoal?.needsBoth == true,
            packRatioGoal = settings.packSeedingGoal?.ratio,
            packSeedMinutesGoal = settings.packSeedingGoal?.minutes,
            packNeedsBothGoals = settings.packSeedingGoal?.needsBoth == true,
            multiLanguages = json.encodeToString(settings.multiLanguages.map { it.trim().lowercase() }.distinct()),
            searchLimit = settings.searchLimit,
            downloadLimit = settings.downloadLimit,
        )
        // What can't be read stays as it is, until somebody enters it again.
        if (credentials.isEmpty()) return row
        return providers.withCredentials(row, providers.readCredentials(row) + credentials)
    }

    private fun String?.clean(): String? = this?.trim()?.ifEmpty { null }

    private fun findWarning(row: ReleaseProviderRow): String? {
        if (providers.hasOtherAddress(row)) return HAS_MOVED
        val address = row.address ?: factory.findSite(row)?.addresses?.first() ?: return null
        val isEncrypted = address.startsWith("https:", ignoreCase = true)
        return NOT_ENCRYPTED.takeIf { !isEncrypted && (row.secret != null || row.credentials != null) }
    }

    private suspend fun ReleaseProviderRow.toInfo(accountName: String): ReleaseProviderInfo {
        val site = factory.findSite(this)
        return ReleaseProviderInfo(
            id = id,
            name = accountName,
            protocol = site?.protocol,
            addresses = site?.addresses.orEmpty(),
            needsKey = site?.needsKey == true,
            categories = site
                ?.categories
                .orEmpty()
                .map { it.name },
            settings = toSettings(),
            hasKey = secret != null && !providers.hasOtherAddress(this),
            isKeyUnreadable = providers.areCredentialsUnreadable(this),
            status = providers.findStatus(id),
            route = site?.let { routes[it.routeId] },
            siteId = site?.siteId,
            siteName = site?.name,
            savedFields = providers.readCredentials(this).keys.map { it.name },
            isGone = site == null,
            warning = findWarning(this),
        )
    }
}

private val SiteCredential.label: String
    get() = when (this) {
        SiteCredential.API_KEY -> "key"
        SiteCredential.PASSKEY -> "passkey"
        SiteCredential.COOKIES -> "cookies"
        SiteCredential.USERNAME -> "user name"
        SiteCredential.PASSWORD -> "password"
        SiteCredential.PIN -> "two-factor code"
        SiteCredential.CSRF_TOKEN -> "CSRF token"
    }

private fun ReleaseProviderRow.toSettings(): ReleaseProviderSettings =
    ReleaseProviderSettings(
        isEnabled = isEnabled,
        address = address,
        priority = priority,
        minimumSeeders = minimumSeeders,
        seedingGoal = seedingGoalOf(ratioGoal, seedMinutesGoal, needsBothGoals),
        packSeedingGoal = seedingGoalOf(packRatioGoal, packSeedMinutesGoal, packNeedsBothGoals),
        multiLanguages = json.decodeFromString(multiLanguages),
        searchLimit = searchLimit,
        downloadLimit = downloadLimit,
        name = name,
        userAgent = userAgent,
        allowsThanks = allowsThanks == true,
        thanksComment = thanksComment,
    )

private fun seedingGoalOf(
    ratio: Double?,
    minutes: Int?,
    needsBoth: Boolean,
): SeedingGoalSettings? = if (ratio == null && minutes == null) null else SeedingGoalSettings(ratio, minutes, needsBoth)
