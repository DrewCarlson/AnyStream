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
package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.models.MediaLinkId
import anystream.models.api.ActivityEventView
import anystream.models.api.ItemSummaryView
import anystream.models.api.JobView
import anystream.models.api.ScanStateView
import anystream.models.api.ScanSummaryView

/**
 * Shared, WS-driven cache for the Activity screen.
 *
 * One subscription, one HTTP hydration per list at mount, then live updates
 * land via the activity websocket and upsert into the maps below. Every
 * tab and the sidebar reads from this single source.
 *
 * No size cap on the maps. A scan drilldown seeds the cache with all of
 * its descendant tasks (potentially thousands) so the view can derive
 * stage/task breakdowns without re-fetching; an LRU-style eviction on
 * every push would erase those rows out from under the viewer. If memory
 * pressure ever becomes a real concern we'll evict on navigation away
 * from the Activity screen rather than per-event.
 */
class ActivityState {
    val scansById = mutableStateMapOf<Long, ScanSummaryView>()
    val itemsById = mutableStateMapOf<MediaLinkId, ItemSummaryView>()
    val tasksById = mutableStateMapOf<Long, JobView>()

    /** Sorted newest-first by `startedAt`. */
    val scans: List<ScanSummaryView>
        @Composable get() {
            val derived = remember { derivedStateOf { scansById.values.sortedByDescending { it.startedAt } } }
            return derived.value
        }

    /** Active scans only, non-terminal. */
    val activeScans: List<ScanSummaryView>
        @Composable get() {
            val derived = remember {
                derivedStateOf {
                    scansById.values
                        .filter { it.state == ScanStateView.Running }
                        .groupBy { it.libraryId }
                        .values
                        .map { perLib -> perLib.maxBy { it.startedAt } }
                        .sortedByDescending { it.startedAt }
                }
            }
            return derived.value
        }

    /** Sorted newest-first by `lifecycleUpdatedAt`. */
    val items: List<ItemSummaryView>
        @Composable get() {
            val derived = remember { derivedStateOf { itemsById.values.sortedByDescending { it.lifecycleUpdatedAt } } }
            return derived.value
        }

    /** Sorted newest-first by `createdAt`. */
    val tasks: List<JobView>
        @Composable get() {
            val derived = remember { derivedStateOf { tasksById.values.sortedByDescending { it.createdAt } } }
            return derived.value
        }

    fun applyEvent(event: ActivityEventView) {
        when (event) {
            is ActivityEventView.ScanProgressUpdate -> upsertScans(listOf(event.summary))

            is ActivityEventView.ScanCompleted -> upsertScans(listOf(event.summary))

            is ActivityEventView.ItemUpdated -> upsertItems(listOf(event.summary))

            is ActivityEventView.TaskUpdated -> upsertTasks(listOf(event.task))

            // The other ActivityEventView variants (Lifecycle.*, JobQueue.*)
            // are subsumed by ItemUpdated / TaskUpdated for our purposes.
            else -> Unit
        }
    }

    fun replaceScans(rows: List<ScanSummaryView>) {
        scansById.clear()
        rows.forEach { scansById[it.rootJobId] = it }
    }

    fun replaceItems(rows: List<ItemSummaryView>) {
        itemsById.clear()
        rows.forEach { itemsById[it.mediaLinkId] = it }
    }

    fun replaceTasks(rows: List<JobView>) {
        tasksById.clear()
        rows.forEach { tasksById[it.id] = it }
    }

    /**
     * Upsert without clearing, used when a drilldown loads its detail
     * payload at mount time and we want to seed the cache with rows that
     * may not have been in the initial list. Prefers the fresher version
     * so a slow HTTP hydration can't clobber a WS push that landed first.
     */
    fun upsertScans(rows: List<ScanSummaryView>) {
        rows.forEach { row ->
            val existing = scansById[row.rootJobId]
            if (existing == null || row.startedAt >= existing.startedAt) {
                scansById[row.rootJobId] = row
            }
        }
    }

    fun upsertItems(rows: List<ItemSummaryView>) {
        rows.forEach { row ->
            val existing = itemsById[row.mediaLinkId]
            if (existing == null || row.lifecycleUpdatedAt >= existing.lifecycleUpdatedAt) {
                itemsById[row.mediaLinkId] = row
            }
        }
    }

    fun upsertTasks(rows: List<JobView>) {
        rows.forEach { row ->
            val existing = tasksById[row.id]
            if (existing == null || row.updatedAt >= existing.updatedAt) {
                tasksById[row.id] = row
            }
        }
    }
}

/**
 * Build (or look up) a per-screen [ActivityState], hydrate it once via HTTP,
 * and keep it live by applying WS events
 */
@Composable
fun rememberActivityState(client: AnyStreamClient): ActivityState {
    val state = remember { ActivityState() }
    LaunchedEffect(Unit) {
        runCatching { client.activity.listScans().scans }.onSuccess { state.replaceScans(it) }
        runCatching { client.activity.listItems().items }.onSuccess { state.replaceItems(it) }
        runCatching { client.jobs.recentJobs(150) }.onSuccess { state.replaceTasks(it) }
    }
    LaunchedEffect(Unit) {
        client.activity.events.collect { event -> state.applyEvent(event) }
    }
    return state
}
