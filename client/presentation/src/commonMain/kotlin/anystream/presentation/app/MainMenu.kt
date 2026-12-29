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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.SignOut
import anystream.client.attention
import anystream.client.downloads.Downloads
import anystream.models.Permission
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.Notification
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.ScreenModel
import anystream.presentation.downloads.countSavedTitles
import anystream.presentation.downloads.signOutText
import anystream.presentation.server.KeepUpToDate
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.PlayingText
import anystream.presentation.server.ServerDownloadGroup
import anystream.presentation.server.group
import anystream.presentation.server.playing
import anystream.presentation.server.rememberServerContent
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsModel
import anystream.routing.OverviewPage
import anystream.routing.Routes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlin.time.Duration.Companion.seconds

/** A new connection starts without one, for which nothing should disappear. */
private val KEEPS_ACTIVITY = 3.seconds

private val DOWNLOADS_INTERVAL = 10.seconds

internal const val OVERVIEW_PAGE = "overview"
internal const val STATISTICS_PAGE = "statistics"

/** What the menus of the apps have besides the tabs, and how the settings take their place. */
data class MainMenuModel(
    /** The entry for a page that isn't a tab, while it is open. */
    val selected: MenuEntry? = null,
    /** Null for those who can't see anything of the server. */
    val onServerClicked: (() -> Unit)? = null,
    /** What waits for the user on the page of the server. */
    val attentionCount: Int = 0,
    /** What the server does, null while it is idle and for those who can't see it. */
    val activity: ActivitySnapshot? = null,
    val onActivityClicked: () -> Unit = {},
    /** What the server downloads, null without the permission for it. */
    val onDownloadsClicked: (() -> Unit)? = null,
    val onSwitchProfileClicked: () -> Unit = {},
    val signOut: SignOutModel = SignOutModel(),
    /** The page that the list of the settings marks, null while none is open. */
    val settingsPage: String? = null,
    /** Where [onLeaveSettings] leads to, like "Home". */
    val leaveTitle: String = "Home",
    /** Closes all pages of the settings at once. */
    val onLeaveSettings: () -> Unit = {},
    /** Whether a page is open from which back only leads to the page before, not out of the settings. */
    val isBelowPage: Boolean = false,
    /** Tells whether the window has room for the list of the settings beside its pages. */
    val onListBeside: (Boolean) -> Unit = {},
) {
    /** Whether the list of the settings is shown, as a page or instead of the menu. */
    val isInSettings: Boolean get() = settingsPage != null
}

enum class MenuEntry { DOWNLOADS }

data class SignOutModel(
    /** What is lost with it, null when nothing is. */
    val warning: String? = null,
    val isRunning: Boolean = false,
    val onSignOut: () -> Unit = {},
)

/** The list of the settings as a page, where there is no room for it beside them. What it lists is in [AppUiModel.settings]. */
data class SettingsListScreenModel(
    /** What is played, like "3 streams, 1 transcoding", or what else the page of the server has. */
    val serverText: String? = null,
    /** Like "2 downloading, 43%", null when nothing is. */
    val downloadsText: String? = null,
) : ScreenModel

/** A page of the settings. Its groups are in [AppUiModel.settings]. */
data class SettingsPageScreenModel(
    /** The id, also of one that doesn't exist or isn't known yet. */
    val page: String,
    /** The lists on it. Something new is added there, in [ThingsModel.steps]. */
    val things: Map<ThingKind, ThingsModel> = emptyMap(),
) : ScreenModel

/** The page of a single thing, in [ThingsModel.open]. */
data class SettingsThingScreenModel(
    val page: String,
    val kind: ThingKind,
    val id: String,
    val things: ThingsModel,
) : ScreenModel

/** @param openSettings leads to a page in the tab of the settings. */
@Composable
internal fun mainMenu(
    client: AnyStreamClient,
    signOut: SignOut,
    downloads: Downloads?,
    navigate: (Routes) -> Unit,
    openSettings: (Routes) -> Unit,
): MainMenuModel {
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val allowed = permissions.orEmpty()
    val hasServer = OverviewPage.allowed(allowed).isNotEmpty()
    val attention by remember { client.attention }.collectAsState(null)
    return MainMenuModel(
        onServerClicked = if (hasServer) ({ openSettings(Routes.SettingsPage(OVERVIEW_PAGE)) }) else null,
        attentionCount = attention?.count ?: 0,
        activity = if (OverviewPage.ACTIVITY.isAllowed(allowed)) currentActivity(client) else null,
        onActivityClicked = { openSettings(Routes.Overview(OverviewPage.ACTIVITY)) },
        onDownloadsClicked = if (Permission.check(Permission.ManageTorrents, allowed)) ({ navigate(Routes.Downloads) }) else null,
        onSwitchProfileClicked = { navigate(Routes.Profiles) },
        signOut = signOutModel(signOut, downloads),
    )
}

