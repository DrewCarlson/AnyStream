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

import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.TitleMatch
import anystream.commands.WorkerOutcome
import anystream.db.MetadataDao
import anystream.db.ReleaseOrderDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderOrder
import anystream.metadata.core.api.ProviderOrders
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.Namesake
import anystream.models.OrderPlace
import anystream.models.ReleaseOrderRow
import anystream.models.RemoteId
import anystream.models.RequestPurpose
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionTarget
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.SearchedProviderState
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.flow.last
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** The one that most sites follow. */
private const val SITE_ORDER_SOURCE = "tvdb"
private val ORDER_AGE = 1.days
private val RETRY_WAIT = 1.hours

/** Failed attempts are of the same outage when they aren't further apart. */
private val OUTAGE_GAP = 3.hours

/** Knows in which ways the episodes of a show can be counted. */
fun interface ShowOrders {
    /** Null when there is only one. */
    suspend fun find(showId: RemoteId): WorkerOutcome<ProviderOrders?>
}

@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<ShowOrders>(),
)
@Inject
class MetadataShowOrders(
    private val metadata: CoreMetadataService,
) : ShowOrders {
    override suspend fun find(showId: RemoteId): WorkerOutcome<ProviderOrders?> = metadata.findOrders(showId)
}

/**
 * Finds out how sites count the episodes of a show, and whether they have another one with its name. Nothing of a show starts
 * before, as its releases could be other episodes or another show.
 */
