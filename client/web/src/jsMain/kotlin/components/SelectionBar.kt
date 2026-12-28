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
package anystream.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.api.CachedRequest
import anystream.components.media.count
import anystream.models.CollectionType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.BulkAction
import anystream.models.api.CollectionBody
import anystream.models.api.UpdateMonitoringBody
import anystream.presentation.collection.sizeLabel
import anystream.presentation.releases.EpisodeSelection
import anystream.presentation.releases.ShowMonitoringProps
import anystream.presentation.server.acquisitionExplanation
import anystream.screens.ListName
import anystream.screens.ListPicker
import anystream.screens.MonitorDialog
import anystream.screens.PLAYLIST_ICON
import anystream.screens.ShowMonitoringDialog
import anystream.screens.detail
import anystream.state.BulkChanges
import anystream.state.Selection
import anystream.state.WatchStates
import anystream.state.WatchWording
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * What can be done with the selected titles, nothing without a selection.
 *
 * @param loaded the titles of the list that are known, of [total].
 * @param hasMovies whether all of them are movies, which the server can look for.
 * @param hasShows the same for shows.
 */
@Composable
internal fun SelectionBar(
    selection: Selection,
    loaded: List<MetadataId>,
    total: Int,
    states: WatchStates,
    hasMovies: Boolean = false,
    hasShows: Boolean = false,
) {
    if (!selection.isActive) return
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    // Leaving the screen must not cancel a change.
    val changes = remember(client, toaster) { BulkChanges(MainScope(), client.bulk::change, toaster) }
    val permissions by client.user.permissions.collectAsState(client.user.userPermissions())
    var picker by remember { mutableStateOf<BulkAction?>(null) }
    var isMonitoring by remember { mutableStateOf(false) }
    EscapeEffect(inFront = ".as-music-panel") { selection.clear() }

    fun setWatched(isWatched: Boolean) {
        changes.setWatched(selection.ids, isWatched, states)
        selection.clear()
    }

    fun change(
        action: BulkAction,
        done: (String) -> String,
        failure: (String) -> String,
        findTarget: suspend () -> String? = { null },
    ) {
        changes.change(action, selection.ids, done, failure, findTarget)
        selection.clear()
    }

    fun addTo(
        action: BulkAction,
        name: String,
        findTarget: suspend () -> String,
    ) = change(action, { "Added $it to $name" }, { "Couldn't add $it to $name" }, findTarget)

    // Books can't be in lists of titles to watch.
    val hasLists = states.wording == WatchWording.TITLES
    val titleItems = listOfNotNull(
        ContextMenuItem.action("Mark as ${states.wording.unwatched}", icon = "bi-circle") { setWatched(false) },
        ContextMenuItem
            .action("Remove from watchlist", icon = "bi-bookmark-x") {
                change(
                    BulkAction.REMOVE_FROM_WATCHLIST,
                    { "Removed $it from your watchlist" },
                    { "Couldn't remove $it from your watchlist" },
                )
            }.takeIf { hasLists },
    )
    val libraryItems = listOfNotNull(
        ContextMenuItem.action("Add to collection", icon = COLLECTION_ICON) { picker = BulkAction.ADD_TO_COLLECTION }.takeIf { hasLists },
        ContextMenuItem.action("Refresh metadata", icon = "bi-arrow-clockwise") {
            change(BulkAction.REFRESH_METADATA, { "Refreshing metadata for $it" }, { "Couldn't refresh metadata for $it" })
        },
    ).takeIf { Permission.check(Permission.ManageCollection, permissions.orEmpty()) }.orEmpty()

    fun countTitles(count: Int) = count(count, if (hasShows) "show" else "movie")

    fun stopMonitoring() {
        val ids = selection.ids.toList()
        selection.clear()
        MainScope().launch {
            try {
                client.acquisitions.updateMonitoring(UpdateMonitoringBody(ids, isMonitored = false))
                toaster.show("Stopped monitoring ${countTitles(ids.size)}", ToastLevel.Success)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toaster.show("Couldn't stop monitoring ${countTitles(ids.size)}", ToastLevel.Error, e.acquisitionExplanation())
            }
        }
    }
    val monitoringItems = listOf(
        ContextMenuItem.action("Monitor", icon = "bi-eye") { isMonitoring = true },
        ContextMenuItem.action("Stop monitoring", icon = "bi-eye-slash") { stopMonitoring() },
    ).takeIf { (hasMovies || hasShows) && Permission.check(Permission.ManageTorrents, permissions.orEmpty()) }.orEmpty()

    Div({
        classes("as-selection-bar")
        attr("role", "toolbar")
        attr("aria-label", "Selected titles")
    }) {
        IconButton("bi-x-lg", "End selection") { selection.clear() }
        Span({
            classes("as-selection-count")
            attr("role", "status")
        }) { Text("${selection.ids.size} selected") }
        if (!selection.ids.containsAll(loaded)) {
            Button({
                classes("as-btn-ghost")
                attr("type", "button")
                onClick { selection.selectAll(loaded) }
            }) { Text(if (loaded.size < total) "Select the ${loaded.size} loaded" else "Select all") }
        }
        Div({ classes("as-selection-actions") }) {
            IconButton("bi-check-circle", "Mark as ${states.wording.watched}") { setWatched(true) }
            if (hasLists) {
                IconButton("bi-bookmark", "Add to watchlist") {
                    change(BulkAction.ADD_TO_WATCHLIST, { "Added $it to your watchlist" }, { "Couldn't add $it to your watchlist" })
                }
                IconButton(PLAYLIST_ICON, "Add to playlist") { picker = BulkAction.ADD_TO_PLAYLIST }
            }
            OverflowMenu(listOf(titleItems, monitoringItems, libraryItems))
        }
    }
    if (isMonitoring) {
        val ids = remember { selection.ids.toList() }

        fun finish(isMonitored: Boolean = true) {
            isMonitoring = false
            selection.clear()
            toaster.show("${if (isMonitored) "Monitoring" else "Stopped monitoring"} ${countTitles(ids.size)}", ToastLevel.Success)
        }
        if (hasShows) {
            // Their own seasons can only be chosen on the page of each show.
            ShowMonitoringDialog(
                title = countTitles(ids.size),
                props = ShowMonitoringProps(
                    showId = ids.first(),
                    wanted = null,
                    seasons = emptyList(),
                    otherShows = ids.drop(1),
                    onSaved = { finish(isMonitored = it != EpisodeSelection.NONE) },
                ),
                onClose = { isMonitoring = false },
            )
        } else {
            MonitorDialog(ids, onDone = { finish() }, onClose = { isMonitoring = false })
        }
    }
    when (picker) {
        BulkAction.ADD_TO_PLAYLIST -> TargetPicker(
            title = "Add to playlist",
            newLabel = "New playlist",
            failure = "Couldn't load your playlists.",
            request = client.playlists.all,
            isOffered = { it.canEdit },
            nameOf = { it.name },
            detailOf = { it.detail },
            onSelect = { addTo(BulkAction.ADD_TO_PLAYLIST, it.name) { it.id.value } },
            onCreate = { name ->
                addTo(BulkAction.ADD_TO_PLAYLIST, name) {
                    client.playlists
                        .create(name)
                        .id.value
                }
            },
            onDismiss = { picker = null },
        )

        BulkAction.ADD_TO_COLLECTION -> TargetPicker(
            title = "Add to collection",
            newLabel = "New collection",
            failure = "Couldn't load your collections.",
            request = client.collections.list(type = CollectionType.CUSTOM),
            nameOf = { it.name },
            detailOf = { it.sizeLabel },
            onSelect = { addTo(BulkAction.ADD_TO_COLLECTION, it.name) { it.id.value } },
            onCreate = { name ->
                addTo(BulkAction.ADD_TO_COLLECTION, name) {
                    client.collections
                        .create(CollectionBody(name))
                        .id.value
                }
            },
            onDismiss = { picker = null },
        )

        else -> Unit
    }
}

@Composable
private fun <T> TargetPicker(
    title: String,
    newLabel: String,
    failure: String,
    request: CachedRequest<List<T>>,
    nameOf: (T) -> String,
    detailOf: (T) -> String,
    onSelect: (T) -> Unit,
    onCreate: (name: String) -> Unit,
    onDismiss: () -> Unit,
    isOffered: (T) -> Boolean = { true },
) {
    val lists by produceState(request.value?.let { Result.success(it) }) {
        value = try {
            Result.success(request.get())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            value?.takeIf { it.isSuccess } ?: Result.failure(e)
        }
    }
    ListPicker(
        title = title,
        newLabel = newLabel,
        lists = lists?.getOrNull()?.filter(isOffered),
        failure = failure.takeIf { lists?.isFailure == true },
        onSelect = {
            onDismiss()
            onSelect(it)
        },
        onCreate = onCreate,
        onDismiss = onDismiss,
    ) { ListName(nameOf(it), detailOf(it)) }
}
