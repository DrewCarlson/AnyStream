/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.IconButton
import anystream.models.api.HistoryEntry
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.history.HistoryScreenPresenter
import anystream.presentation.history.HistoryScreenProps
import anystream.presentation.history.details
import anystream.presentation.history.groupByDay
import anystream.presentation.history.heading
import anystream.presentation.history.label
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsSubheading
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.*
import kotlin.time.Clock

/** What the user who is signed in has played. */
@Composable
fun HistorySection() {
    val client = LocalAnyStreamClient.current
    val presenter = remember(client) { HistoryScreenPresenter(client) }
    val model = presenter.model(remember { HistoryScreenProps() })
    SettingsSection(
        title = "History",
        subtitle = "What you watched for more than a minute. Administrators of this server can see it too.",
        actions = {
            if (!model.entries.isNullOrEmpty()) {
                CardLink("/settings/history/stats", { classes("as-btn-secondary") }) { Text("Statistics") }
                SettingsButton("Clear history", isDangerous = true) {
                    val question = "Remove everything from your history? What you have watched stays marked. This can't be undone."
                    if (window.confirm(question)) model.onDeleteAll()
                }
            }
        },
    ) {
        val entries = model.entries
        if (model.hasFailedToDelete) FormMessage("Your history could not be changed.", isError = true)
        if (entries != null) EntryList(model, entries)
        when {
            model.hasFailedToLoad -> {
                ErrorBar("Your history could not be loaded.", model.onRetry)
            }

            entries == null -> {
                LoadingText()
            }

            model.hasMore -> {
                SettingsButton("Load more", isEnabled = !model.isLoading, onClick = model.onLoadMore)
            }

            entries.isEmpty() -> {
                EmptyState("bi-clock-history", "Nothing here yet", "What you watch or listen to appears here.")
            }
        }
    }
}

@Composable
private fun EntryList(
    model: HistoryScreenModel,
    entries: List<HistoryEntry>,
) {
    val days = remember(entries) { entries.groupByDay(Clock.System.now()) }
    days.forEach { (day, dayEntries) ->
        key(day) {
            SettingsSubheading(day)
            Ul({ classes("list-unstyled", "mb-3") }) {
                dayEntries.forEach { entry -> key(entry.id) { EntryRow(entry, onDelete = { model.onDelete(entry) }) } }
            }
        }
    }
}

@Composable
private fun EntryRow(
    entry: HistoryEntry,
    onDelete: () -> Unit,
) {
    Li({ classes("as-setting-row") }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) {
                val id = entry.metadataId
                if (id == null) Text(entry.heading) else CardLink("/media/${id.value}", { classes("plain-link") }) { Text(entry.heading) }
            }
            Div({ classes("as-setting-hint") }) { Text(entry.details) }
        }
        IconButton("bi-x-lg", "Remove ${entry.label} from your history") { onDelete() }
    }
}
