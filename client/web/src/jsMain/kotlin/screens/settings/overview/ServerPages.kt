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
package anystream.screens.settings.overview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.Chips
import anystream.components.ChoiceChip
import anystream.components.ContextMenuItem
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.OverflowMenu
import anystream.components.activity.BiIcon
import anystream.components.activity.Disclosure
import anystream.components.settings.QuestionDialog
import anystream.models.Permission
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.presentation.server.HealthModel
import anystream.presentation.server.OptimizeOrder
import anystream.presentation.server.OptimizedModel
import anystream.presentation.server.ScheduleRow
import anystream.presentation.server.SchedulesModel
import anystream.presentation.server.SettingLink
import anystream.presentation.server.health
import anystream.presentation.server.optimized
import anystream.presentation.server.schedules
import anystream.presentation.statistics.toClock
import anystream.routing.OverviewPage
import anystream.screens.AllReports
import anystream.screens.PreparedVersionList
import anystream.screens.settings.library.StorageScreen
import anystream.screens.settings.navigateTo
import anystream.screens.settings.sections.ActivitySection
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.SelectRow
import anystream.screens.settings.sections.ServerLog
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.settings.sections.SettingsRow
import anystream.screens.settings.settingsAddress
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.js.Date
import kotlin.js.dateLocaleOptions
import kotlin.time.Clock
import kotlin.time.Instant

@Composable
internal fun ActivityPage() {
    val client = LocalAnyStreamClient.current
    val permissions by remember(client) { client.user.permissions }.collectAsState(client.user.userPermissions())
    ActivitySection {
        // The server refuses the tasks to everyone else.
        if (Permission.check(Permission.ConfigureSystem, permissions.orEmpty())) schedules(client)?.let { Schedules(it) }
    }
}

@Composable
internal fun Schedules(model: SchedulesModel) {
    ServerFeedbackToast(model.feedback)
    val rows = model.rows
    PageGroup(SchedulesModel.TITLE) {
        when {
            model.hasFailed -> ErrorBar(SchedulesModel.FAILED, model.onRetry)
            rows == null -> LoadingText()
        }
        Ul({ classes("list-unstyled", "mb-0") }) {
            rows.orEmpty().forEach { row -> key(row.id) { ScheduleRowView(row) } }
        }
    }
}

@Composable
private fun ScheduleRowView(row: ScheduleRow) {
    val router = Router.current
    SettingsRow(
        title = row.title,
        details = listOf(row.text(Clock.System.now()) { it.toClock() }, row.help).filter { it.isNotEmpty() },
        problem = row.problem?.let { "Last run failed: $it" },
        label = { if (row.isRunning) Span({ classes("badge", "text-bg-primary", "ms-2") }) { Text("Running") } },
    ) {
        Div({ classes("as-setting-actions") }) {
            row.onStart?.let { SettingsButton(SchedulesModel.RUN, "${SchedulesModel.RUN}: ${row.title}", onClick = it) }
            row.link?.let { link ->
                val change = ContextMenuItem.action(link.title, icon = "bi-calendar3") {
                    router.navigateTo(settingsAddress(link.page, link.id))
                }
                OverflowMenu(listOf(listOf(change)), label = "More: ${row.title}")
            }
        }
    }
}

@Composable
internal fun StoragePage() {
    OverviewPageFrame(OverviewPage.STORAGE) { StorageScreen() }
}

@Composable
internal fun ProblemsPage() {
    AllReports()
}

@Composable
internal fun OptimizedPage(model: OptimizedModel = optimized(LocalAnyStreamClient.current)) {
    ServerFeedbackToast(model.feedback)
    model.question?.let { QuestionDialog(it) }
    OverviewPageFrame(OverviewPage.OPTIMIZED, note = model.space) {
        if (model.isForbidden) return@OverviewPageFrame NoAccess()
        model.waitingFor?.let { P { Text(it) } }
        Div({ classes("as-overview-links") }) {
            model.spaceLink?.let { SettingLinkView(it) }
            model.hoursLink?.let { SettingLinkView(it) }
        }
        val versions = model.versions
        if (model.filters.isNotEmpty()) {
            Chips("Show") {
                model.filters.forEach { filter ->
                    ChoiceChip("${filter.label} (${filter.count})", filter.state == model.filter) { model.onFilterChanged(filter.state) }
                }
            }
        }
        when {
            model.hasFailed -> ErrorBar(OptimizedModel.FAILED, model.onRetry)
            versions == null -> LoadingText()
            versions.isEmpty() && model.filter == null -> EmptyState("bi-stars", OptimizedModel.EMPTY, OptimizedModel.EMPTY_TEXT)
            versions.isEmpty() -> P({ classes("as-setting-hint", "mt-3") }) { Text("None") }
        }
        if (!versions.isNullOrEmpty()) {
            PreparedVersionList(versions, !model.isBusy, onRetry = model.onTryAgain, onDelete = model.onDelete)
        }
        Div({ classes("d-flex", "flex-wrap", "gap-2") }) {
            if (model.hasMore) SettingsButton("Show more", isEnabled = !model.isLoading, onClick = model.onShowMore)
            model.deleteAll?.let { action ->
                val canRun = action.isEnabled && !model.isBusy
                SettingsButton(action.title, isEnabled = canRun, isDangerous = action.isDangerous, onClick = action.onRun)
            }
        }
        model.order?.let { Order(it, isEnabled = !model.isBusy) }
    }
}

