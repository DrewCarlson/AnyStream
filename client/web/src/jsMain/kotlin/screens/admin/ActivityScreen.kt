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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.commands.JobId
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.LifecycleState
import anystream.models.Stage
import anystream.models.api.ActivityEventView
import anystream.models.api.JobView
import anystream.models.api.ProgressSnapshotView
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.DisplayStyle
import org.jetbrains.compose.web.css.FlexDirection
import org.jetbrains.compose.web.css.display
import org.jetbrains.compose.web.css.flexDirection
import org.jetbrains.compose.web.css.gap
import org.jetbrains.compose.web.css.padding
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Table
import org.jetbrains.compose.web.dom.Tbody
import org.jetbrains.compose.web.dom.Td
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Th
import org.jetbrains.compose.web.dom.Thead
import org.jetbrains.compose.web.dom.Tr
import kotlin.time.Duration.Companion.seconds

private const val MAX_EVENTS = 50

@Composable
fun ActivityScreen() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    val events = remember { mutableStateListOf<ActivityEventView>() }
    LaunchedEffect(Unit) {
        client.activity.events.collect { event ->
            events.add(0, event)
            while (events.size > MAX_EVENTS) {
                events.removeAt(events.lastIndex)
            }
        }
    }

    var refreshTick by remember { mutableStateOf(0) }
    val running by produceState<List<JobView>>(emptyList(), refreshTick) {
        value = runCatching { client.jobs.runningJobs() }.getOrDefault(emptyList())
    }
    val snapshot by produceState<ProgressSnapshotView?>(null, refreshTick) {
        value = runCatching { client.jobs.snapshot() }.getOrNull()
    }

    LaunchedEffect(Unit) {
        while (isActive) {
            delay(5.seconds)
            refreshTick += 1
        }
    }

    var selectedJobId by remember { mutableStateOf<JobId?>(null) }

    Div({
        classes("w-100", "overflow-auto")
        style {
            padding(32.px)
        }
    }) {
        H1({
            style { property("margin", "0 0 24px 0") }
        }) { Text("Activity") }

        SectionHeading("Running jobs (${running.size})")
        RunningJobsTable(
            jobs = running,
            onCancel = { id ->
                scope.launch {
                    runCatching { client.jobs.cancel(id) }
                        .onSuccess {
                            toaster.show("Cancelled job ${id.value}", ToastLevel.Info)
                        }.onFailure {
                            toaster.show("Cancel failed: ${it.message}", ToastLevel.Error)
                        }
                    refreshTick += 1
                }
            },
            onSelect = { selectedJobId = it },
        )

        SectionHeading("Lifecycle states")
        LifecycleBreakdown(snapshot?.mediaLinkLifecycleCounts.orEmpty())

        SectionHeading("Active per stage")
        StageBreakdown(snapshot?.perStageActiveCounts.orEmpty())

        SectionHeading("Recent events (${events.size})")
        EventList(events)
    }

    selectedJobId?.let { jobId ->
        JobLogModal(jobId = jobId, onClose = { selectedJobId = null })
    }
}

@Composable
private fun SectionHeading(text: String) {
    H3({
        style { property("margin", "24px 0 12px 0") }
    }) { Text(text) }
}

@Composable
private fun RunningJobsTable(
    jobs: List<JobView>,
    onCancel: (JobId) -> Unit,
    onSelect: (JobId) -> Unit,
) {
    if (jobs.isEmpty()) {
        Div({ style { property("opacity", "0.55") } }) { Text("No running jobs.") }
        return
    }
    Table({ classes("table", "table-sm") }) {
        Thead {
            Tr {
                Th { Text("ID") }
                Th { Text("Stage") }
                Th { Text("Target") }
                Th { Text("Attempt") }
                Th { Text("State") }
                Th { Text("Actions") }
            }
        }
        Tbody {
            jobs.forEach { job ->
                Tr {
                    Td {
                        Span(attrs = {
                            style {
                                property("cursor", "pointer")
                                property("text-decoration", "underline")
                            }
                            onClick { onSelect(JobId(job.id)) }
                        }) { Text(job.id.toString()) }
                    }
                    Td { Text(job.stage.name) }
                    Td { Text("${job.targetKind}:${job.targetId}") }
                    Td { Text("${job.attemptCount}/${job.maxAttempts}") }
                    Td { Text(job.state.name) }
                    Td {
                        Button(attrs = {
                            classes("btn", "btn-sm", "btn-outline-danger")
                            onClick { onCancel(JobId(job.id)) }
                        }) { Text("Cancel") }
                    }
                }
            }
        }
    }
}

