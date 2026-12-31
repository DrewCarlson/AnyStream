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

import anystream.acquisition.KnownSecrets
import anystream.acquisition.SecretStore
import anystream.acquisition.decision.ProviderRules
import anystream.acquisition.decision.SeedingTarget
import anystream.acquisition.decision.seedingTargetOf
import anystream.db.ReleaseProviderDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.RequestPurpose
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderStatus
import anystream.models.api.SiteCredential
import anystream.util.ObjectId
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.Url
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Then a release is so old that it's hardly found again. */
private val THANKS_AGE = 365.days

/** The time that limits are for. */
private val LIMIT_TIME = 24.hours
private val TEST_CATEGORIES = listOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS) + ReleaseCategory.entries
private const val TEST_TEXT = "1080p"
private const val TEST_IMDB_ID = "tt0111161"
private const val TEST_TVDB_ID = 121361
private const val TEST_TMDB_ID = 278

/** How long a request of an account that is removed can still take. */
private val REMOVAL_WAIT = 90.seconds
private val PLANNED_TIME = 1.hours

/** When a site has too many requests for the moment, a search waits for it instead of leaving it out. */
private val LIMIT_WAIT = 1.hours

/** Within [PLANNED_TIME]. */
private const val MAX_PLANNED_REQUESTS = 60

/** Of a limit that somebody has set, so that enough is left for people. */
private const val FEED_PERCENT = 40
private const val BACKGROUND_PERCENT = 70
private val PROBLEMS_OF_RELEASES = setOf(ReleaseProviderProblem.NOT_FOUND, ReleaseProviderProblem.THANKS_NEEDED)
private val BACKGROUND_PURPOSES = setOf(RequestPurpose.FEED, RequestPurpose.PLANNED)

/** A site that somebody has turned on. */
class EnabledReleaseProvider(
    val id: ReleaseProviderId,
    /**
     * Waits between requests, counts them, and remembers errors, so callers only have to handle a [ReleaseProviderException].
     * Its waiting time counts for the limits of a search.
     */
    val provider: ReleaseProvider,
    val rules: ProviderRules,
    /** Null for the one of the client. */
    val seedingTarget: SeedingTarget? = null,
    /** For whole seasons, null for the same one. */
    val packSeedingTarget: SeedingTarget? = null,
    /** Why it isn't asked at the moment, null when it is. */
    val problem: ProviderProblem? = null,
    /** Null with a [problem] that only new settings can solve. */
    val pausedUntil: Instant? = null,
    /** Accounts at the same one wait for each other. */
    val host: String? = null,
)

/** The sites that can be searched, with their limits and the state of their last requests. */
interface ReleaseProviders {
    /**
     * Also those that are paused, which throw at once when they are asked.
     *
     * @param purpose of the requests that follow. Those of people can use more of the limits.
     */
    suspend fun findEnabled(purpose: RequestPurpose = RequestPurpose.PERSON): List<EnabledReleaseProvider>

    /** Null when it's off or unknown, so nothing is loaded from it anymore. */
    suspend fun find(
        id: ReleaseProviderId,
        purpose: RequestPurpose = RequestPurpose.PERSON,
    ): EnabledReleaseProvider?

    /** What people call the accounts, also those that are off. */
    suspend fun findNames(): Map<ReleaseProviderId, String> = findEnabled().associate { it.id to it.provider.name }

    /** Whether thanks could have been posted for the release, so that only a person loads it again. */
    suspend fun hasThanked(
        id: ReleaseProviderId,
        releaseKey: String,
    ): Boolean

    /** Whether the account is being removed or is gone, so that nothing that was found with it is stored anymore. */
    fun isRemoved(id: ReleaseProviderId): Boolean = false
}

