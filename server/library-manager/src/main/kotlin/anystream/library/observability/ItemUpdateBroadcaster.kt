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
package anystream.library.observability

import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.workers.LifecyclePublisher
import anystream.models.MediaLinkId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Watches [LifecyclePublisher] for media-link state changes and emits an
 * [ActivityEvent.ItemUpdated] carrying the freshly-queried summary row.
 *
 * Per-item throttle: bursts of lifecycle events for the same media link
 * coalesce into a single rollup query at the end of the throttle window.
 * Subscribers receive the up-to-date summary they can splice directly into
 * their cached Items list without an additional HTTP request.
 */
@SingleIn(ServerScope::class)
@Inject
class ItemUpdateBroadcaster(
    private val lifecyclePublisher: LifecyclePublisher,
    private val jobDao: JobDao,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _events = MutableSharedFlow<ActivityEvent>(
        extraBufferCapacity = OUTGOING_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<ActivityEvent> = _events.asSharedFlow()

    private val pending: Channel<MediaLinkId> = Channel(
        capacity = INTAKE_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    init {
        scope.launch { ingest() }
        scope.launch { drain() }
    }

    private suspend fun ingest() {
        lifecyclePublisher.events.collect { event ->
            pending.trySend(event.mediaLinkId)
        }
    }

    private suspend fun drain() {
        val lastEmitMs = mutableMapOf<MediaLinkId, Long>()
        pending.consumeEach { id ->
            val now = System.currentTimeMillis()
            val last = lastEmitMs[id] ?: 0L
            val wait = (last + THROTTLE_MS) - now
            if (wait > 0) delay(wait)
            // findItemSummary is a single indexed lookup; itemDetail also
            // joined job_log for the timeline (which we discard here).
            val summary = runCatching { jobDao.findItemSummary(id) }
                .getOrNull() ?: return@consumeEach
            lastEmitMs[id] = System.currentTimeMillis()
            _events.emit(ActivityEvent.ItemUpdated(summary))
        }
    }

    companion object {
        private const val THROTTLE_MS = 250L
        private const val INTAKE_BUFFER = 256
        private const val OUTGOING_BUFFER = 64
    }
}
