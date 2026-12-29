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
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.RequestPurpose
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderStatus
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.Url
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The time that limits are for. */
private val LIMIT_TIME = 24.hours
private val TEST_CATEGORIES = listOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS) + ReleaseCategory.entries
private const val TEST_TEXT = "1080p"
private val PLANNED_TIME = 1.hours

/** When a site has too many requests for the moment, a search waits for it instead of leaving it out. */
private val LIMIT_WAIT = 1.hours

/** Within [PLANNED_TIME]. */
private const val MAX_PLANNED_REQUESTS = 60

/** Of a limit that somebody has set, so that enough is left for people. */
private const val FEED_PERCENT = 40
private const val BACKGROUND_PERCENT = 70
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
) : ReleaseProviders {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val startedAt = clock.now()
    private val gates = HostGates(clock)

    /** How often the settings of a site were saved, so that answers to a request with older ones don't count anymore. */
    private val versions = ConcurrentHashMap<ReleaseProviderId, Int>()

    override suspend fun findEnabled(purpose: RequestPurpose): List<EnabledReleaseProvider> {
        // Before the settings are read, which can be saved meanwhile.
        val present = versions.toMap()
        return dao
            .findAll()
            .filter { it.isEnabled }
            .sortedBy { it.priority }
            .mapNotNull { connect(it, present[it.id] ?: 0, purpose) }
    }

    override suspend fun find(
        id: ReleaseProviderId,
        purpose: RequestPurpose,
    ): EnabledReleaseProvider? {
        val version = versions[id] ?: 0
        return dao.find(id)?.takeIf { it.isEnabled }?.let { connect(it, version, purpose) }
    }

    /** Has to be called when settings were saved. It's asked again at once, also after a refused login. */
    suspend fun forget(id: ReleaseProviderId) {
        versions.merge(id, 1) { present, one -> present + one }
        dao.deleteStatus(id)
    }

    /** The key, which is never logged from then on. Null when there is none, or when it can't be read. */
    fun readKey(row: ReleaseProviderRow): String? = row.secret?.let(secrets::decrypt)?.also(knownSecrets::hide)

    suspend fun findStatus(id: ReleaseProviderId): ReleaseProviderStatus {
        val now = clock.now()
        val row = dao.find(id)
        val status = dao.findStatus(id)
        val pause = row?.let { findPause(it, isKeyMissing(it), isDownload = false, RequestPurpose.PERSON) }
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
        val site = findSite(row.id) ?: return ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.NOT_FOUND)
        val key = readKey(row)
        if (site.needsKey && key == null) return ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.LOGIN_REFUSED)
        val config = row.toConfig(site, key)
        val provider = factory.create(row.id, config)
        val results = try {
            gates.pass(config.host, provider.spacing) {
                countRequest(row.id, isDownload = false, RequestPurpose.PERSON)
                val counter =
                    RequestCounter(throwIfLimited = {}, count = { countRequest(row.id, isDownload = false, RequestPurpose.PERSON) })
                withContext(counter) { withKnownErrors(provider) { provider.findSome() } }
            }
        } catch (e: ReleaseProviderException) {
            return ReleaseProviderCheck(isWorking = false, problem = e.problem.toModel())
        }
        val stored = dao.find(row.id)
        // It works again, so there is no reason to wait any longer.
        if (stored != null && stored.address == row.address && readKey(stored) == key) rememberSuccess(row.id, version)
        return ReleaseProviderCheck(isWorking = true, resultCount = results.size)
    }

    private suspend fun ReleaseProvider.findSome(): List<ReleaseMatch> {
        TEST_CATEGORIES.find { it in abilities.latestCategories }?.let { return findLatest(it, page = 1) }
        val category = TEST_CATEGORIES.first { it in abilities.categories }
        return search(ReleaseQuery(category).apply { text = TEST_TEXT })
    }

    private suspend fun connect(
        row: ReleaseProviderRow,
        version: Int,
        purpose: RequestPurpose,
    ): EnabledReleaseProvider? {
        // One that a newer server knew.
        val site = findSite(row.id) ?: return null
        val key = readKey(row)
        val isKeyMissing = site.needsKey && key == null
        val pause = findPause(row, isKeyMissing, isDownload = false, purpose)
        val config = row.toConfig(site, key)
        val provider = factory.create(row.id, config)
        return EnabledReleaseProvider(
            id = row.id,
            provider = GuardedProvider(provider, SiteGuard(row, version, provider, config.host, isKeyMissing, purpose)),
            rules = ProviderRules(
                priority = row.priority,
                minimumSeeders = row.minimumSeeders,
                multiLanguages = json.decodeFromString<List<String>>(row.multiLanguages).toSet(),
                isPaused = pause != null,
            ),
            seedingTarget = seedingTargetOf(row.ratioGoal, row.seedMinutesGoal, row.needsBothGoals),
            packSeedingTarget = seedingTargetOf(row.packRatioGoal, row.packSeedMinutesGoal, row.packNeedsBothGoals),
            problem = pause?.problem,
            pausedUntil = pause?.until,
        )
    }

    /** Decides whether the site is asked, and remembers how it went. */
    private inner class SiteGuard(
        private val row: ReleaseProviderRow,
        private val version: Int,
        private val provider: ReleaseProvider,
        private val host: String,
        private val isKeyMissing: Boolean,
        private val purpose: RequestPurpose,
    ) : GuardedProvider.Guard {
        override suspend fun <T> ask(
            isDownload: Boolean,
            request: suspend () -> T,
        ): T {
            throwIfPaused(isDownload)
            // The one before can have failed as well.
            return gates.pass(host, provider.spacing, purpose in BACKGROUND_PURPOSES, check = { throwIfPaused(isDownload) }) {
                countRequest(row.id, isDownload, purpose)
                val counter = RequestCounter({ throwIfPaused(isDownload) }, { countRequest(row.id, isDownload, purpose) })
                try {
                    withContext(counter) { withKnownErrors(provider, request) }.also { rememberSuccess(row.id, version) }
                } catch (e: ReleaseProviderException) {
                    // The site hasn't done anything wrong.
                    counter.refusal?.let { throw it }
                    rememberFailure(row.id, version, e, isDownload)
                    throw e
                }
            }
        }

        private suspend fun throwIfPaused(isDownload: Boolean) {
            val pause = findPause(row, isKeyMissing, isDownload, purpose) ?: return
            val problem = pause.problem.toProvider()
            throw ReleaseProviderException(
                problem,
                "${provider.name} is paused: ${problem.describe()}",
                retryAfterSeconds = pause.until?.let { (it - clock.now()).inWholeSeconds.coerceAtLeast(1) },
            )
        }
    }

    private fun findSite(id: ReleaseProviderId): ReleaseProviderDescription? = factory.descriptions.find { it.id == id }

    private fun isKeyMissing(row: ReleaseProviderRow): Boolean = findSite(row.id)?.needsKey == true && readKey(row) == null

    private fun ReleaseProviderRow.toConfig(
        site: ReleaseProviderDescription,
        key: String?,
    ) = ReleaseProviderConfig(address ?: site.addresses.first(), key)

    /** Null when it can be asked. */
    private suspend fun findPause(
        row: ReleaseProviderRow,
        isKeyMissing: Boolean,
        isDownload: Boolean,
        purpose: RequestPurpose,
    ): ProviderPause? {
        if (isKeyMissing) return ProviderPause(ProviderProblem.LOGIN_REFUSED, until = null)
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
        version: Int,
        error: ReleaseProviderException,
        isDownload: Boolean,
    ) {
        val problem = error.problem
        // Only this release is gone or broken, others can still be loaded.
        if (problem == ReleaseProviderProblem.NOT_FOUND || (isDownload && problem == ReleaseProviderProblem.UNEXPECTED_ANSWER)) return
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
        logger.info("{} doesn't work, it's asked again at {}", error.message, status.retryAt ?: "the next change of its settings")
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

/** Whether searches wait because of the limits of these sites. */
fun List<EnabledReleaseProvider>.areLimited(now: Instant): Boolean {
    val limited = filter { it.problem == ProviderProblem.LIMIT_REACHED }
    return limited.isNotEmpty() &&
        (limited.size == size || limited.any { site -> site.pausedUntil?.let { it > now && it - now <= LIMIT_WAIT } == true })
}

private fun Int.percent(share: Int): Int = (toLong() * share / 100).toInt()

private val ReleaseProvider.spacing: Duration get() = abilities.secondsBetweenRequests.seconds

private val ReleaseProviderConfig.host: String get() = Url(address).host.lowercase()

fun ReleaseProviderProblem.toModel(): ProviderProblem =
    when (this) {
        ReleaseProviderProblem.UNREACHABLE -> ProviderProblem.UNREACHABLE
        ReleaseProviderProblem.BLOCKED -> ProviderProblem.BLOCKED
        ReleaseProviderProblem.LIMIT_REACHED -> ProviderProblem.LIMIT_REACHED
        ReleaseProviderProblem.LOGIN_REFUSED -> ProviderProblem.LOGIN_REFUSED
        ReleaseProviderProblem.UNEXPECTED_ANSWER -> ProviderProblem.UNEXPECTED_ANSWER
        ReleaseProviderProblem.NOT_FOUND -> ProviderProblem.NOT_FOUND
    }

private fun ProviderProblem.toProvider(): ReleaseProviderProblem =
    when (this) {
        ProviderProblem.UNREACHABLE, ProviderProblem.TOO_SLOW -> ReleaseProviderProblem.UNREACHABLE
        ProviderProblem.BLOCKED -> ReleaseProviderProblem.BLOCKED
        ProviderProblem.LIMIT_REACHED -> ReleaseProviderProblem.LIMIT_REACHED
        ProviderProblem.LOGIN_REFUSED -> ReleaseProviderProblem.LOGIN_REFUSED
        ProviderProblem.UNEXPECTED_ANSWER -> ReleaseProviderProblem.UNEXPECTED_ANSWER
        ProviderProblem.NOT_FOUND -> ReleaseProviderProblem.NOT_FOUND
    }