@Composable
private fun LifecycleBreakdown(counts: Map<LifecycleState, Int>) {
    if (counts.isEmpty()) {
        Div({ style { property("opacity", "0.55") } }) { Text("No lifecycle data.") }
        return
    }
    Div({
        style {
            display(DisplayStyle.Flex)
            flexDirection(FlexDirection.Column)
            gap(4.px)
        }
    }) {
        counts.entries.sortedBy { it.key.name }.forEach { (state, count) ->
            Div({
                classes("d-flex")
                style {
                    property("justify-content", "space-between")
                    property("max-width", "320px")
                }
            }) {
                Span { Text(state.name) }
                Span { Text(count.toString()) }
            }
        }
    }
}

@Composable
private fun StageBreakdown(counts: Map<Stage, Int>) {
    if (counts.isEmpty()) {
        Div({ style { property("opacity", "0.55") } }) { Text("No stages active.") }
        return
    }
    Div({
        style {
            display(DisplayStyle.Flex)
            flexDirection(FlexDirection.Column)
            gap(4.px)
        }
    }) {
        counts.entries.sortedBy { it.key.name }.forEach { (stage, count) ->
            Div({
                classes("d-flex")
                style {
                    property("justify-content", "space-between")
                    property("max-width", "320px")
                }
            }) {
                Span { Text(stage.name) }
                Span { Text(count.toString()) }
            }
        }
    }
}

@Composable
private fun EventList(events: List<ActivityEventView>) {
    if (events.isEmpty()) {
        Div({ style { property("opacity", "0.55") } }) { Text("Waiting for activity...") }
        return
    }
    Div({
        classes("border", "rounded-3")
        style {
            padding(8.px)
            display(DisplayStyle.Flex)
            flexDirection(FlexDirection.Column)
            gap(2.px)
            property("max-height", "400px")
            property("overflow-y", "auto")
        }
    }) {
        events.forEach { event ->
            Div({
                style {
                    property("font-family", "var(--bs-font-monospace)")
                    property("font-size", "12px")
                    property("padding", "2px 4px")
                }
            }) { Text(event.summary()) }
        }
    }
}

private fun ActivityEventView.summary(): String =
    when (this) {
        is ActivityEventView.Lifecycle.Discovered -> {
            "Lifecycle.Discovered link=${mediaLinkId.value}"
        }

        is ActivityEventView.Lifecycle.Identified -> {
            "Lifecycle.Identified link=${mediaLinkId.value} metadata=${metadataId.value}"
        }

        is ActivityEventView.Lifecycle.Analyzed -> {
            "Lifecycle.Analyzed link=${mediaLinkId.value}"
        }

        is ActivityEventView.Lifecycle.Enriched -> {
            "Lifecycle.Enriched link=${mediaLinkId.value}"
        }

        is ActivityEventView.Lifecycle.Refreshed -> {
            "Lifecycle.Refreshed link=${mediaLinkId.value}"
        }

        is ActivityEventView.Lifecycle.IdentifyFailed -> {
            "Lifecycle.IdentifyFailed link=${mediaLinkId.value} kind=$failureKind"
        }

        is ActivityEventView.Lifecycle.FailedAtStage -> {
            "Lifecycle.FailedAtStage link=${mediaLinkId.value} stage=${stage.name} kind=$failureKind"
        }

        is ActivityEventView.JobQueue.Enqueued -> {
            "JobQueue.Enqueued job=$jobId stage=${stage.name}"
        }

        is ActivityEventView.JobQueue.Claimed -> {
            "JobQueue.Claimed job=$jobId worker=$workerId"
        }

        is ActivityEventView.JobQueue.Completed -> {
            "JobQueue.Completed job=$jobId"
        }

        is ActivityEventView.JobQueue.Failed -> {
            "JobQueue.Failed job=$jobId error=$error"
        }

        is ActivityEventView.JobQueue.Cancelled -> {
            "JobQueue.Cancelled job=$jobId"
        }
    }
