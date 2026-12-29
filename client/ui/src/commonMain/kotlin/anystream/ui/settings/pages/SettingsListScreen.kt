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
package anystream.ui.settings.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.UserPublic
import anystream.presentation.app.MainMenuModel
import anystream.presentation.app.SettingsListScreenModel
import anystream.presentation.server.menuText
import anystream.presentation.settings.pages.SettingsModel
import anystream.routing.Routes
import anystream.ui.components.Avatar
import anystream.ui.components.ScreenHeader
import anystream.ui.forms.FormButton
import anystream.ui.server.ActivityMenuRow
import anystream.ui.settings.ICON_LINE
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.SettingsGroup
import anystream.ui.theme.Space
import anystream.ui.util.bottomInset
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.rememberClockTime
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsVertically

/**
 * All pages of the settings as a page of its own, on phones. Above them is what the menu has on larger screens: who uses the app, and
 * what the server does.
 *
 * @param onOpen for a page, a result of the search or a thing.
 * @param waitingRequests how many requests somebody has to look at.
 */
@Composable
internal fun SettingsListScreen(
    settings: SettingsModel,
    model: SettingsListScreenModel,
    menu: MainMenuModel,
    user: UserPublic?,
    onOpen: (Routes) -> Unit,
    modifier: Modifier = Modifier,
    waitingRequests: Int = 0,
) {
    Column(
        modifier
            .fillMaxSize()
            .scrollsVertically()
            .listWidth()
            .bottomInset()
            .padding(bottom = Space.l),
    ) {
        ScreenHeader("Settings", onBackClick = null, margin = Space.m)
        PersonRow(user, menu.onSwitchProfileClicked, Modifier.padding(horizontal = Space.m, vertical = Space.xs))
        SettingsSearch(settings, Modifier.padding(horizontal = Space.m, vertical = Space.xs))
        val results = settings.search.results
        if (results == null) {
            ServerCard(model, menu, waitingRequests)
            Pages(settings, onOpen)
            SignOutGroup(menu)
        } else {
            Column(Modifier.padding(horizontal = Space.xxs)) { SearchResults(settings.search, results, onOpen) }
        }
    }
}

/** Who uses the app, and the way to everyone else on this device. */
@Composable
internal fun PersonRow(
    user: UserPublic?,
    onSwitch: () -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = true,
    avatarSize: Dp = 48.dp,
    style: TextStyle = MaterialTheme.typography.titleLarge,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(user, size = avatarSize)
        Text(
            text = user?.displayName.orEmpty(),
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        FormButton("Switch", onSwitch, Modifier.keepsFocus(isFirst = isFirst))
    }
}

/** What the server does now, for those who can see it. */
@Composable
private fun ServerCard(
    model: SettingsListScreenModel,
    menu: MainMenuModel,
    waitingRequests: Int,
) {
    val onServerClicked = menu.onServerClicked
    val onDownloadsClicked = menu.onDownloadsClicked
    val formatTime = rememberClockTime()
    // The badge of the server already tells what needs attention.
    val activity = menu.activity?.menuText(hasNewProblems = false, formatTime)
    if (onServerClicked == null && onDownloadsClicked == null && activity == null) return
    SettingsGroup(title = null, lineStart = ICON_LINE) {
        if (onServerClicked != null) {
            OpenRow(
                title = "Server",
                onClick = onServerClicked,
                icon = Icons.Rounded.Dns,
                detail = model.serverText,
                modifier = Modifier.semantics {
                    if (menu.attentionCount > 0) stateDescription = "Needs attention: ${menu.attentionCount}"
                },
            ) {
                CountBadge(menu.attentionCount)
                Chevron()
            }
        }
        if (activity != null) {
            ActivityMenuRow(activity, menu.onActivityClicked)
        }
        if (onDownloadsClicked != null) {
            OpenRow(
                title = "Downloads",
                onClick = onDownloadsClicked,
                icon = Icons.Rounded.CloudDownload,
                detail = model.downloadsText,
                modifier = Modifier.semantics {
                    if (waitingRequests > 0) stateDescription = "Requests: $waitingRequests"
                },
            ) {
                CountBadge(waitingRequests)
                Chevron()
            }
        }
    }
}

@Composable
private fun Pages(
    settings: SettingsModel,
    onOpen: (Routes) -> Unit,
) {
    ListProblem(settings, Modifier.padding(top = Space.xs))
    settings.sections.forEach { section ->
        val hasTitle = section.title != null
        if (hasTitle) SectionTitle(section, Modifier.padding(horizontal = Space.m).padding(top = Space.xs))
        SettingsGroup(title = null, topSpace = if (hasTitle) 0.dp else Space.m, lineStart = ICON_LINE) {
            section.pages.forEach { page ->
                OpenRow(
                    title = page.title,
                    onClick = { onOpen(Routes.SettingsPage(page.id)) },
                    icon = pageIcon(page.icon),
                    detail = page.help,
                    modifier = Modifier.semantics {
                        if (page.requests > 0) stateDescription = "Requests: ${page.requests}"
                    },
                ) {
                    CountBadge(page.requests)
                    Chevron()
                }
            }
            if (section.id == SERVER_SECTION && settings.isLoadingPages) LoadingRows(LOADING_PAGES)
        }
    }
}

@Composable
private fun SignOutGroup(menu: MainMenuModel) {
    val signOut = menu.signOut
    var isAsking by rememberSaveable { mutableStateOf(false) }
    SettingsGroup(title = null) {
        OpenRow(
            title = signOut.label,
            onClick = { if (!signOut.isRunning) isAsking = true },
            icon = Icons.AutoMirrored.Rounded.Logout,
            end = null,
        )
    }
    if (isAsking) SignOutQuestion(signOut, onDismiss = { isAsking = false })
}
