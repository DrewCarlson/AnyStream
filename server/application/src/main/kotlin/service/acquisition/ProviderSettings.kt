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

import anystream.acquisition.KnownSecrets
import anystream.acquisition.SecretStore
import anystream.acquisition.provider.ReleaseProviderDescription
import anystream.acquisition.provider.ReleaseProviderFactory
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.db.ReleaseProviderDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.ReleaseProviderStatus
import anystream.models.api.SeedingGoalSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.Url
import kotlinx.serialization.encodeToString

private const val MAX_TEXT_LENGTH = 1024
private const val MAX_LANGUAGES = 20
private val PRIORITIES = 1..100
private val WEB_ADDRESS = Regex("https?://[^/?#\\s]+(/[^?#\\s]*)?", RegexOption.IGNORE_CASE)
private val LANGUAGE = Regex("[a-z]{3}")

/** Stores the settings of the sites that are searched. [StoredReleaseProviders] uses them. */
@SingleIn(ServerScope::class)
@Inject
class ProviderSettings(
    private val dao: ReleaseProviderDao,
    private val factory: ReleaseProviderFactory,
    private val providers: StoredReleaseProviders,
    private val secrets: SecretStore,
    private val knownSecrets: KnownSecrets,
) {
    /** Has to run before anything is logged about the sites. */
    suspend fun start() {
        dao.findAll().forEach { providers.readKey(it) }
    }

    /** All that the server knows, also those that nobody has set up. */
    suspend fun findAll(): List<ReleaseProviderInfo> {
        val rows = dao.findAll().associateBy { it.id }
        return factory.descriptions.map { it.toInfo(rows[it.id]) }
    }

    /**
     * What is wrong with the settings, in words for the person. The key has to be entered again for another address, else it could
     * be sent anywhere.
     */
    suspend fun findProblem(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
    ): String? {
        val site = findSite(id) ?: return null
        val stored = dao.find(id)
        val settings = body.settings
        val address = settings.address?.trim().orEmpty()
        val newKey = body.key?.trim()
        val goals = listOfNotNull(settings.seedingGoal, settings.packSeedingGoal)
        val limits = listOfNotNull(settings.searchLimit, settings.downloadLimit)
        return when {
            listOfNotNull(address, newKey).any { it.length > MAX_TEXT_LENGTH || it.any(Char::isISOControl) } -> {
                "One of the values is too long or has characters that aren't allowed"
            }

            address.isNotEmpty() && (!WEB_ADDRESS.matches(address) || runCatching { Url(address) }.isFailure) -> {
                "The address must start with http:// or https:// and can't have parameters"
            }

            // It would be shown with the address.
            address.isNotEmpty() && Url(address).user != null -> {
                "The address can't have a user name or password"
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

            !site.needsKey -> {
                null
            }

            newKey == null && stored?.secret != null && !site.isSameAddress(settings, stored) -> {
                "Enter the key again, as the present one is only for the present address"
            }

            settings.isEnabled && !hasKey(newKey, stored) -> {
                "Enter the key of your account at ${site.name}"
            }

            else -> {
                null
            }
        }
    }

    /** The settings must be valid, see [findProblem]. Null when there is no such site. */
    suspend fun update(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
    ): ReleaseProviderInfo? {
        val site = findSite(id) ?: return null
        val row = body.toRow(site, stored = dao.find(id))
        dao.save(row)
        providers.forget(id)
        return site.toInfo(row)
    }

    /** Tries settings without saving them. Null when there is no such site. */
    suspend fun check(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
    ): ReleaseProviderCheck? {
        val site = findSite(id) ?: return null
        return providers.test(body.toRow(site, stored = dao.find(id)))
    }

    private fun findSite(id: ReleaseProviderId): ReleaseProviderDescription? = factory.descriptions.find { it.id == id }

    private fun hasKey(
        newKey: String?,
        stored: ReleaseProviderRow?,
    ): Boolean = if (newKey == null) stored?.let(providers::readKey) != null else newKey.isNotEmpty()

    private fun ReleaseProviderDescription.isSameAddress(
        settings: ReleaseProviderSettings,
        stored: ReleaseProviderRow,
    ): Boolean {
        val address = Url(cleanAddress(settings) ?: addresses.first())
        val present = Url(stored.address ?: addresses.first())
        return address.protocol == present.protocol && address.host.equals(present.host, ignoreCase = true) && address.port == present.port
    }

    /** Null for the usual one, so that a new version of the server can change it. */
    private fun ReleaseProviderDescription.cleanAddress(settings: ReleaseProviderSettings): String? =
        settings.address
            ?.trim()
            ?.trimEnd('/')
            ?.takeUnless { it.isEmpty() || it == addresses.first() }

    private fun ReleaseProviderBody.toRow(
        site: ReleaseProviderDescription,
        stored: ReleaseProviderRow?,
    ): ReleaseProviderRow {
        val newKey = key?.trim()
        return ReleaseProviderRow(
            id = site.id,
            isEnabled = settings.isEnabled,
            address = site.cleanAddress(settings),
            secret = when {
                !site.needsKey -> null
                newKey == null -> stored?.takeIf { site.isSameAddress(settings, it) }?.secret
                newKey.isEmpty() -> null
                else -> secrets.encrypt(newKey).also { knownSecrets.hide(newKey) }
            },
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
    }

    private suspend fun ReleaseProviderDescription.toInfo(row: ReleaseProviderRow?): ReleaseProviderInfo =
        ReleaseProviderInfo(
            id = id,
            name = name,
            protocol = protocol,
            addresses = addresses,
            needsKey = needsKey,
            categories = abilities.categories.map { it.name },
            settings = row?.toSettings() ?: ReleaseProviderSettings(),
            hasKey = row?.secret != null,
            isKeyUnreadable = row?.secret != null && providers.readKey(row) == null,
            status = if (row == null) ReleaseProviderStatus() else providers.findStatus(id),
        )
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
    )

private fun seedingGoalOf(
    ratio: Double?,
    minutes: Int?,
    needsBoth: Boolean,
): SeedingGoalSettings? = if (ratio == null && minutes == null) null else SeedingGoalSettings(ratio, minutes, needsBoth)
