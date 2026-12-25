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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.models.CollectionType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.BulkAction
import anystream.models.api.CollectionBody
import anystream.presentation.collection.sizeLabel
import anystream.screens.ListName
import anystream.screens.ListPicker
import anystream.screens.PLAYLIST_ICON
import anystream.screens.detail
import anystream.state.BulkChanges
import anystream.state.Selection
import anystream.state.WatchStates
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

/**
 * What can be done with the selected titles, nothing without a selection.
 *
 * @param loaded the titles of the list that are known, of [total].
 */
@Composable
internal fun SelectionBar(
    selection: Selection,
    loaded: List<MetadataId>,
    total: Int,
    states: WatchStates,
) {
    if (!selection.isActive) return
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    // Leaving the screen must not cancel a change.
    val changes = remember(client, toaster) { BulkChanges(MainScope(), client.bulk::change, toaster) }
    val permissions by client.user.permissions.collectAsState(client.user.userPermissions())
    var picker by remember { mutableStateOf<BulkAction?>(null) }
    EscapeEffect(selection)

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

    val titleItems = listOf(
        ContextMenuItem.action("Mark as unwatched", icon = "bi-circle") { setWatched(false) },
        ContextMenuItem.action("Remove from watchlist", icon = "bi-bookmark-x") {
            change(
                BulkAction.REMOVE_FROM_WATCHLIST,
                { "Removed $it from your watchlist" },
                { "Couldn't remove $it from your watchlist" },
            )
        },
    )
    val libraryItems = listOf(
        ContextMenuItem.action("Add to collection", icon = COLLECTION_ICON) { picker = BulkAction.ADD_TO_COLLECTION },
        ContextMenuItem.action("Refresh metadata", icon = "bi-arrow-clockwise") {
            change(BulkAction.REFRESH_METADATA, { "Refreshing metadata for $it" }, { "Couldn't refresh metadata for $it" })
        },
    ).takeIf { Permission.check(Permission.ManageCollection, permissions.orEmpty()) }.orEmpty()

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
            IconButton("bi-check-circle", "Mark as watched") { setWatched(true) }
            IconButton("bi-bookmark", "Add to watchlist") {
                change(BulkAction.ADD_TO_WATCHLIST, { "Added $it to your watchlist" }, { "Couldn't add $it to your watchlist" })
            }
            IconButton(PLAYLIST_ICON, "Add to playlist") { picker = BulkAction.ADD_TO_PLAYLIST }
            OverflowMenu(listOf(titleItems, libraryItems))
        }
    }
    when (picker) {
        BulkAction.ADD_TO_PLAYLIST -> TargetPicker(
            title = "Add to playlist",
            newLabel = "New playlist",
            failure = "Couldn't load your playlists.",
            load = { client.playlists.list().filter { it.canEdit } },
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
            load = { client.collections.list(type = CollectionType.CUSTOM) },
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
    load: suspend () -> List<T>,
    nameOf: (T) -> String,
    detailOf: (T) -> String,
    onSelect: (T) -> Unit,
    onCreate: (name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val lists by produceState<Result<List<T>>?>(null) {
        value = try {
            Result.success(load())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }
    ListPicker(
        title = title,
        newLabel = newLabel,
        lists = lists?.getOrNull(),
        failure = failure.takeIf { lists?.isFailure == true },
        onSelect = {
            onDismiss()
            onSelect(it)
        },
        onCreate = onCreate,
        onDismiss = onDismiss,
    ) { ListName(nameOf(it), detailOf(it)) }
}

/** Escape ends the selection, unless it closes something in front of it. */
@Composable
private fun EscapeEffect(selection: Selection) {
    DisposableEffect(selection) {
        val onKeyDown = { event: Event ->
            if ((event as? KeyboardEvent)?.key == "Escape" && document.querySelector("[role=menu], dialog[open]") == null) {
                selection.clear()
            }
        }
        document.addEventListener("keydown", onKeyDown)
        onDispose { document.removeEventListener("keydown", onKeyDown) }
    }
}
