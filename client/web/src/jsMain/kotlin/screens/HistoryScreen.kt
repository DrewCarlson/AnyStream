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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.ToastLevel
import anystream.components.settings.QuestionFrame
import anystream.models.api.HistoryEntry
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.history.HistoryScreenPresenter
import anystream.presentation.history.HistoryScreenProps
import anystream.presentation.history.details
import anystream.presentation.history.groupByDay
import anystream.presentation.history.heading
import anystream.presentation.history.label
import anystream.screens.settings.HISTORY_ADDRESS
import anystream.screens.settings.OWN_STATISTICS_ADDRESS
import anystream.screens.settings.overview.BackLink
import anystream.screens.settings.sections.FormMessage
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.statistics.StatisticsPage
import org.jetbrains.compose.web.dom.*
import kotlin.time.Clock

private const val TITLE = "History"
private const val CLEAR = "Clear history"
private const val CLEAR_LISTENS = "Clear listening history"

/** What the user who is signed in has played. */
@Composable
fun HistoryScreen() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val presenter = remember(client) { HistoryScreenPresenter(client) }
    val model = presenter.model(remember { HistoryScreenProps() })
    var asked by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(
        model.areListensCleared,
    ) { if (model.areListensCleared) toaster.show("Your listening history is cleared.", ToastLevel.Info) }
    val entries = model.entries
    ListPage(
        title = TITLE,
        actions = {
            CardLink(OWN_STATISTICS_ADDRESS, { classes("as-btn-secondary") }) { Text("Statistics") }
            OverflowMenu(
                listOf(
                    listOfNotNull(
                        ContextMenuItem
                            .action(CLEAR, icon = "bi-trash", danger = true) { asked = CLEAR }
                            .takeIf { !entries.isNullOrEmpty() },
                        ContextMenuItem
                            .action(CLEAR_LISTENS, icon = "bi-music-note-beamed", danger = true) { asked = CLEAR_LISTENS }
                            .takeIf { model.onClearListens != null },
                    ),
                ),
            )
        },
    ) {
        P({ classes("as-setting-hint") }) {
            Text("Everything you've watched for more than a minute. Server administrators can see it too.")
        }
        if (model.hasFailedToDelete) FormMessage("Couldn't update your history. Try again.", isError = true)
        if (entries != null) EntryList(model, entries)
        when {
            model.hasFailedToLoad -> {
                ErrorBar("Couldn't load your history.", model.onRetry)
            }

            entries == null -> {
                Loading { ListRowsSkeleton(hasPicture = false) }
            }

            model.hasMore -> {
                SettingsButton("Load more", isEnabled = !model.isLoading, onClick = model.onLoadMore)
            }

            entries.isEmpty() -> {
                EmptyState("bi-clock-history", "No history yet", "What you watch or listen to appears here.")
            }
        }
    }
    asked?.let { question ->
        val isEverything = question == CLEAR
        QuestionFrame(
            title = if (isEverything) "Clear your entire history?" else "Clear your listening history?",
            text = if (isEverything) {
                "Titles stay marked as watched. This can't be undone."
            } else {
                "This also resets your recently and most played music. This can't be undone."
            },
            confirm = "Clear",
            onConfirm = {
                asked = null
                if (isEverything) model.onDeleteAll() else model.onClearListens?.invoke()
            },
            onDismiss = { asked = null },
        )
    }
}

/** The statistics of the user who is signed in. */
@Composable
fun OwnStatisticsScreen() {
    // They are laid out like those of the server, which are a page of the settings.
    Div({ classes("as-settings-page") }) {
        Div({ classes("as-settings-body") }) {
            Div({ classes("as-settings-content") }) {
                BackLink(HISTORY_ADDRESS, TITLE)
                StatisticsPage(isServer = false)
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
            H2({ classes("as-settings-subheading") }) { Text(day) }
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
