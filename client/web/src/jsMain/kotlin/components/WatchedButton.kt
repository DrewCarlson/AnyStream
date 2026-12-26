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
import anystream.models.UserMediaState
import anystream.state.WatchWording

/**
 * Marks something right away, and asks how when both are possible because it was started.
 *
 * @param name of what is marked, null when it is clear from the page.
 */
@Composable
internal fun WatchedButton(
    state: UserMediaState?,
    name: String? = null,
    onWatchedChange: (Boolean) -> Unit,
) {
    val isWatched = state?.isWatched == true
    val icon = if (isWatched) "bi-check-circle-fill" else "bi-check-circle"
    val mark = if (name == null) "Mark" else "Mark $name"
    if (state?.canMarkWatched == true && state.canMarkUnwatched) {
        OverflowMenu(
            listOf(watchedItems(state, onWatchedChange = onWatchedChange)),
            "$mark as watched or unwatched",
            icon,
            isActive = isWatched,
        )
        return
    }
    IconButton(
        icon = icon,
        label = "$mark as ${if (isWatched) "unwatched" else "watched"}",
        isActive = isWatched,
    ) { onWatchedChange(!isWatched) }
}

/** Only what is possible, both for what was started. */
internal fun watchedItems(
    state: UserMediaState,
    wording: WatchWording = WatchWording.TITLES,
    onWatchedChange: (Boolean) -> Unit,
): List<ContextMenuItem> =
    listOfNotNull(
        ContextMenuItem
            .action(
                "Mark as ${wording.watched}",
                icon = "bi-check-circle",
            ) { onWatchedChange(true) }
            .takeIf { state.canMarkWatched },
        ContextMenuItem
            .action(
                "Mark as ${wording.unwatched}",
                icon = "bi-circle",
            ) { onWatchedChange(false) }
            .takeIf { state.canMarkUnwatched },
    )
