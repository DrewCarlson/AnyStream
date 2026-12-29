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
import anystream.presentation.requests.RequestCounts
import anystream.presentation.settings.pages.SettingsModel
import anystream.routing.Routes

data class AppUiModel(
    val screen: ScreenModel,
    /** Everywhere except on pages that need the whole window. */
    val showTabs: Boolean,
    /** The tab that [screen] belongs to. */
    val selectedTab: Routes,
    /** The library that is shown, or that led to [screen]. TVs have it next to the tabs, where it can be selected as well. */
    val selectedLibrary: Routes.Library? = null,
    /** Identifies the open screens of the tab, the last one is [screen] and going back leads to the one before. */
    val screenKeys: List<String>,
    /** Those of all tabs. */
    val openScreenKeys: Set<String>,
    /** Returns to where the user left the tab, or to its first page when it is already selected. */
    val onSelectTab: (Routes) -> Unit,
    val navigate: (Routes) -> Unit,
    /** Shows another page instead of [screen]. */
    val replace: (Routes) -> Unit,
    /** Leads to Home from the first page of the other tabs. */
    val goBack: () -> Unit,
    /** False where going back leads out of the app. */
    val canGoBack: Boolean = false,
    /** Who sees [screen]. Nothing of it stays for someone else. */
    val userId: UserId? = null,
    /** What to ask because of a link, in front of [screen]. */
    val linkPrompt: LinkPrompt? = null,
    /** Not null when somebody has scanned the code of another device, but isn't signed in here. */
    val onSignInHintRead: (() -> Unit)? = null,
    /** How many episodes of followed shows the user hasn't seen, null when it isn't known. */
    val newEpisodesCount: Int? = null,
    /** What the badges of the requests show. */
    val requestCounts: RequestCounts = RequestCounts(),
    /** What is new for the user, until it was shown. */
    val message: AppMessage? = null,
    /** For [AppProps.savedScreens], null when there is nothing to return to. */
    val saveScreens: () -> String? = { null },
    /** What the menu has besides the tabs. */
    val menu: MainMenuModel = MainMenuModel(),
    /** The list and all pages, while one of the settings is open. */
    val settings: SettingsModel? = null,
    /** Where the open page of the settings has to scroll to, null when it did. */
    val settingsPlace: SettingsPlace? = null,
    /** Somebody has to choose their profile or enter their PIN first, and nothing else may be shown. */
    val isAtStart: Boolean = false,
)

/** Each request is another object, also for the same place. */
class SettingsPlace(
    /** For [SettingsModel.findPlace]. */
    val id: String,
    val onShown: () -> Unit,
)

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