@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<ReleaseProviders>(),
)
@Inject
class StoredReleaseProviders(
    private val dao: ReleaseProviderDao,
    private val factory: ReleaseProviderFactory,
    private val secrets: SecretStore,
    private val knownSecrets: KnownSecrets,
    private val clock: Clock,
) : ReleaseProviders,
    AutoCloseable {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val startedAt = clock.now()
    private val gates = HostGates(clock)

    /** The client that they share is closed after the last one. */
    private val sessions = AccountSessions(factory::create, factory::close)

    /** Those that are asked nothing anymore. */
    private val removed = ConcurrentHashMap.newKeySet<ReleaseProviderId>()

    /** Those whose removal still waits for something. */
    private val removing = ConcurrentHashMap.newKeySet<ReleaseProviderId>()

    /** How often the settings of a site were saved, so that answers to a request with older ones don't count anymore. */
    private val versions = ConcurrentHashMap<ReleaseProviderId, Int>()

    /** Has to run before anything is logged about the sites. */
    suspend fun start() {
        for (row in dao.findAll()) {
            readSavedCredentials(row)
            // It can have another name since an update.
            val site = findSite(row) ?: continue
            val hasAccount = row.secret != null || row.credentials != null
            // An older server didn't store where the account belongs to.
            val origin = row.credentialsOrigin ?: findOrigin(row.address ?: site.addresses.first()).takeIf { hasAccount }
            val next = row.copy(routeId = site.routeId, credentialsOrigin = origin)
            if (next != row) dao.save(next)
        }
    }

    override suspend fun findEnabled(purpose: RequestPurpose): List<EnabledReleaseProvider> {
        val rows = dao.findAll()
        val names = factory.findNames(rows)
        return rows
            .filter { it.isEnabled }
            .sortedWith(compareBy({ it.priority }, { names.getValue(it.id).lowercase() }))
            .mapNotNull { connect(it, names.getValue(it.id), purpose) }
    }

    override suspend fun find(
        id: ReleaseProviderId,
        purpose: RequestPurpose,
    ): EnabledReleaseProvider? {
        val rows = dao.findAll()
        val row = rows.find { it.id == id && it.isEnabled } ?: return null
        return connect(row, factory.findNames(rows).getValue(id), purpose)
    }

    override suspend fun findNames(): Map<ReleaseProviderId, String> = factory.findNames(dao.findAll())

    /** For another account. The first one of a site has the same id as it. */
    suspend fun createId(routeId: String): ReleaseProviderId {
        val usual = ReleaseProviderId(routeId)
        return if (dao.find(usual) == null) usual else ReleaseProviderId(ObjectId.next())
    }

    /** Null when the server doesn't know the site anymore. */
    fun findSite(row: ReleaseProviderRow): ReleaseProviderDescription? = factory.findSite(row)

    /** Whether the server knows the site and can search it. */
    fun canAdd(routeId: String): Boolean = factory.find(routeId)?.let { it.problem == null } == true

    override suspend fun hasThanked(
        id: ReleaseProviderId,
        releaseKey: String,
    ): Boolean = dao.hasThanked(id, releaseKey)

    override fun isRemoved(id: ReleaseProviderId): Boolean = id in removed

    /** Has to be called when settings were saved. It's asked again at once, also after a refused login. */
    suspend fun forget(id: ReleaseProviderId) {
        if (id !in removing) removed -= id
        versions.merge(id, 1) { present, one -> present + one }
        val row = dao.find(id)
        val site = row?.let(::findSite)
        // A running request still ends with the one before.
        if (row == null || site == null || !sessions.has(id, site.routeId, row.toConfig(site))) sessions.remove(id)
        dao.deleteStatus(id)
    }

    /**
     * Removes an account with everything that was found with it. Its running requests end before. Downloads and files stay.
     *
     * @return the titles whose stored releases have changed, or null when there is no such account.
     */
    suspend fun remove(id: ReleaseProviderId): Set<MetadataId>? =
        // Else one would stay that is never asked again.
        withContext(NonCancellable) {
            if (dao.find(id) == null) return@withContext null
            removing += id
            removed += id
            versions.merge(id, 1) { present, one -> present + one }
            try {
                withTimeoutOrNull(REMOVAL_WAIT) { sessions.awaitUnused(id) }
                sessions.remove(id)
                dao.delete(id, clock.now())
            } finally {
                removing -= id
                // It wasn't possible, or there is a new one with the same id.
                if (dao.find(id) != null) removed -= id
            }
        }

    /** Ends all sessions, those that are used after their last request. */
    override fun close() = sessions.close()

    /**
     * What the account signs in with, which is never logged from then on. Without what can't be read, and empty when the site has another
     * address than the one that it was entered for.
     */
    fun readCredentials(row: ReleaseProviderRow): Map<SiteCredential, String> {
        val saved = readSavedCredentials(row)
        return if (hasOtherAddress(row)) emptyMap() else saved
    }

    /** Whether the site has moved since the account was entered, which is never sent anywhere else. */
    fun hasOtherAddress(row: ReleaseProviderRow): Boolean {
        val origin = row.credentialsOrigin ?: return false
        val address = row.address ?: findSite(row)?.addresses?.first() ?: return false
        return origin != findOrigin(address)
    }

    /** Also those that are for another address. */
    fun readSavedCredentials(row: ReleaseProviderRow): Map<SiteCredential, String> {
        val key = row.secret
            ?.let(secrets::decrypt)
            ?.let { mapOf(SiteCredential.API_KEY to it) }
            .orEmpty()
        val others = row.credentials?.let(secrets::decrypt)?.let { text ->
            runCatching { json.decodeFromString<Map<String, String>>(text) }.getOrNull()
        }
        val names = SiteCredential.entries.associateBy { it.name }
        val all = key + others.orEmpty().mapNotNull { (name, value) -> names[name]?.let { it to value } }
        hide(all)
        return all
    }

    /** Whether something was encrypted with another key, like in a backup from another server. */
    fun areCredentialsUnreadable(row: ReleaseProviderRow): Boolean =
        listOfNotNull(row.secret, row.credentials).any { secrets.decrypt(it) == null }

    /** The row with these instead of the ones before. */
    fun withCredentials(
        row: ReleaseProviderRow,
        credentials: Map<SiteCredential, String>,
    ): ReleaseProviderRow {
        val present = credentials.filterValues { it.isNotEmpty() }
        hide(present)
        val others = present.filterKeys { it != SiteCredential.API_KEY }.mapKeys { it.key.name }
        val address = row.address ?: findSite(row)?.addresses?.first()
        return row.copy(
            secret = present[SiteCredential.API_KEY]?.let(secrets::encrypt),
            credentials = others.ifEmpty { null }?.let { secrets.encrypt(json.encodeToString(it)) },
            credentialsOrigin = address?.takeIf { present.isNotEmpty() }?.let(::findOrigin),
        )
    }

    private fun hide(credentials: Map<SiteCredential, String>) {
        credentials.forEach { (field, value) ->
            knownSecrets.hide(value)
            if (field == SiteCredential.COOKIES) splitCookies(value).forEach { knownSecrets.hide(it.substringAfter('=')) }
        }
    }

    /** Whether nothing is missing to search it, or also to download from it. */
    fun canSignIn(
        row: ReleaseProviderRow,
        onlySearches: Boolean = false,
    ): Boolean {
        val site = findSite(row) ?: return false
        return factory.canSignIn(site.routeId, row.toConfig(site), onlySearches)
    }

    suspend fun findStatus(id: ReleaseProviderId): ReleaseProviderStatus {
        val now = clock.now()
        val row = dao.find(id)
        val status = dao.findStatus(id)
        val pause = row?.let { findPause(it, isDownload = false, RequestPurpose.PERSON) }
        val problem = pause?.problem ?: status?.problem
        return ReleaseProviderStatus(
            problem = problem,
            failedAt = status?.failedAt,
            succeededAt = status?.succeededAt,
            pausedUntil = pause?.until,
            needsAttention = row?.isEnabled == true &&
                (problem == ProviderProblem.LOGIN_REFUSED || status?.needsAttention(now) == true),
            searchCount = dao.countRequests(id, isDownload = false, since = now - LIMIT_TIME),
            downloadCount = dao.countRequests(id, isDownload = true, since = now - LIMIT_TIME),
        )
    }

    /** A small search with settings that don't have to be saved, also when the site is off or paused. Still waits between requests. */
    suspend fun test(row: ReleaseProviderRow): ReleaseProviderCheck {
        val version = versions[row.id] ?: 0
        val site = findSite(row)
        if (site == null || site.problem != null) return ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.NOT_FOUND)
        if (row.id in removing) return ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.NOT_FOUND)
        if (!canSignIn(row, onlySearches = true)) return ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.LOGIN_REFUSED)
        val config = row.toConfig(site)

        suspend fun run(provider: ReleaseProvider): ReleasePage =
            gates.pass(config.host, provider.spacing) {
                countRequest(row.id, isDownload = false, RequestPurpose.PERSON)
                val counter =
                    RequestCounter(
                        isDownload = false,
                        throwIfLimited = {},
                        count = { countRequest(row.id, isDownload = false, RequestPurpose.PERSON) },
                    )
                withContext(counter) { withKnownErrors(provider) { provider.findSome() } }
            }
        val results = try {
            // Some only allow one session at a time.
            if (sessions.has(row.id, site.routeId, config)) {
                sessions.use(row.id, site.routeId, config, ::run)
            } else {
                factory.create(site.routeId, config).use { run(it) }
            }
        } catch (e: ReleaseProviderException) {
            return ReleaseProviderCheck(isWorking = false, problem = e.problem.toModel())
        }
        // It works again, so there is no reason to wait any longer.
        if (dao.find(row.id)?.let { findSite(it)?.routeId == site.routeId && it.toConfig(site) == config } == true) {
            rememberSuccess(row.id, version)
        }
        return ReleaseProviderCheck(isWorking = true, resultCount = results.releases.size)
    }

    private suspend fun ReleaseProvider.findSome(): ReleasePage {
        TEST_CATEGORIES.find { it in abilities.latestCategories }?.let { return findLatest(it, page = 1) }
        val categories = TEST_CATEGORIES.filter { it in abilities.categories }
        val texts = categories.map { ReleaseQuery(it).apply { text = TEST_TEXT } }
        val ids = categories.map { category ->
            ReleaseQuery(category).apply {
                imdbId = TEST_IMDB_ID
                tmdbId = TEST_TMDB_ID
                tvdbId = TEST_TVDB_ID
            }
        }
        val query = (texts + ids).find(::canSearch) ?: throw ReleaseProviderException(
            ReleaseProviderProblem.UNEXPECTED_ANSWER,
            "$name can't be searched",
        )
        return search(query)
    }

    private suspend fun connect(
        row: ReleaseProviderRow,
        name: String,
        purpose: RequestPurpose,
    ): EnabledReleaseProvider? {
        // One that a newer server knew.
        val site = findSite(row)?.takeIf { it.problem == null } ?: return null
        if (row.id in removed) return null
        val pause = findPause(row, isDownload = false, purpose)
        val config = row.toConfig(site)
        return EnabledReleaseProvider(
            id = row.id,
            provider = GuardedProvider(
                row.id.value,
                name,
                sessions.find(row.id, site.routeId, config),
                SiteGuard(row.id, name, purpose),
            ),
            rules = ProviderRules(
                priority = row.priority,
                minimumSeeders = row.minimumSeeders,
                multiLanguages = json.decodeFromString<List<String>>(row.multiLanguages).toSet(),
                isPaused = pause != null,
                needsThanks = site.needsThanks && row.allowsThanks != true,
                postsThanks = site.needsThanks && row.allowsThanks == true,
            ),
            seedingTarget = seedingTargetOf(row.ratioGoal, row.seedMinutesGoal, row.needsBothGoals),
            packSeedingTarget = seedingTargetOf(row.packRatioGoal, row.packSeedMinutesGoal, row.packNeedsBothGoals),
            problem = pause?.problem,
            pausedUntil = pause?.until,
            host = config.host,
        )
    }

    private class Account(
        val row: ReleaseProviderRow,
        val site: ReleaseProviderDescription,
        val config: ReleaseProviderConfig,
        val version: Int,
    )

    /** Decides whether the site is asked, and remembers how it went. Always with the present settings, which can have changed since. */
    private inner class SiteGuard(
        private val id: ReleaseProviderId,
        private val name: String,
        private val purpose: RequestPurpose,
    ) : GuardedProvider.Guard {
        override suspend fun <T> ask(
            releaseKey: String?,
            request: suspend (ReleaseProvider) -> T,
        ): T {
            val isDownload = releaseKey != null
            val first = findAccount()
            // Nobody has to wait or is asked anything for that.
            if (isDownload && first.site.needsThanks && !first.config.allowsThanks) throw needsThanks()
            throwIfPaused(first.row, isDownload)
            val spacing = first.site.abilities.secondsBetweenRequests.seconds
            // The one before can have failed as well.
            return gates.pass(
                host = first.config.host,
                spacing = spacing,
                isInBackground = purpose in BACKGROUND_PURPOSES,
                // Two tries at the same time could both post thanks.
                isAlone = SiteCredential.PASSWORD in first.config.credentials || (isDownload && first.site.needsThanks),
                check = { throwIfPaused(findAccount().row, isDownload) },
            ) {
                val account = findAccount()
                sessions.use(id, account.site.routeId, account.config) {
                    // Whoever removes it only waits for requests that have started.
                    if (id in removed) {
                        sessions.remove(id)
                        throw notThere()
                    }
                    ask(account, it, releaseKey, request)
                }
            }
        }

        private suspend fun <T> ask(
            account: Account,
            provider: ReleaseProvider,
            releaseKey: String?,
            request: suspend (ReleaseProvider) -> T,
        ): T {
            val isDownload = releaseKey != null
            // Another try can have posted them while this one has waited.
            val isFirstTry = releaseKey != null && account.site.needsThanks && currentCoroutineContext()[FirstTry] != null
            if (isFirstTry && dao.hasThanked(id, releaseKey)) throw needsThanks()
            // A download can fail before its file is asked for.
            if (!isDownload) countRequest(id, isDownload = false, purpose)
            val counter = RequestCounter(
                isDownload = isDownload,
                // The page of a file that is wanted isn't a search in the background, so only the limit of the site counts for it.
                throwIfLimited = { isFile ->
                    throwIfPaused(account.row, isFile, if (isDownload && !isFile) RequestPurpose.PERSON else purpose)
                },
                count = { isFile ->
                    // Before the request, as nobody knows how it ends. Any of them can be the one with the thanks.
                    if (releaseKey != null && account.site.needsThanks) rememberThanks(releaseKey)
                    countRequest(id, isFile, purpose)
                },
            )
            return try {
                withContext(counter) { withKnownErrors(provider) { request(provider) } }.also { rememberSuccess(id, account.version) }
            } catch (e: SeveralFilesException) {
                rememberSuccess(id, account.version)
                throw e
            } catch (e: ReleaseProviderException) {
                // The site hasn't done anything wrong.
                counter.refusal?.let { throw it }
                rememberFailure(id, name, account.version, e, isDownload)
                throw e
            }
        }

        private suspend fun rememberThanks(releaseKey: String) {
            val now = clock.now()
            dao.deleteThanks(before = now - THANKS_AGE)
            if (id !in removed) dao.addThanks(id, releaseKey, now)
        }

        private fun needsThanks(): ReleaseProviderException {
            val problem = ReleaseProviderProblem.THANKS_NEEDED
            return ReleaseProviderException(problem, "$name: ${problem.describe()}")
        }

        private fun notThere() = ReleaseProviderException(ReleaseProviderProblem.NOT_FOUND, "$name was turned off or removed")

        private suspend fun findAccount(): Account {
            // Before the settings are read, which can be saved meanwhile.
            val version = versions[id] ?: 0
            val row = dao.find(id)?.takeIf { it.isEnabled && id !in removed }
            val site = row?.let(::findSite)?.takeIf { it.problem == null }
                ?: throw notThere()
            return Account(row, site, row.toConfig(site), version)
        }

        private suspend fun throwIfPaused(
            row: ReleaseProviderRow,
            isDownload: Boolean,
            purpose: RequestPurpose = this.purpose,
        ) {
            val pause = findPause(row, isDownload, purpose) ?: return
            val problem = pause.problem.toProvider()
            throw ReleaseProviderException(
                problem,
                "$name is paused: ${problem.describe()}",
                retryAfterSeconds = pause.until?.let { (it - clock.now()).inWholeSeconds.coerceAtLeast(1) },
            )
        }
    }

    private fun ReleaseProviderRow.toConfig(site: ReleaseProviderDescription) =
        ReleaseProviderConfig(
            address = address ?: site.addresses.first(),
            credentials = readCredentials(this),
            userAgent = userAgent?.ifBlank { null },
            allowsThanks = allowsThanks == true,
            thanksComment = thanksComment?.ifBlank { null },
        )

    /** Null when it can be asked. */
    private suspend fun findPause(
        row: ReleaseProviderRow,
        isDownload: Boolean,
        purpose: RequestPurpose,
    ): ProviderPause? {
        if (!canSignIn(row, onlySearches = !isDownload)) return ProviderPause(ProviderProblem.LOGIN_REFUSED, until = null)
        val now = clock.now()
        dao.findStatus(row.id)?.findPause(now)?.let { return it }
        val until = row.findLimits(isDownload, purpose).mapNotNull { limit ->
            if (limit.count == 0) return@mapNotNull now + limit.time
            dao.findRequestTime(row.id, isDownload, since = now - limit.time, position = limit.count, limit.purposes)?.plus(limit.time)
        }
        return until.maxOrNull()?.let { ProviderPause(ProviderProblem.LIMIT_REACHED, it) }
    }

    private class RequestLimit(
        val count: Int,
        val time: Duration = LIMIT_TIME,
        /** Only counts these. */
        val purposes: Set<RequestPurpose> = RequestPurpose.entries.toSet(),
    )

    private fun ReleaseProviderRow.findLimits(
        isDownload: Boolean,
        purpose: RequestPurpose,
    ): List<RequestLimit> =
        buildList {
            if (purpose == RequestPurpose.PLANNED && !isDownload) add(RequestLimit(MAX_PLANNED_REQUESTS, PLANNED_TIME, setOf(purpose)))
            val limit = (if (isDownload) downloadLimit else searchLimit) ?: return@buildList
            add(RequestLimit(limit))
            if (purpose in BACKGROUND_PURPOSES) add(RequestLimit(limit.percent(BACKGROUND_PERCENT), purposes = BACKGROUND_PURPOSES))
            if (purpose == RequestPurpose.FEED && !isDownload) {
                add(RequestLimit(limit.percent(FEED_PERCENT), purposes = setOf(purpose)))
            }
        }

    private suspend fun countRequest(
        id: ReleaseProviderId,
        isDownload: Boolean,
        purpose: RequestPurpose,
    ) {
        val now = clock.now()
        dao.deleteRequests(before = now - LIMIT_TIME)
        dao.addRequest(id, isDownload, now, purpose)
    }

    /** So that nothing unexpected of one site ends a whole search. */
    private suspend fun <T> withKnownErrors(
        provider: ReleaseProvider,
        request: suspend () -> T,
    ): T =
        try {
            request()
        } catch (e: ReleaseProviderException) {
            throw e
        } catch (e: SeveralFilesException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // The message could have an address.
            logger.warn("The answer of {} couldn't be used: {}", provider.name, e::class.simpleName)
            val problem = ReleaseProviderProblem.UNEXPECTED_ANSWER
            throw ReleaseProviderException(problem, "${provider.name}: ${problem.describe()}")
        }

    private suspend fun rememberSuccess(
        id: ReleaseProviderId,
        version: Int,
    ) {
        if (isCurrent(id, version)) dao.saveStatus(dao.findStatus(id).afterSuccess(id, clock.now()))
    }

    private suspend fun rememberFailure(
        id: ReleaseProviderId,
        name: String,
        version: Int,
        error: ReleaseProviderException,
        isDownload: Boolean,
    ) {
        val problem = error.problem
        // Only this release is gone or broken, others can still be loaded.
        if (problem in PROBLEMS_OF_RELEASES || (isDownload && problem == ReleaseProviderProblem.UNEXPECTED_ANSWER)) return
        if (!isCurrent(id, version)) return
        val status = dao.findStatus(id).afterFailure(
            id = id,
            problem = problem,
            retryAfterSeconds = error.retryAfterSeconds,
            now = clock.now(),
            startedAt = startedAt,
            isOffline = problem == ReleaseProviderProblem.UNREACHABLE && areOthersUnreachable(id),
        )
        dao.saveStatus(status)
        val description = "$name: ${problem.describe()}"
        logger.info("{}, it's asked again at {}", description, status.retryAt ?: "the next change of its settings")
    }

    private fun isCurrent(
        id: ReleaseProviderId,
        version: Int,
    ): Boolean = (versions[id] ?: 0) == version

    /** Then it's most likely the connection of the server. With a single site, nobody knows. */
    private suspend fun areOthersUnreachable(id: ReleaseProviderId): Boolean {
        val others = dao.findAll().filter { it.isEnabled && it.id != id }.map { it.id }
        val problems = dao.findStatuses().associate { it.providerId to it.problem }
        return others.isNotEmpty() && others.all { problems[it] == ProviderProblem.UNREACHABLE }
    }
}

