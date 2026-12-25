/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import anystream.presentation.newepisodes.toBadge
import anystream.routing.Routes
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN

private class NavigationTab(
    val route: Routes,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
)

private val TABS = listOf(
    NavigationTab(Routes.Home, "Home", Icons.Outlined.Home, Icons.Rounded.Home),
    NavigationTab(Routes.Search, "Search", Icons.Outlined.Search, Icons.Rounded.Search),
    NavigationTab(Routes.Profile, "Profile", Icons.Outlined.Person, Icons.Rounded.Person),
)
private val ADMIN_TABS = TABS + NavigationTab(Routes.Server(), "Server", Icons.Outlined.Dns, Icons.Rounded.Dns)

private fun tabs(hasServer: Boolean) = if (hasServer) ADMIN_TABS else TABS

private val selectedColor = colors.primary

/** Red text of this size would be hard to read. */
private val selectedTextColor = colors.onSurface
private val unselectedColor = colors.onSurfaceVariant

@Composable
internal fun BottomNavigation(
    selectedRoute: Routes,
    onRouteChange: (Routes) -> Unit,
    modifier: Modifier = Modifier,
    newEpisodesCount: Int? = null,
    hasServer: Boolean = false,
) {
    NavigationBar(
        containerColor = Color.Transparent,
        modifier = modifier,
    ) {
        CompositionLocalProvider(
            // Only the ring of the focus is needed.
            LocalRippleConfiguration provides LocalRippleConfiguration.current.takeIf { LocalKeyFocus.current.isShown },
        ) {
            tabs(hasServer).forEach { tab ->
                val badge = badgeOf(tab.route, newEpisodesCount)
                NavigationBarItem(
                    selected = selectedRoute == tab.route,
                    modifier = Modifier.describesBadge(badge),
                    label = { Text(tab.label) },
                    icon = { TabIcon(tab, isSelected = selectedRoute == tab.route, badge) },
                    colors = NavigationBarItemDefaults.colors(
                        indicatorColor = Color.Transparent,
                        selectedIconColor = selectedColor,
                        selectedTextColor = selectedTextColor,
                        unselectedIconColor = unselectedColor,
                        unselectedTextColor = unselectedColor,
                    ),
                    onClick = { onRouteChange(tab.route) },
                )
            }
        }
    }
}

/** The tabs of wide windows, where a bar at the bottom would take too much of the height. */
@Composable
internal fun SideNavigation(
    selectedRoute: Routes,
    onRouteChange: (Routes) -> Unit,
    modifier: Modifier = Modifier,
    newEpisodesCount: Int? = null,
    hasServer: Boolean = false,
) {
    val keyFocus = LocalKeyFocus.current
    val isTelevision = keyFocus.isTelevision
    val selectedTab = remember { FocusRequester() }
    NavigationRail(
        // The keyboard covers the tabs, there isn't enough space above it on phones.
        windowInsets = WindowInsets.systemBars
            .union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
        modifier = modifier
            .fillMaxHeight()
            .padding(start = if (isTelevision) TV_MARGIN else 0.dp, top = if (isTelevision) TV_MARGIN else 0.dp)
            .focusProperties {
                onEnter = {
                    if (requestedFocusDirection.isVertical) {
                        // The tabs are next to the screen, not below or above anything on it.
                        cancelFocusChange()
                    } else if (tabs(hasServer).any { it.route == selectedRoute }) {
                        selectedTab.requestFocus()
                    }
                }
                onExit = {
                    when {
                        requestedFocusDirection.isVertical -> cancelFocusChange()

                        // Back to where the user came from.
                        requestedFocusDirection == FocusDirection.Right -> keyFocus.screen?.restore()
                    }
                }
            }.focusGroup(),
    ) {
        tabs(hasServer).forEach { tab ->
            val badge = badgeOf(tab.route, newEpisodesCount)
            NavigationRailItem(
                selected = selectedRoute == tab.route,
                modifier = (if (selectedRoute == tab.route) Modifier.focusRequester(selectedTab) else Modifier).describesBadge(badge),
                label = { Text(tab.label) },
                icon = { TabIcon(tab, isSelected = selectedRoute == tab.route, badge) },
                colors = NavigationRailItemDefaults.colors(
                    indicatorColor = Color.Transparent,
                    selectedIconColor = selectedColor,
                    selectedTextColor = selectedTextColor,
                    unselectedIconColor = unselectedColor,
                    unselectedTextColor = unselectedColor,
                ),
                onClick = { onRouteChange(tab.route) },
            )
        }
    }
}

private val FocusDirection.isVertical: Boolean get() = this == FocusDirection.Up || this == FocusDirection.Down

/** New episodes are listed in the profile. */
private fun badgeOf(
    route: Routes,
    newEpisodesCount: Int?,
): String? = newEpisodesCount.toBadge()?.takeIf { route == Routes.Profile }

/** The icon isn't read to the user, because there is a label. */
private fun Modifier.describesBadge(badge: String?): Modifier =
    if (badge == null) this else semantics { stateDescription = "New episodes: $badge" }

@Composable
private fun TabIcon(
    tab: NavigationTab,
    isSelected: Boolean,
    badge: String?,
) {
    BadgedBox(badge = { if (badge != null) Badge { Text(badge) } }) {
        Icon(if (isSelected) tab.selectedIcon else tab.icon, contentDescription = null)
    }
}
