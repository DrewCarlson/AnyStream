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

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import anystream.routing.Routes
import anystream.ui.generated.resources.*
import org.jetbrains.compose.resources.painterResource

private val TABS = listOf(
    Routes.Home to "Home",
    Routes.Search to "Search",
    Routes.Profile to "Profile",
)
private val selectedColor = Color(0xFFE21221)
private val unselectedColor = Color(0xFF9E9E9E)

@Composable
internal fun BottomNavigation(
    selectedRoute: Routes,
    onRouteChange: (Routes) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationBar(
        containerColor = Color.Transparent,
        modifier = modifier,
    ) {
        CompositionLocalProvider(
            LocalRippleConfiguration provides null,
        ) {
            TABS.forEach { (route, label) ->
                NavigationBarItem(
                    selected = selectedRoute == route,
                    label = { Text(label) },
                    icon = { TabIcon(route, isSelected = selectedRoute == route) },
                    colors = NavigationBarItemDefaults.colors(
                        indicatorColor = Color.Transparent,
                        selectedIconColor = selectedColor,
                        selectedTextColor = selectedColor,
                        unselectedIconColor = unselectedColor,
                        unselectedTextColor = unselectedColor,
                    ),
                    onClick = { onRouteChange(route) },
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
) {
    NavigationRail(
        // The keyboard covers the tabs, there isn't enough space above it on phones.
        windowInsets = WindowInsets.systemBars
            .union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
        modifier = modifier.fillMaxHeight(),
    ) {
        TABS.forEach { (route, label) ->
            NavigationRailItem(
                selected = selectedRoute == route,
                label = { Text(label) },
                icon = { TabIcon(route, isSelected = selectedRoute == route) },
                colors = NavigationRailItemDefaults.colors(
                    indicatorColor = Color.Transparent,
                    selectedIconColor = selectedColor,
                    selectedTextColor = selectedColor,
                    unselectedIconColor = unselectedColor,
                    unselectedTextColor = unselectedColor,
                ),
                onClick = { onRouteChange(route) },
            )
        }
    }
}

@Composable
private fun TabIcon(
    route: Routes,
    isSelected: Boolean,
) {
    val modifier = Modifier.size(20.dp)
    if (route == Routes.Search) {
        Icon(Icons.Default.Search, contentDescription = null, modifier = modifier)
        return
    }
    val icon = when (route) {
        Routes.Home -> if (isSelected) Res.drawable.ic_home_fill else Res.drawable.ic_home_outline
        else -> if (isSelected) Res.drawable.ic_profile_fill else Res.drawable.ic_curved_profile
    }
    Icon(painterResource(icon), contentDescription = null, modifier = modifier)
}