/** Null when the server doesn't know the site anymore. */
fun ReleaseProviderFactory.findSite(row: ReleaseProviderRow): ReleaseProviderDescription? = find(row.routeId ?: row.id.value)

/** What people call each account. Several without a name of their own are counted. */
fun ReleaseProviderFactory.findNames(rows: Collection<ReleaseProviderRow>): Map<ReleaseProviderId, String> {
    val counts = mutableMapOf<String, Int>()
    // The first one has the id of its site, those of others have their time in them.
    return rows.sortedWith(compareBy({ it.id.value != it.routeId }, { it.id.value })).associate { row ->
        val site = findSite(row)?.name ?: row.routeId ?: row.id.value
        val number = counts.merge(site, 1, Int::plus) ?: 1
        row.id to (row.name?.ifBlank { null } ?: if (number == 1) site else "$site $number")
    }
}

/** Whether searches wait because of the limits of these sites. */
fun List<EnabledReleaseProvider>.areLimited(now: Instant): Boolean {
    val limited = filter { it.problem == ProviderProblem.LIMIT_REACHED }
    return limited.isNotEmpty() &&
        (limited.size == size || limited.any { site -> site.pausedUntil?.let { it > now && it - now <= LIMIT_WAIT } == true })
}

private fun Int.percent(share: Int): Int = (toLong() * share / 100).toInt()

