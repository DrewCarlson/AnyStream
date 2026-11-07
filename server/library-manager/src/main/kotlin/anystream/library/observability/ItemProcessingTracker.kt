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
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobState
import anystream.library.jobs.TargetKind
import anystream.models.MetadataId
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

@SingleIn(ServerScope::class)
@Inject
class ItemProcessingTracker(
    jobQueue: JobQueue,
    jobDao: JobDao,
    bus: NotificationBus,
    scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val active = mutableSetOf<MetadataId>()
            jobQueue.events.collect { event ->
                if (event.job?.let { it.targetKind != TargetKind.METADATA } == true) return@collect
                try {
                    val row = event.job ?: jobDao.get(event.jobId) ?: return@collect
                    if (row.targetKind != TargetKind.METADATA) return@collect
                    val id = MetadataId(row.targetId)
                    val running = jobDao.listByTarget(TargetKind.METADATA.name, row.targetId).any { it.state == JobState.RUNNING }
                    if (running && active.add(id)) bus.emit(Notification.MediaProcessingStarted(id))
                    // Emit end even if this tracker started after the claim; clients may
                    // have learned about the running job from their connection snapshot.
                    if (!running) {
                        active.remove(id)
                        bus.emit(Notification.MediaProcessingEnded(id))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("Failed to update processing state for job {}", event.jobId.value, e)
                }
            }
        }
    }
}
