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
package anystream.acquisition.wanted

import anystream.db.MediaRequestDao
import anystream.db.RequestGrants
import anystream.db.StoredChoices
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.isGrantedByServer
import anystream.db.leavesDeleted
import anystream.di.ServerScope
import anystream.models.MediaRequestRow
import anystream.models.RequestState
import anystream.models.WantedFileState
import anystream.models.WantedVersionId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.slf4j.LoggerFactory
import kotlin.time.Clock

private const val BUFFERED_REQUESTS = 64

/** Keeps what somebody has deleted from coming back because of a request that nobody has said yes to since. */
@SingleIn(ServerScope::class)
@Inject
class DeletedRequests(
    private val requestDao: MediaRequestDao,
    private val deletedTitles: DeletedTitles,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val items: WantedItems,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    private val askedFlow = MutableSharedFlow<MediaRequestRow>(
        extraBufferCapacity = BUFFERED_REQUESTS,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Requests that wait for a person since the last [check]. */
    val asked: SharedFlow<MediaRequestRow> = askedFlow.asSharedFlow()

    /**
     * Has to be called right before the server downloads something by itself, in [anystream.acquisition.search.ReleaseJudges.decide]
     * and before the gate is asked. A request that has no download yet waits for a person when something of it was deleted. One that has
     * goes on without the deleted ones.
     */
    suspend fun check(versionId: WantedVersionId) {
        val requests = requestDao.findGrants(listOf(versionId))[versionId].orEmpty()
        if (requests.none { it.leavesDeleted }) return
        val showId = requests.first().metadataId ?: return
        val rows = itemDao.findByVersions(listOf(versionId))
        val seasons = wantedDao.findEpisodes(listOf(showId)).associate { it.id to it.season }
        val choices = wantedDao.findChoices(listOf(showId))[showId] ?: StoredChoices()
        val order = wantedDao.findAppliedOrders(listOf(showId))[showId]
        val missing = rows.filter { it.fileState == WantedFileState.NONE || it.fileState == WantedFileState.GONE }
        val deleted = deletedTitles.find(missing.map { it.metadataId })
        if (deleted.isEmpty()) return

        val asked = requests.filter { it.isGrantedByServer && it.state == RequestState.STARTING }.filter { request ->
            val grants = RequestGrants(listOf(request), choices, order)
            missing.any { item ->
                item.metadataId in deleted && grants.find(item.copy(fileState = WantedFileState.NONE), seasons[item.metadataId]) != null
            }
        }
        val waiting = requestDao.askAboutDeleted(asked.map { it.id!! }, clock.now())
        val left = RequestGrants(requestDao.findGrants(listOf(versionId))[versionId].orEmpty(), choices, order, deleted)
        val lost = itemDao
            .findByVersions(listOf(versionId))
            .filter { it.metadataId in deleted && it.isRequested && left.find(it, seasons[it.metadataId]) == null }
            .map { it.metadataId }
            .toSet()
        if (lost.isNotEmpty()) itemDao.updateAll(versionId) { if (it.metadataId in lost) it.copy(requestGrantedAt = null) else it }
        waiting.forEach { askedFlow.tryEmit(it) }
        if (waiting.isEmpty() && lost.isEmpty()) return
        logger.info("Something of the title {} was deleted, so it isn't downloaded for the requests {}", showId, requests.map { it.id })
        items.refresh(listOf(showId))
    }
}
