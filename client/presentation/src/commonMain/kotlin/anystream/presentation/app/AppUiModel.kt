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
package anystream.presentation.app

import anystream.models.UserId
import anystream.presentation.core.ScreenModel
import anystream.routing.Routes

data class AppUiModel(
    val screen: ScreenModel,
    val showBottomNavigation: Boolean,
    /** Wide windows have room for the tabs next to every screen that doesn't need the whole window. */
    val showNavigationRail: Boolean,
    /** The tab that [screen] belongs to. */
    val selectedRoute: Routes,
    /** Identifies the open screens, the last one is [screen] and going back leads to the one before. */
    val screenKeys: List<String>,
    val onNavigateToRoot: (Routes) -> Unit,
    val navigate: (Routes) -> Unit,
    val goBack: () -> Boolean,
    /** Who sees [screen]. Nothing of it stays for someone else. */
    val userId: UserId? = null,
    /** What to ask because of a link, in front of [screen]. */
    val linkPrompt: LinkPrompt? = null,
    /** How many episodes of followed shows the user hasn't seen, null when it isn't known. */
    val newEpisodesCount: Int? = null,
    /** For those who manage something on it. */
    val hasServerTab: Boolean = false,
    /** For [AppProps.savedScreens], null when there is nothing to return to. */
    val saveScreens: () -> String? = { null },
) {
    val canGoBack: Boolean
        get() = screenKeys.size > 1
}

/** A link leads to another server than the one that is used, which can also be another address of the same one. */
data class LinkPrompt(
    val server: String,
    /** Where the user is signed in, null if nowhere. */
    val currentServer: String?,
    /** Leads to the login of [server]. */
    val onSwitchServer: () -> Unit,
    /** Uses [currentServer], null without one. */
    val onOpenHere: (() -> Unit)?,
    val onDismiss: () -> Unit,
    /** How many are deleted when the user signs out. */
    val downloadCount: Int = 0,
    /** Then the user can only wait. */
    val isSigningOut: Boolean = false,
)