private val ReleaseProvider.spacing: Duration get() = abilities.secondsBetweenRequests.seconds

/** What an account belongs to, like https://site.test:443. */
fun findOrigin(address: String): String = Url(address).let { "${it.protocol.name}://${it.host.lowercase()}:${it.port}" }

private val ReleaseProviderConfig.host: String get() = Url(address).host.lowercase()

fun ReleaseProviderProblem.toModel(): ProviderProblem =
    when (this) {
        ReleaseProviderProblem.UNREACHABLE -> ProviderProblem.UNREACHABLE
        ReleaseProviderProblem.BLOCKED -> ProviderProblem.BLOCKED
        ReleaseProviderProblem.MOVED -> ProviderProblem.MOVED
        ReleaseProviderProblem.LIMIT_REACHED -> ProviderProblem.LIMIT_REACHED
        ReleaseProviderProblem.LOGIN_REFUSED -> ProviderProblem.LOGIN_REFUSED
        ReleaseProviderProblem.UNEXPECTED_ANSWER -> ProviderProblem.UNEXPECTED_ANSWER
        ReleaseProviderProblem.NOT_FOUND -> ProviderProblem.NOT_FOUND
        ReleaseProviderProblem.THANKS_NEEDED -> ProviderProblem.THANKS_NEEDED
    }

private fun ProviderProblem.toProvider(): ReleaseProviderProblem =
    when (this) {
        ProviderProblem.UNREACHABLE, ProviderProblem.TOO_SLOW -> ReleaseProviderProblem.UNREACHABLE
        ProviderProblem.BLOCKED -> ReleaseProviderProblem.BLOCKED
        ProviderProblem.MOVED -> ReleaseProviderProblem.MOVED
        ProviderProblem.LIMIT_REACHED -> ReleaseProviderProblem.LIMIT_REACHED
        ProviderProblem.LOGIN_REFUSED -> ReleaseProviderProblem.LOGIN_REFUSED
        ProviderProblem.UNEXPECTED_ANSWER -> ReleaseProviderProblem.UNEXPECTED_ANSWER
        ProviderProblem.NOT_FOUND -> ReleaseProviderProblem.NOT_FOUND
        ProviderProblem.THANKS_NEEDED -> ReleaseProviderProblem.THANKS_NEEDED
    }
