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
package anystream.acquisition

import anystream.db.AcquisitionDao
import anystream.db.AcquisitionTransition
import anystream.db.ReleaseBlocking
import anystream.di.ServerScope
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.MetadataId
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Clock

private const val BUFFERED_CHANGES = 256

/** @property previous the state before, null for a new download. Equal to the present one when something else has changed. */
class AcquisitionChange(
    val acquisition: AcquisitionRow,
    val previous: AcquisitionState?,
)

/**
 * The only way to add downloads and to change their state, so that others hear of it. A state only changes when it's still the
 * expected one.
 */
@SingleIn(ServerScope::class)
@Inject
class AcquisitionStates(
    private val dao: AcquisitionDao,
    private val clock: Clock,
) {
    private val changeFlow = MutableSharedFlow<AcquisitionChange>(
        extraBufferCapacity = BUFFERED_CHANGES,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Everything after it was saved, but not the progress. Slow collectors miss the oldest. */
    val changes: SharedFlow<AcquisitionChange> = changeFlow.asSharedFlow()

    /**
     * Returns false when an unfinished download has the same hash.
     *
     * @param source what to send to the client, encrypted.
     */
    suspend fun add(
        acquisition: AcquisitionRow,
        items: Collection<MetadataId>,
        source: String? = null,
    ): Boolean =
        dao.insert(acquisition, items, source).also { isAdded ->
            if (isAdded) changeFlow.tryEmit(AcquisitionChange(acquisition, previous = null))
        }

    /**
     * @param removal what to do in the client, ignored for borrowed downloads.
     * @param event what is written into the history.
     * @param quality for the [event], when it's known better than from the name.
     * @param blocking to not download the release again.
     * @param items what it's for from now on, null when that stays.
     * @param change more fields to change at the same time.
     * @return null when the state isn't [from] anymore. Nothing has changed then.
     */
    suspend fun move(
        id: AcquisitionId,
        from: AcquisitionState,
        to: AcquisitionState,
        reason: AcquisitionReason? = null,
        reasonDetail: String? = null,
        removal: AcquisitionRemoval? = null,
        event: AcquisitionEventKind? = null,
        blocking: ReleaseBlocking? = null,
        userId: UserId? = null,
        items: Collection<MetadataId>? = null,
        quality: String? = null,
        change: (AcquisitionRow) -> AcquisitionRow = { it },
    ): AcquisitionRow? {
        val transition =
            AcquisitionTransition(to, clock.now(), reason, reasonDetail, removal, event, blocking, userId, items, quality, change)
        return dao.move(id, setOf(from), transition)?.also { changeFlow.tryEmit(AcquisitionChange(it, from)) }
    }

    /**
     * Nothing is left to remove from the client.
     *
     * @param keptReason why it stays there, null when it's gone.
     */
    suspend fun endRemoval(
        acquisition: AcquisitionRow,
        keptReason: AcquisitionKeptReason? = null,
    ) {
        val changed = dao.update(acquisition.id) {
            // A person can have decided meanwhile to remove it after all.
            val isDecided = keptReason != null && it.clientRemoval != acquisition.clientRemoval
            if (isDecided) it else it.copy(clientRemoval = null, keptReason = keptReason ?: it.keptReason)
        }
        changed?.let { changeFlow.tryEmit(AcquisitionChange(it, it.state)) }
    }

    /** Whether it has no sources and only stays for its site. */
    suspend fun setSuperseded(
        acquisition: AcquisitionRow,
        isSuperseded: Boolean,
    ) {
        if (acquisition.isSuperseded == isSuperseded) return
        dao.update(acquisition.id) { it.copy(isSuperseded = isSuperseded) }?.let { changeFlow.tryEmit(AcquisitionChange(it, it.state)) }
    }

    /** @param reason null when it goes on. */
    suspend fun setWaiting(
        acquisition: AcquisitionRow,
        reason: AcquisitionWaitingReason?,
    ) {
        if (acquisition.waitingReason == reason) return
        dao.setWaiting(acquisition.id, reason, clock.now())
        dao.find(acquisition.id)?.let { changeFlow.tryEmit(AcquisitionChange(it, it.state)) }
    }
}
