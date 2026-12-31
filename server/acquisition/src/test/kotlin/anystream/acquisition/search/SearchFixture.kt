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
package anystream.acquisition.search

import anystream.acquisition.automation.AutomationGate
import anystream.acquisition.automation.DownloadPlaces
import anystream.acquisition.automation.createWantedItems
import anystream.acquisition.decision.GB
import anystream.acquisition.decision.ProviderRules
import anystream.acquisition.decision.SeedingTarget
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.EnabledReleaseProvider
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.provider.ReleasePage
import anystream.acquisition.provider.ReleaseProtocol
import anystream.acquisition.provider.ReleaseProvider
import anystream.acquisition.provider.ReleaseProviderAbilities
import anystream.acquisition.provider.ReleaseProviderException
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.provider.ReleaseQuery
import anystream.acquisition.tracking.NZB
import anystream.acquisition.tracking.ReversedSecrets
import anystream.acquisition.tracking.TrackerFixture
import anystream.acquisition.tracking.magnet
import anystream.acquisition.wanted.RequestFixture
import anystream.db.AutomationStateDao
import anystream.db.ReleaseBlocking
import anystream.db.ReleaseSearchDao
import anystream.db.SettingsDao
import anystream.db.StoredReleaseDao
import anystream.db.replaceTitleSearch
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.DownloadClientType
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.RequestPurpose
import anystream.models.StartObstacle
import anystream.models.TitleAliasRow
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchReleasesBody
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.last
import org.jooq.DSLContext
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal const val SECRET = "hidden-passkey"

/** 40 hexadecimal digits. */
internal fun hash(number: Int): String = number.toString(16).padStart(40, '0')

internal fun match(
    title: String,
    number: Int? = null,
    id: String = "id-$title",
    change: ReleaseMatch.() -> Unit = {},
): ReleaseMatch =
    ReleaseMatch(id, title).apply {
        reference = """{"id":"$id"}"""
        infoHash = number?.let(::hash)
        sizeBytes = 2 * GB
        seeders = 20
        change()
    }

internal fun siteError(problem: ReleaseProviderProblem) = ReleaseProviderException(problem, "The address had a $SECRET")

/** Answers from memory. */
internal class FakeSite(
    override val id: String,
    override val protocol: ReleaseProtocol = ReleaseProtocol.TORRENT,
    changeAbilities: ReleaseProviderAbilities.() -> Unit = {},
) : ReleaseProvider {
    override val name: String = "Site $id"
    override val abilities = ReleaseProviderAbilities().apply {
        categories = setOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS)
        hasAllCategories = true
        changeAbilities()
    }
    val queries = CopyOnWriteArrayList<ReleaseQuery>()
    val opened = CopyOnWriteArrayList<String>()
    val openedIds = CopyOnWriteArrayList<String>()
    val texts: List<String?> get() = queries.map { it.text }
    var answer: suspend (ReleaseQuery) -> List<ReleaseMatch> = { emptyList() }

    /** Whether it has more on the next page. */
    var hasMore: (ReleaseQuery) -> Boolean = { false }
    var load: suspend (ReleaseMatch) -> DownloadSource = { release ->
        if (protocol == ReleaseProtocol.USENET) NZB else magnet(checkNotNull(release.infoHash), release.title)
    }

    /** Those that were chosen, one for each time that something was opened. */
    val chosenFiles = CopyOnWriteArrayList<String?>()

    fun has(vararg matches: ReleaseMatch): FakeSite {
        answer = { matches.toList() }
        return this
    }

    override suspend fun search(query: ReleaseQuery): ReleasePage {
        queries += query
        return ReleasePage(answer(query), hasMore(query))
    }

    override suspend fun open(
        release: ReleaseMatch,
        fileId: String?,
    ): DownloadSource {
        opened += release.title
        openedIds += release.id
        chosenFiles += fileId
        return load(release)
    }
}

internal class FakeSites : ReleaseProviders {
    private val sites = LinkedHashMap<ReleaseProviderId, EnabledReleaseProvider>()

    fun add(
        site: FakeSite,
        priority: Int = 25,
        problem: ProviderProblem? = null,
        pausedUntil: Instant? = null,
        seedingTarget: SeedingTarget? = null,
        packSeedingTarget: SeedingTarget? = null,
        needsThanks: Boolean = false,
        postsThanks: Boolean = false,
        host: String? = null,
    ): FakeSite {
        val id = ReleaseProviderId(site.id)
        sites[id] = EnabledReleaseProvider(
            id,
            site,
            ProviderRules(priority = priority, needsThanks = needsThanks, postsThanks = postsThanks),
            seedingTarget,
            packSeedingTarget,
            problem,
            pausedUntil,
            host,
        )
        return site
    }

    /** Of each search. */
    val purposes = CopyOnWriteArrayList<RequestPurpose>()

    override suspend fun findEnabled(purpose: RequestPurpose): List<EnabledReleaseProvider> {
        purposes += purpose
        return sites.values.toList()
    }

    override suspend fun find(
        id: ReleaseProviderId,
        purpose: RequestPurpose,
    ): EnabledReleaseProvider? = sites[id]

