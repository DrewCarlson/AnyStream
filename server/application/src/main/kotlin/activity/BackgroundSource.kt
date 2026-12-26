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
package anystream.activity

import anystream.di.ServerScope
import anystream.jobs.BackgroundState
import anystream.jobs.BackgroundWork
import anystream.jobs.DownloadConversions
import anystream.jobs.LoudnessScheduler
import anystream.jobs.MarkerScheduler
import anystream.jobs.PreparedVersionScheduler
import anystream.jobs.PreviewScheduler
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlin.time.Instant

private const val MAX_CURRENT = 4

/** Tells about the files that are prepared in the background. */
@SingleIn(ServerScope::class)
@Inject
class BackgroundSource(
    private val previews: PreviewScheduler,
    markers: MarkerScheduler,
    loudness: LoudnessScheduler,
    preparedVersions: PreparedVersionScheduler,
    private val downloads: DownloadConversions,
    work: BackgroundWork,
    pause: BackgroundPause,
) : ActivitySource {
    private val states: Flow<List<Pair<ActivityKind, BackgroundState>>> =
        combine(listOf(previews.state, markers.state, loudness.state, preparedVersions.state, downloads.state)) { states ->
            val (ofPreviews, ofMarkers, ofLoudness, ofVersions, ofDownloads) = states
            listOf(
                ActivityKind.PREVIEWS to ofPreviews,
                ActivityKind.MARKERS to ofMarkers,
                ActivityKind.LOUDNESS to ofLoudness,
                ActivityKind.OPTIMIZE to mergeStates(ofVersions, ofDownloads),
            )
        }

    override val tasks: Flow<List<ActivityTask>> =
        combine(states, work.isWaitingForProcessor, pause.state) { states, isWaitingForProcessor, pauseState ->
            states.mapNotNull { (kind, state) ->
                // The queues don't know when their workers wait for it.
                val isTranscoding = isWaitingForProcessor && kind != ActivityKind.OPTIMIZE && state.current.isEmpty()
                val waiting = state.waiting ?: if (isTranscoding) ActivityWaitingReason.TRANSCODING else null
                val until = if (waiting == ActivityWaitingReason.PAUSED) pauseState.until else state.waitingUntil
                createTask(kind, state, waiting, until)
            }
        }.distinctUntilChanged()

    val totals: Flow<List<WorkTotals>> =
        states
            .map { states -> states.map { (kind, state) -> WorkTotals(kind, state.succeeded, state.failed) } }
            .distinctUntilChanged()

    /** Only what waits for space can be tried right away, everything else goes on by itself. */
    override suspend fun retry(taskId: String): Boolean {
        val task = tasks.first().find { it.id == taskId && it.canRetry } ?: return false
        if (task.kind == ActivityKind.PREVIEWS) previews.wakeUp() else downloads.wakeUp()
        return true
    }
}

/** Null when there is nothing to do. */
private fun createTask(
    kind: ActivityKind,
    state: BackgroundState,
    waiting: ActivityWaitingReason?,
    waitingUntil: Instant?,
): ActivityTask? {
    val startedAt = state.startedAt ?: return null
    return ActivityTask(
        id = kind.name.lowercase(),
        kind = kind,
        state = if (waiting == null) ActivityState.RUNNING else ActivityState.WAITING,
        done = state.done,
        total = state.total,
        current = state.current.take(MAX_CURRENT),
        waiting = waiting,
        waitingUntil = waitingUntil,
        canRetry = waiting == ActivityWaitingReason.DISK_FULL,
        startedAt = startedAt,
    )
}

/** Optimized versions and conversions for downloads are one task, which only waits when both of them do. */
internal fun mergeStates(
    versions: BackgroundState,
    downloads: BackgroundState,
): BackgroundState {
    val busy = listOf(versions, downloads).filter { it.startedAt != null }
    val waiting = busy.takeIf { states -> states.all { it.waiting != null } }?.firstOrNull()
    val totals = busy.map { it.total }
    return BackgroundState(
        done = busy.sumOf { it.done },
        total = if (totals.isEmpty() || null in totals) null else totals.sumOf { it ?: 0 },
        current = busy.flatMap { it.current },
        waiting = waiting?.waiting,
        waitingUntil = waiting?.waitingUntil,
        startedAt = busy.mapNotNull { it.startedAt }.minOrNull(),
        succeeded = versions.succeeded + downloads.succeeded,
        failed = versions.failed + downloads.failed,
    )
}