@Composable
internal fun signOutModel(
    signOut: SignOut,
    downloads: Downloads?,
): SignOutModel {
    val savedCount by remember {
        if (downloads == null) {
            flowOf(0)
        } else {
            combine(downloads.items, downloads.audio) { videos, audio ->
                countSavedTitles(videos.orEmpty(), audio.orEmpty())
            }
        }
    }.collectAsState(0)
    val isSigningOut by signOut.isRunning.collectAsState()
    return SignOutModel(signOutText(savedCount), isSigningOut, signOut::start)
}

@Composable
private fun currentActivity(client: AnyStreamClient): ActivitySnapshot? {
    val current by client.activityStatus.snapshot.collectAsState()
    var shown by remember { mutableStateOf(current) }
    LaunchedEffect(current) {
        if (current == null) delay(KEEPS_ACTIVITY)
        shown = current
    }
    return current ?: shown
}

@Composable
internal fun settingsList(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
): SettingsListScreenModel {
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val allowed = permissions.orEmpty()
    return SettingsListScreenModel(
        serverText = when {
            Permission.check(Permission.ConfigureSystem, allowed) -> {
                playing(client, lastLoaded.at("playing").rememberServerContent(client.admin::getPlaybackSessions), onOpen = {})
                    .sessions
                    ?.let(::streamsText)
            }

            OverviewPage.allowed(allowed).isNotEmpty() -> {
                "Files, storage, activity"
            }

            else -> {
                null
            }
        },
        downloadsText = if (Permission.check(Permission.ManageTorrents, allowed)) {
            serverDownloads(client, lastLoaded.at("downloads"))
        } else {
            null
        },
    )
}

@Composable
private fun serverDownloads(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
): String? {
    val content = lastLoaded.rememberServerContent { client.serverDownloads.getDownloads() }
    KeepUpToDate(client, content) { it is Notification.AcquisitionsChanged }
    val text = content.value?.downloads?.let(::downloadsText)
    // The server doesn't tell about the progress.
    LaunchedEffect(content, text != null) {
        while (text != null) {
            delay(DOWNLOADS_INTERVAL)
            content.load()
        }
    }
    return text
}

internal fun streamsText(sessions: List<PlayingSession>): String {
    if (sessions.isEmpty()) return PlayingText.NOTHING
    val transcoding = sessions.count { it.isConverted }
    return listOfNotNull(
        if (sessions.size == 1) "1 stream" else "${sessions.size} streams",
        "$transcoding transcoding".takeIf { transcoding > 0 },
    ).joinToString()
}

/** Null when nothing is downloaded. */
internal fun downloadsText(downloads: List<ClientDownloadInfo>): String? {
    val active = downloads.filter { it.group == ServerDownloadGroup.ACTIVE }.ifEmpty { return null }
    val size = active.sumOf { it.sizeBytes }
    val percent = if (size > 0) ((size - active.sumOf { it.leftBytes }) * 100 / size).coerceIn(0, 100) else null
    return listOfNotNull("${active.size} downloading", percent?.let { "$it%" }).joinToString()
}

/** What the way back out of the settings is called. */
internal fun OpenScreens.leaveTitle(findLibrary: (Routes.Library) -> String?): String {
    val tab = if (tab == Routes.Settings) tabBeforeSettings else tab
    return when (routeBeforeSettings) {
        Routes.Downloads -> "Downloads"

        Routes.Saved -> "Saved"

        Routes.History -> "History"

        Routes.Stats -> "Statistics"

        else -> when (tab) {
            Routes.Libraries -> "Library"
            Routes.Search -> "Search"
            is Routes.Library -> findLibrary(tab) ?: "Library"
            else -> "Home"
        }
    }
}