    override suspend fun hasThanked(
        id: ReleaseProviderId,
        releaseKey: String,
    ): Boolean = releaseKey in (sites.getValue(id).provider as FakeSite).openedIds
}

internal class FakeGate : AutomationGate {
    /** By default the server may start everything. */
    var obstacle: StartObstacle? = null

    /** For single movies or episodes. */
    val obstacles = mutableMapOf<MetadataId, StartObstacle>()

    override suspend fun findObstacle(
        version: WantedVersionRow,
        item: WantedItemRow?,
    ): StartObstacle? = obstacle ?: item?.let { obstacles[it.metadataId] }
}

/** Sites with a queue whose downloads only change when a test says so. */
internal class SearchFixture(
    private val db: DSLContext,
) {
    val tracking = TrackerFixture(db)
    val clock = tracking.clock
    val sites = FakeSites()
    val searchDao = ReleaseSearchDao(db)
    val gate = FakeGate()
    val requests = RequestFixture(db, tracking)
    lateinit var search: ReleaseSearch
        private set
    lateinit var starter: ReleaseStarter
        private set
    lateinit var searches: ReleaseSearches
        private set
    lateinit var next: NextRelease
        private set

    init {
        connect()
    }

    /** Only what was stored is left. */
    fun restart() {
        tracking.restart()
        connect()
    }

    private fun connect() {
        requests.connect(createWantedItems(db, tracking, requests))
        search = ReleaseSearch(sites, tracking.judges)
        starter = ReleaseStarter(
            providers = sites,
            judges = tracking.judges,
            targets = tracking.targets,
            queue = tracking.queue,
            searchDao = searchDao,
            storedDao = StoredReleaseDao(db),
            itemDao = tracking.itemDao,
            gate = gate,
            requestCheck = requests.check,
            secrets = ReversedSecrets,
        )
        searches = ReleaseSearches(
            providers = sites,
            search = search,
            judges = tracking.judges,
            targets = tracking.targets,
            queue = tracking.queue,
            starter = starter,
            requested = requests.downloads,
            wantedDao = tracking.wantedDao,
            metadataDao = tracking.metadataDao,
            scope = CoroutineScope(EmptyCoroutineContext),
            clock = clock,
        )
        next = NextRelease(
            dao = searchDao,
            states = tracking.states,
            providers = sites,
            search = search,
            judges = tracking.judges,
            queue = tracking.queue,
            gate = gate,
            requestCheck = requests.check,
            places = DownloadPlaces(AutomationStateDao(db), SettingsDao(db), clock),
            wantedDao = tracking.wantedDao,
            itemDao = tracking.itemDao,
            secrets = ReversedSecrets,
            clock = clock,
        )
    }

    /** With a client for torrents. */
    suspend fun setUp(): SearchFixture {
        tracking.addClient(DownloadClientType.QBITTORRENT)
        return this
    }

    suspend fun addMovie(imdbId: String? = null) = tracking.addMovie(title = "Quiet River", year = 2024, imdbId = imdbId)

    suspend fun addShow(
        episodes: Int = 3,
        imdbId: String? = null,
    ) = tracking.addShow(title = "Dark Harbor", episodes = episodes, imdbId = imdbId)

    fun addNames(
        id: String,
        vararg names: String,
        language: String? = "en",
        tvdbId: Int? = null,
    ) {
        val title = MetadataId(id)
        db.replaceTitleSearch(
            TitleSearchInfoRow(title, tvdbId = tvdbId, originalLanguage = language),
            names.map { TitleAliasRow(title, it, "en") },
        )
    }

    suspend fun searchAll(request: ReleaseSearchRequest): ReleaseSearchState = search.search(request).last()

    /** A search of a person, until all sites have answered. */
    suspend fun findAll(body: SearchReleasesBody): ReleaseSearchInfo {
        val id = searches.start(body, tracking.everybody).id
        eventually(10.seconds) { searches.find(id, tracking.everybody).isRunning shouldBe false }
        return searches.find(id, tracking.everybody)
    }

    /** Searches and downloads the release with this [title]. */
    suspend fun download(
        body: SearchReleasesBody,
        title: String,
    ): AcquisitionId {
        val found = findAll(body)
        val release = found.releases.find { it.title == title }.shouldNotBeNull()
        return searches.download(found.id, DownloadReleaseBody(release.id), tracking.everybody).id
    }

    /** Like the tracker does it, together with blocking the release. */
    suspend fun fail(
        id: AcquisitionId,
        reason: AcquisitionReason = AcquisitionReason.STALLED,
    ) {
        val state = tracking.row(id).state
        val blocking = ReleaseBlocking(expiresAt = null).takeIf { reason.isFaultOfRelease }
        tracking.states.move(id, state, AcquisitionState.FAILED, reason, blocking = blocking).shouldNotBeNull()
    }

    /** The download that took the place of another one. */
    suspend fun findNext(id: AcquisitionId): AcquisitionRow? =
        tracking.dao
            .findEntries(ContentAccess.All, AcquisitionState.entries.toSet())
            .map { it.acquisition }
            .find { it.previousId == id }
}