@SingleIn(ServerScope::class)
@Inject
class ShowCheck(
    private val orders: ShowOrders,
    private val search: ReleaseSearch,
    private val judges: ReleaseJudges,
    private val orderDao: ReleaseOrderDao,
    private val wantedDao: WantedTitleDao,
    private val metadataDao: MetadataDao,
    private val clock: Clock,
) {
    /** Those without an answer. Only in memory, as a new start of the server is another reason to try it. */
    private val retryAt = ConcurrentHashMap<MetadataId, Instant>()

    /** Attempts to load a new order of a show that has an older one. */
    private class FailedOrder(
        val since: Instant,
        val lastAt: Instant,
    )

    private val failedOrders = ConcurrentHashMap<MetadataId, FailedOrder>()

    /** What can be said about the order of a show. */
    private enum class KnownOrder { CURRENT, OLDER, NONE }

    /**
     * Whether everything is known that decides about releases of the show. An order from before the metadata has changed can have
     * other episodes at the same numbers, so it's only enough when there was no new one for some time.
     */
    suspend fun isDone(show: WantedTitleRow): Boolean {
        if (show.namesake == null) return false
        val order = orderDao.find(show.metadataId) ?: return false
        val metadata = metadataDao.find(show.metadataId) ?: return true
        if (!isOutdated(order, metadata)) return true
        val failed = failedOrders[show.metadataId] ?: return false
        val now = clock.now()
        return now - failed.since >= RETRY_WAIT && now >= failed.lastAt && now - failed.lastAt <= OUTAGE_GAP
    }

    /** Whether it has to be checked now, also again. Not while the last one without an answer is recent. */
    suspend fun isDue(show: WantedTitle): Boolean {
        val now = clock.now()
        val id = show.title.metadataId
        if (retryAt[id]?.let { it > now && it <= now + RETRY_WAIT } == true) return false
        val order = orderDao.find(id)
        return show.title.namesake == null || order == null || isOutdated(order, metadataDao.find(id) ?: return false)
    }

    private fun isOutdated(
        order: ReleaseOrderRow,
        show: Metadata,
    ): Boolean {
        val now = clock.now()
        // One in the future comes from a wrong clock.
        return order.loadedAt > now || (now - order.loadedAt >= ORDER_AGE && show.updatedAt > order.loadedAt)
    }

    /**
     * Of those that something is looked for, null when all of them are checked or were tried lately.
     *
     * @param only see [anystream.acquisition.automation.AutomationState.findOnlyVersions].
     */
    suspend fun findNext(only: Set<WantedVersionId>? = null): MetadataId? =
        orderDao.findUnchecked().firstOrNull { id -> wantedDao.find(id)?.let { it.hasAny(only) && isDue(it) } == true }

    /**
     * Asks for what isn't known. Takes one search of the sites at most.
     *
     * @return whether everything is known now, and nothing is outdated.
     */
    suspend fun check(showId: MetadataId): Boolean {
        val show = wantedDao.find(showId) ?: return false
        val version = show.versions.firstOrNull { it.isSearched } ?: show.versions.first()
        // It's tried again later whatever goes wrong from here on.
        retryAt[showId] = clock.now() + RETRY_WAIT
        val order = loadOrder(showId)
        if (order == KnownOrder.OLDER) addFailure(showId) else failedOrders -= showId
        val hasName = show.title.namesake != null || checkName(version)
        val isDone = order == KnownOrder.CURRENT && hasName
        if (isDone) retryAt -= showId
        return isDone
    }

    private fun addFailure(showId: MetadataId) {
        val now = clock.now()
        failedOrders.compute(showId) { _, last ->
            val isSameOutage = last != null && now >= last.lastAt && now - last.lastAt <= OUTAGE_GAP
            FailedOrder(since = if (isSameOutage) last.since else now, lastAt = now)
        }
    }

    private suspend fun loadOrder(showId: MetadataId): KnownOrder {
        val metadata = metadataDao.find(showId) ?: return KnownOrder.NONE
        val present = orderDao.find(showId)
        if (present != null && !isOutdated(present, metadata)) return KnownOrder.CURRENT
        val remoteId = metadata.remoteId?.let(RemoteId::parse)
        val order = if (remoteId == null) {
            null
        } else {
            when (val outcome = orders.find(remoteId)) {
                is WorkerOutcome.Success -> outcome.value?.findSiteOrder()

                // An older one still says more than none.
                else -> return if (present == null) KnownOrder.NONE else KnownOrder.OLDER
            }
        }
        val isSaved = orderDao.save(
            ReleaseOrderRow(
                metadataId = showId,
                orderId = order?.id,
                places = order?.findPlaces(showId).orEmpty(),
                loadedAt = clock.now(),
            ),
        )
        return if (isSaved) KnownOrder.CURRENT else KnownOrder.NONE
    }

    private fun ProviderOrders.findSiteOrder(): ProviderOrder? =
        (listOf(default) + others).find { it.kind == EpisodeOrderKind.AIRED && it.source.equals(SITE_ORDER_SOURCE, ignoreCase = true) }

    /** Also those of episodes that the server doesn't have, as their numbers say that something is different. */
    private suspend fun ProviderOrder.findPlaces(showId: MetadataId): List<OrderPlace> {
        val ids = metadataDao
            .findAllByRootIdAndType(showId, MediaType.TV_EPISODE)
            .mapNotNull { episode -> episode.remoteId?.let { it to episode.id } }
            .toMap()
        return episodes.map { OrderPlace(it.seasonNumber, it.episodeNumber, it.remoteId?.let { id -> ids[id.canonical] }) }
    }

    /** Only by its name, as a search for an episode finds nothing of a show that has other ones. */
    private suspend fun checkName(version: WantedVersionRow): Boolean {
        val target = AcquisitionTarget(version.metadataId, versionId = version.id)
        val subject = judges.load(target, ContentAccess.All, ChosenBy.SERVER).subject ?: return false
        val request = ReleaseSearchRequest(
            target = target,
            text = subject.title.title,
            chosenBy = ChosenBy.SERVER,
            purpose = RequestPurpose.PLANNED,
        )
        val result = search.search(request).last()
        if (result.providers.none { it.state == SearchedProviderState.DONE }) return false
        val hasNamesake = subject.hasNamesake(result.releases.mapNotNull { it.name })
        orderDao.saveNamesake(version.metadataId, if (hasNamesake) Namesake.FOUND else Namesake.NONE)
        return true
    }

    /**
     * Looks at what sites have found for the show later on, as another one can be made years after it.
     *
     * @return whether the show has another one with its name since now.
     */
    internal suspend fun compare(
        show: WantedTitleRow,
        subject: SearchedTitle,
        names: Collection<ReleaseName>,
    ): Boolean =
        (show.namesake == null || show.namesake == Namesake.NONE) &&
            subject.hasNamesake(names) &&
            orderDao.saveNamesake(show.metadataId, Namesake.FOUND)
}

/** Whether something is looked for in one of its versions, when that's only done for some. */
internal fun WantedTitle.hasAny(only: Set<WantedVersionId>?): Boolean = only == null || versions.any { it.id in only }

/** Whether any of the [names] is of another show that is called the same. */
internal fun SearchedTitle.hasNamesake(names: Collection<ReleaseName>): Boolean =
    names.any { name ->
        val (year, ownYear) = name.year to title.year
        when {
            // Movies can have the name of every show.
            name.episodes == null -> false

            matcher.hasCountry(name) -> true

            // Sites and metadata often differ by one.
            year == null || ownYear == null || abs(year - ownYear) < 2 -> false

            else -> matcher.match(name) == TitleMatch.OTHER_YEAR
        }
    }