/** Leads to the setting that decides about what is on the page. */
@Composable
internal fun SettingLinkView(link: SettingLink) {
    CardLink(settingsAddress(link.page, link.id), { classes("as-btn-ghost") }) {
        BiIcon("bi-sliders")
        Text(link.title)
    }
}

@Composable
private fun Order(
    order: OptimizeOrder,
    isEnabled: Boolean,
) {
    PageGroup(OptimizeOrder.TITLE, OptimizeOrder.HELP) {
        SelectRow("Library", null, order.libraries.map { it.id to it.name }, order.libraryId, isEnabled, order.onLibraryChanged)
        SelectRow(
            label = "Quality",
            description = OptimizeOrder.QUALITY_HELP,
            options = order.qualities.map { it to it.label },
            selected = order.quality,
            isEnabled = isEnabled,
            onSelect = order.onQualityChanged,
        )
        Div({ classes("mt-3") }) { SettingsButton(OptimizeOrder.RUN, OptimizeOrder.TITLE, isEnabled, onClick = order.onOrder) }
    }
}

@Composable
internal fun HealthPage(model: HealthModel = health(LocalAnyStreamClient.current)) {
    OverviewPageFrame(
        page = OverviewPage.HEALTH,
        note = model.checkedAt?.let { "Checked at ${it.toClock()}" },
        actions = {
            if (!model.isForbidden) {
                SettingsButton(
                    text = if (model.isChecking) HealthModel.CHECKING else HealthModel.CHECK_AGAIN,
                    isEnabled = !model.isChecking,
                    onClick = model.onCheckAgain,
                )
            }
        },
    ) {
        if (model.isForbidden) return@OverviewPageFrame NoAccess()
        val checks = model.checks
        if (model.hasFailed) {
            ErrorBar(HealthModel.FAILED, model.onCheckAgain)
        } else if (checks == null) {
            LoadingText()
        }
        if (checks != null) {
            if (model.problems.isEmpty()) {
                P({ classes("as-health-ok") }) {
                    BiIcon("bi-check-circle-fill")
                    Text(model.summary.orEmpty())
                }
            } else {
                HealthRows("Problems", model.problems)
            }
            if (model.problems.size < checks.size) Disclosure("Show all checks") { HealthRows("All checks", checks) }
        }
        PageGroup(HealthModel.SYSTEM) {
            val system = model.system
            when {
                model.hasSystemFailed -> ErrorBar(HealthModel.SYSTEM_FAILED, model.onCheckAgain)
                system == null -> LoadingText()
            }
            Ul({ classes("list-unstyled", "mb-0") }) {
                system.orEmpty().forEach { row ->
                    key(row.title) {
                        SettingsRow(row.title, listOfNotNull(row.help)) { Span({ classes("as-setting-value") }) { Text(row.value) } }
                    }
                }
            }
        }
        PageGroup(
            title = HealthModel.LOG,
            hint = "The latest messages since the server started. The log includes file names but never passwords.",
        ) { ServerLog() }
    }
}

@Composable
private fun HealthRows(
    label: String,
    checks: List<HealthCheck>,
) {
    Ul({
        classes("list-unstyled", "mb-3")
        attr("aria-label", label)
    }) {
        checks.forEach { check ->
            val badge = when (check.status) {
                HealthStatus.OK -> null
                HealthStatus.WARNING -> "text-bg-warning" to "Warning"
                HealthStatus.ERROR -> "text-bg-danger" to "Problem"
                null -> "text-bg-secondary" to "Unknown"
            }
            SettingsRow(
                title = check.name,
                details = listOf(check.message),
                label = { badge?.let { (color, text) -> Span({ classes("badge", color, "ms-2") }) { Text(text) } } },
            )
        }
    }
}

@Composable
private fun NoAccess() {
    EmptyState("bi-lock", "You don't have access to this page", "Ask a server administrator for permission.")
}
