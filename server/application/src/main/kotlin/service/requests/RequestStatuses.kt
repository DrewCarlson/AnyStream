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
package anystream.service.requests

import anystream.acquisition.automation.AutomationState
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.wanted.Availability
import anystream.db.AcquisitionDao
import anystream.db.AcquisitionEntry
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.WantedEpisode
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.covers
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.StartObstacle
import anystream.models.UserId
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.MediaRequest
import anystream.models.api.TitleAcquisition
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Instant

/** How far requests are, for lists, pages and [RequestFollower]. */
@SingleIn(ServerScope::class)
@Inject
class RequestStatuses(
    private val dao: MediaRequestDao,
    private val metadataDao: MetadataDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val acquisitionDao: AcquisitionDao,
    private val queue: AcquisitionQueue,
    private val automation: AutomationState,
    private val clock: Clock,
) {
    /**
     * In the order of the [requests].
     *
     * @param access of the user who has asked for them, as it is now.
     */
    suspend fun find(
        requests: List<MediaRequestRow>,
        access: ContentAccess,
    ): List<MediaRequest> = load(requests, access).map { it.describe() }

    /** The same for requests of several users. @param access of each of them. */
    internal suspend fun load(
        requests: List<MediaRequestRow>,
        access: Map<UserId, ContentAccess>,
    ): Map<Int, RequestSituation> =
        requests
            .groupBy { access[it.userId] ?: RequestAccess.NOTHING }
            .flatMap { (of, some) -> load(some, of) }
            .associateBy { it.request.id!! }

    internal suspend fun load(
        requests: List<MediaRequestRow>,
        access: ContentAccess,
    ): List<RequestSituation> {
        if (requests.isEmpty()) return emptyList()
        val titles = findTitles(requests)
        val titleIds = titles.values.map { it.id }.distinct()
        val shows = titles.values.filter { it.mediaKind == MediaKind.TV }.map { it.id }
        val versions = wantedDao.findVersions(requests.mapNotNull { it.versionId }).associateBy { it.id }
        val facts = Facts(
            visible = if (access.isLimited) titleIds.filter { metadataDao.find(it, access) != null }.toSet() else titleIds.toSet(),
            episodes = if (shows.isEmpty()) emptyMap() else wantedDao.findEpisodes(shows).groupBy { it.showId },
            orders = if (shows.isEmpty()) emptyMap() else wantedDao.findAppliedOrders(shows),
            files = if (titleIds.isEmpty()) emptyMap() else dao.findPlayable(titleIds, access),
            now = clock.now(),
        )
        val rows = itemDao.findByVersions(versions.keys).groupBy { it.versionId }
        val items = requests.map { request ->
            val ofVersion = request.versionId
                ?.let(rows::get)
                .orEmpty()
                .associateBy { it.metadataId }
            titles[request.remoteId]?.let { facts.findItems(request, it, ofVersion) }.orEmpty()
        }
        val seconds = wantedDao.findSecondVersions(versions.keys)
        val secondRows = itemDao.findByVersions(seconds.map { it.id }).groupBy { it.versionId }
        val secondOf = seconds.groupBy { it.followsId!! }
        val downloads = findDownloads(requests, items, titles, access, secondOf)
        val arePaused = arePaused()
        return requests.mapIndexed { index, request ->
            val title = titles[request.remoteId]
            val version = request.versionId?.let(versions::get)
            // Nothing is downloaded for one with the same quality.
            val others = secondOf[version?.id].orEmpty().filter { it.qualityProfileId != version?.qualityProfileId }
            RequestSituation(
                request = request,
                access = access,
                title = title,
                canSeeTitle = title != null && title.id in facts.visible,
                version = version,
                second = others.ifEmpty { null }?.let { some ->
                    val ids = items[index].map { it.id }.toSet()
                    SecondVersion(some.flatMap { secondRows[it.id].orEmpty() }.filter { it.metadataId in ids })
                },
                items = items[index],
                downloads = downloads[index],
                arePaused = arePaused,
                now = facts.now,
            )
        }
    }

    /** By the id at the provider. A title can be on the server before anything of the request is. */
    private suspend fun findTitles(requests: List<MediaRequestRow>): Map<String, Metadata> {
        val linked = metadataDao.findAllByIds(requests.mapNotNull { it.metadataId }.distinct()).associateBy { it.id }
        return requests
            .groupBy { it.remoteId }
            .mapNotNull { (remoteId, some) ->
                val title = some.firstNotNullOfOrNull { it.metadataId?.let(linked::get) } ?: metadataDao.findByRemoteId(remoteId)
                title?.let { remoteId to it }
            }.toMap()
    }

    private class Facts(
        val visible: Set<MetadataId>,
        val episodes: Map<MetadataId, List<WantedEpisode>>,
        val orders: Map<MetadataId, String>,
        val files: Map<MetadataId, Instant>,
        val now: Instant,
    ) {
        fun findItems(
            request: MediaRequestRow,
            title: Metadata,
            rows: Map<MetadataId, WantedItemRow>,
        ): List<RequestedItem> {
            if (request.mediaKind == MediaKind.MOVIE) {
                val row = rows[title.id]
                val availableAt = if (row == null) title.firstAvailableAt else row.availableAt
                return listOf(RequestedItem(title.id, null, null, title.runtime, availableAt, files[title.id], row))
            }
            return episodes[title.id]
                .orEmpty()
                .filter { request.covers(it.season, orders[title.id]) }
                .sortedWith(compareBy({ it.season }, { it.number }))
                .map { episode ->
                    val row = rows[episode.id]
                    val availableAt = if (row == null) Availability.ofEpisode(episode.airsAt).at else row.availableAt
                    RequestedItem(episode.id, episode.season, episode.number, episode.runtime, availableAt, files[episode.id], row)
                }
        }
    }

    /** Those of its version, and of the second one that was added with it. Before there is one, those that its user can see. */
    private suspend fun findDownloads(
        requests: List<MediaRequestRow>,
        items: List<List<RequestedItem>>,
        titles: Map<String, Metadata>,
        access: ContentAccess,
        secondOf: Map<WantedVersionId, List<WantedVersionRow>>,
    ): List<List<RequestDownload>> {
        // The last download of a denied request isn't of interest anymore.
        val active = requests.filterNot { it.state.isFinal }
        val byVersion = active.mapNotNull { it.versionId }.distinct().associateWith { id ->
            (listOf(id) + secondOf[id].orEmpty().map { it.id })
                .flatMap { acquisitionDao.findByVersion(it) }
                .sortedByDescending { it.acquisition.createdAt }
        }
        val otherTitles = active.filter { it.versionId == null }.mapNotNull { titles[it.remoteId]?.id }.distinct()
        val open = if (otherTitles.isEmpty()) emptyList() else acquisitionDao.findOpenByTitles(otherTitles, access)
        val found = requests.mapIndexed { index, request ->
            val ids = items[index].map { it.id }.toSet()
            val entries = if (request.versionId == null) open else byVersion[request.versionId].orEmpty()
            if (request.state.isFinal || ids.isEmpty()) {
                emptyList()
            } else {
                entries.mapNotNull { entry -> entry.findItems(ids).ifEmpty { null }?.let { entry to it } }
            }
        }
        val rows = found.flatten().map { (entry, _) -> entry.acquisition }.distinctBy { it.id }
        val unusable = rows.filter { it.searchId != null && (it.isSuperseded || it.state == AcquisitionState.FAILED) }
        val withoutNext = if (unusable.isEmpty()) emptySet() else acquisitionDao.findWithoutNext(unusable.map { it.id })
        val loadingIds = found
            .flatten()
            .filter { (entry, _) -> !entry.acquisition.state.isFinal && entry.acquisition.state != AcquisitionState.SEEDING }
            .flatMap { it.second }
            .distinct()
        val progress = findProgress(loadingIds)
        return found.map { some ->
            some.map { (entry, ids) ->
                val row = entry.acquisition
                val live = progress[row.id]
                val size = row.sizeBytes ?: 0
                val stored = row.leftBytes?.takeIf { size > 0 }?.let { ((size - it).toFloat() / size).coerceIn(0f, 1f) }
                RequestDownload(row, ids, row.id in withoutNext, live?.progress ?: stored, live?.secondsLeft)
            }
        }
    }

    /** What isn't taken from a download doesn't come with it. */
    private fun AcquisitionEntry.findItems(ids: Set<MetadataId>): Set<MetadataId> =
        items
            .filter { it.state == AcquisitionItemState.WANTED || it.state == AcquisitionItemState.IMPORTED }
            .map { it.metadataId }
            .filter { it in ids }
            .toSet()

    /** With what the clients said the last time. */
    private suspend fun findProgress(itemIds: List<MetadataId>): Map<AcquisitionId, TitleAcquisition> {
        if (itemIds.isEmpty()) return emptyMap()
        val downloads = queue.findForTitles(itemIds, ContentAccess.All, canManage = true).values
        return downloads.mapNotNull { download -> download.acquisitionId?.let { it to download } }.toMap()
    }

    private suspend fun arePaused(): Boolean {
        val state = automation.find()
        val isStopped = state.pausedAt != null || state.stoppedAt != null
        return isStopped || automation.findGeneralObstacle() == StartObstacle.CLOCK_WRONG
    }
}
