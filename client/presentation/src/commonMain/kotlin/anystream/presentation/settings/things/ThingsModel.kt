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
package anystream.presentation.settings.things

import anystream.client.findNumberStyle
import anystream.models.UserPublic
import anystream.models.api.NumberStyle
import anystream.models.api.SettingActionResult
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.ScreenModel
import anystream.presentation.rename.RenameBrowser
import anystream.presentation.settings.pages.SettingFeedback
import anystream.presentation.settings.pages.SettingFormModel

/** The id of something new in [ThingsProps.openId]. */
const val NEW_THING = "new"

/** What a user or administrator has several of. */
enum class ThingKind(
    /** In addresses. */
    val path: String,
    /** The page of the settings with the list. */
    val page: String,
    /** The screen of that page that is the list, see [anystream.models.api.SettingGroup.screen]. */
    val screen: String,
) {
    LIBRARY("library", page = "libraries", screen = "libraries"),
    USER("user", page = "users", screen = "users"),
    PROFILE("profile", page = "profiles", screen = "profiles"),
    API_KEY("api-key", page = "account", screen = "account.api-keys"),
    DEVICE("device", page = "account", screen = "account.devices"),
    BLOCKED("blocked", page = "account", screen = "account.blocked"),
    WEBHOOK("webhook", page = "integrations", screen = "webhooks"),
    PLUGIN("plugin", page = "integrations", screen = "plugins"),
    DOWNLOAD_CLIENT("client", page = "downloads", screen = "downloads.clients"),
    SEARCH_SITE("site", page = "downloads", screen = "downloads.sites"),
    QUALITY("quality", page = "downloads", screen = "downloads.quality"),
    FILE_NAMES("names", page = "downloads", screen = "downloads.names"),
    BACKUP("backup", page = "backups", screen = "backups"),
    ;

    companion object {
        fun find(path: String): ThingKind? = entries.find { it.path == path }

        fun ofScreen(screen: String): ThingKind? = entries.find { it.screen == screen }
    }
}

data class ThingsProps(
    /** True on the web: all fields of a thing are one form, and a new one has a single step. */
    val isOneForm: Boolean,
    /** The thing whose page is open, [NEW_THING] for a new one, null for the list. */
    val openId: String?,
    val onOpen: (id: String) -> Unit,
    /** After it was deleted, or when it doesn't exist. */
    val onClose: () -> Unit,
    /** Of this kind only, as several can be on a page. */
    val lastLoaded: LastLoaded,
    val numbers: NumberStyle = findNumberStyle(),
    /** Like "Europe/Berlin". The browser has to tell it, as Kotlin only knows it as "SYSTEM" there. */
    val timeZone: String = currentZone().id,
)

data class ThingsModel(
    /** Null while loading. */
    val items: List<ThingItem>?,
    /** Nothing could be loaded. When there are [items] they are the last ones. */
    val hasFailed: Boolean,
    val emptyTitle: String,
    val emptyText: String,
    /** Like "Add webhook", null when that isn't possible or not allowed. */
    val add: ThingAction?,
    /** Further ones for the menu of the list, like "Look for new plugins". */
    val actions: List<ThingAction> = emptyList(),
    /** At the end of the list, like invites that nobody can use any more. */
    val fold: ThingFold? = null,
    /** Above the list, like "Restart the server to restore the backup of December 27." */
    val banner: ThingBanner? = null,
    val open: ThingPage? = null,
    /** Something new. */
    val steps: StepsModel? = null,
    /** In place of [steps] for [ThingKind.SEARCH_SITE], as a new site has to be found first. */
    val addSite: AddSiteModel? = null,
    val feedback: SettingFeedback? = null,
    /** The user can't see these, or doesn't need them, so nothing of the group is shown. */
    val isForbidden: Boolean = false,
    /** Also when the page is back in front, as nobody tells about changes. */
    val onRetry: () -> Unit,
) : ScreenModel

data class ThingItem(
    val id: String,
    val title: String,
    val text: String?,
    val state: ThingState = ThingState.NORMAL,
    val icon: String,
    val person: UserPublic? = null,
    /** For its menu in the list. */
    val actions: List<ThingAction> = emptyList(),
    /** False when there is nothing more to see. */
    val canOpen: Boolean = true,
    /** Something else to find it by, like a folder or address. */
    val words: List<String> = emptyList(),
)

/** Items that are only shown when somebody asks for them. */
data class ThingFold(
    /** Like "Past invites". */
    val title: String,
    val items: List<ThingItem>,
)

enum class ThingState { NORMAL, OFF, WARNING, BUSY }

data class ThingPage(
    val id: String,
    val title: String,
    val text: String?,
    val icon: String,
    val person: UserPublic? = null,
    /** At the top, like why a plugin doesn't work. */
    val warning: String? = null,
    /** Rows for the apps. Empty with [ThingsProps.isOneForm]. */
    val groups: List<ThingGroup> = emptyList(),
    val advanced: List<ThingGroup> = emptyList(),
    /** The open topic, or on the web the whole form. */
    val form: SettingFormModel? = null,
    /** What has to be confirmed. */
    val question: ThingQuestion? = null,
    /** Test, Scan now, Delete ... for the web dialog and its menu. */
    val actions: List<ThingAction> = emptyList(),
    val rename: RenameBrowser? = null,
)

data class ThingGroup(
    val title: String?,
    val help: String?,
    val rows: List<ThingRow>,
)

sealed interface ThingRow {
    /** Opens a form with one topic. */
    data class Topic(
        val id: String,
        val title: String,
        /** The present value. */
        val text: String?,
        val help: String? = null,
        /** Like an address or a file name. */
        val isMono: Boolean = false,
        /** Why it can't be changed. */
        val lockedBy: String? = null,
        val onOpen: () -> Unit,
    ) : ThingRow

    /** Saves at once. */
    data class Switch(
        val id: String,
        val title: String,
        val help: String?,
        val isOn: Boolean,
        val isEnabled: Boolean = true,
        val isSaving: Boolean = false,
        /** Why it wasn't saved. */
        val error: String? = null,
        val onChange: (Boolean) -> Unit,
    ) : ThingRow

    data class Info(
        val title: String?,
        val text: String,
    ) : ThingRow

    /** Can be a secret, so it has no text for logs. */
    class Link(
        /** For the menu of the system that shares it. */
        val title: String,
        val url: String,
    ) : ThingRow

    data class Run(
        val action: ThingAction,
        val result: SettingActionResult? = null,
    ) : ThingRow

    /** Like a folder, which can only be removed. */
    data class Entry(
        val title: String,
        val icon: String,
        val remove: ThingAction?,
    ) : ThingRow
}

class ThingAction(
    val id: String,
    val title: String,
    val icon: String? = null,
    val help: String? = null,
    val isDangerous: Boolean = false,
    val isBusy: Boolean = false,
    /** False with the reason in [help]. */
    val isEnabled: Boolean = true,
    val onRun: () -> Unit,
)

class ThingQuestion(
    val title: String,
    val text: String?,
    /** Of the button, like "Delete". */
    val confirm: String,
    val isDangerous: Boolean = true,
    val isBusy: Boolean = false,
    /** What to show while it's busy, because it can take long. */
    val busyText: String? = null,
    val error: String? = null,
    val onConfirm: () -> Unit,
    val onDismiss: () -> Unit,
)

class ThingBanner(
    val text: String,
    val action: ThingAction? = null,
)
