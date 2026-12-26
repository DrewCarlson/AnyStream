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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import anystream.models.Library
import anystream.models.UserPublic
import anystream.presentation.newepisodes.toBadge
import anystream.routing.Routes
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.focusShape
import anystream.ui.util.prefersReducedMotion

private class NavigationTab(
    val route: Routes,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
)

private val HOME = NavigationTab(Routes.Home, "Home", Icons.Outlined.Home, Icons.Rounded.Home)
private val LIBRARY = NavigationTab(Routes.Libraries, "Library", Icons.Outlined.VideoLibrary, Icons.Rounded.VideoLibrary)
private val SEARCH = NavigationTab(Routes.Search, "Search", Icons.Outlined.Search, Icons.Rounded.Search)
private val PROFILE = NavigationTab(Routes.Profile, "Profile", Icons.Outlined.Person, Icons.Rounded.Person)

private val TABS = listOf(HOME, LIBRARY, SEARCH, PROFILE)

private val selectedColor = colors.primary

/** Red text of this size would be hard to read. */
private val selectedTextColor = colors.onSurface
private val unselectedColor = colors.onSurfaceVariant

private val BAR_HEIGHT = 60.dp
private val ICON_SIZE = 24.dp

/** The labels are only a hint, so they take less of the screen than the content does. */
private const val MAX_LABEL_SCALE = 1.3f

private val SIDE_TAB_SIZE = 48.dp
private val OPEN_SIDE_TAB_WIDTH = 208.dp
private val MAX_SIDE_LABEL_WIDTH = OPEN_SIDE_TAB_WIDTH - SIDE_TAB_SIZE - Space.m

/** How far the shade reaches over the screen while the labels are shown. */
private val SHADE_WIDTH = 480.dp

/** What [SideNavigation] covers of the screen while it is closed, without the insets of the system. */
internal fun sideNavigationWidth(isTelevision: Boolean): Dp = if (isTelevision) TV_MARGIN + SIDE_TAB_SIZE + Space.m else 72.dp

/** @param user whose picture is shown for the profile, null for an icon. */
@Composable
internal fun BottomNavigation(
    selectedTab: Routes,
    onTabClick: (Routes) -> Unit,
    modifier: Modifier = Modifier,
    newEpisodesCount: Int? = null,
    user: UserPublic? = null,
) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(MAX_LABEL_SCALE))) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .windowInsetsPadding(NavigationBarDefaults.windowInsets)
                .selectableGroup(),
        ) {
            TABS.forEach { tab ->
                BottomTab(
                    tab = tab,
                    isSelected = tab.route == selectedTab,
                    badge = badgeOf(tab.route, newEpisodesCount),
                    user = user,
                    onClick = { onTabClick(tab.route) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun BottomTab(
    tab: NavigationTab,
    isSelected: Boolean,
    badge: String?,
    user: UserPublic?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactions = remember { MutableInteractionSource() }
    val isPressed by interactions.collectIsPressedAsState()
    val scale = animateFloatAsState(if (isPressed) 0.9f else 1f, if (prefersReducedMotion()) snap() else Motion.enter(Motion.QUICK))
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        modifier = modifier
            .focusShape(Corners.medium)
            .selectable(
                selected = isSelected,
                interactionSource = interactions,
                // Only the ring of the focus is needed.
                indication = LocalIndication.current.takeIf { LocalKeyFocus.current.isShown },
                role = Role.Tab,
                onClick = onClick,
            ).describesBadge(badge)
            .heightIn(min = BAR_HEIGHT)
            .padding(vertical = Space.xxs)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            },
    ) {
        TabIcon(tab, isSelected, badge, user, tint = if (isSelected) selectedColor else unselectedColor)
        Text(
            text = tab.label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) selectedTextColor else unselectedColor,
            maxLines = 1,
        )
    }
}

/**
 * The tabs of wide windows, where a bar at the bottom would take too much of the height. Only icons, whose labels appear on top of
 * the screen while the focus of a remote control or the pointer is here.
 *
 * @param libraries have their own places on TVs, where the way through the page of all libraries is long.
 */
@Composable
internal fun SideNavigation(
    selectedTab: Routes,
    onTabClick: (Routes) -> Unit,
    modifier: Modifier = Modifier,
    newEpisodesCount: Int? = null,
    user: UserPublic? = null,
    libraries: List<Library> = emptyList(),
) {
    val keyFocus = LocalKeyFocus.current
    val focusManager = LocalFocusManager.current
    val isTelevision = keyFocus.isTelevision
    val selected = remember { FocusRequester() }
    val pointer = remember { MutableInteractionSource() }
    val isHovered by pointer.collectIsHoveredAsState()
    val isOpen = isHovered || (keyFocus.isNavigationFocused && keyFocus.isShown)
    val openness = animateFloatAsState(
        targetValue = if (isOpen) 1f else 0f,
        animationSpec = when {
            prefersReducedMotion() -> snap()
            isOpen -> Motion.enter()
            else -> Motion.exit()
        },
    )
    DisposableEffect(keyFocus, selected) {
        keyFocus.navigation = selected
        onDispose {
            if (keyFocus.navigation === selected) {
                keyFocus.navigation = null
                keyFocus.isNavigationFocused = false
            }
        }
    }
    val libraryTabs = remember(libraries, isTelevision) {
        if (!isTelevision) return@remember emptyList<NavigationTab>()
        libraries.map { NavigationTab(Routes.Library(it.id), it.name, it.mediaKind.icon, it.mediaKind.icon) }
    }
    // A library that is gone or not known yet has no place.
    val hasPlace = selectedTab !is Routes.Library || libraryTabs.any { it.route == selectedTab }
    val selectedRoute = if (hasPlace) selectedTab else Routes.Libraries

    @Composable
    fun Tab(tab: NavigationTab) =
        SideTab(
            tab = tab,
            isSelected = tab.route == selectedRoute,
            isOpen = isOpen,
            openness = { openness.value },
            badge = badgeOf(tab.route, newEpisodesCount),
            user = user,
            onClick = {
                onTabClick(tab.route)
                // The page of the tab takes the focus then, which also closes the labels.
                if (keyFocus.isShown) focusManager.clearFocus()
            },
            focusRequester = selected.takeIf { tab.route == selectedRoute },
        )
    // Back can select another tab.
    LaunchedEffect(selectedRoute) { if (keyFocus.isNavigationFocused) selected.requestFocus() }
    val shade = remember { listOf(colors.background, colors.background.copy(alpha = 0.92f), Color.Transparent) }
    Box(
        modifier = modifier
            .zIndex(1f)
            .fillMaxHeight()
            .drawBehind {
                if (openness.value > 0f) {
                    val width = SHADE_WIDTH.toPx()
                    drawRect(
                        brush = Brush.horizontalGradient(shade, startX = 0f, endX = width),
                        size = Size(width, size.height),
                        alpha = openness.value,
                    )
                }
            }
            // The keyboard covers the tabs, there isn't enough space above it on phones.
            .windowInsetsPadding(
                WindowInsets.systemBars
                    .union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
            ).width(sideNavigationWidth(isTelevision))
            .wrapContentWidth(Alignment.Start, unbounded = true),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Space.xxs),
            modifier = Modifier
                .fillMaxHeight()
                .hoverable(pointer, enabled = !isTelevision)
                .padding(
                    start = if (isTelevision) TV_MARGIN else Space.s,
                    end = Space.s,
                    top = if (isTelevision) TV_MARGIN else Space.s,
                    bottom = if (isTelevision) TV_MARGIN else Space.s,
                ).onFocusChanged { keyFocus.isNavigationFocused = it.hasFocus }
                .focusProperties {
                    onEnter = {
                        when {
                            // The tabs are next to the screen, not below or above anything on it.
                            requestedFocusDirection.isVertical -> cancelFocusChange()

                            requestedFocusDirection != FocusDirection.Enter -> selected.requestFocus()
                        }
                    }
                    onExit = { if (requestedFocusDirection.isVertical) cancelFocusChange() }
                }.onKeyEvent {
                    // Back to where the user came from. The open labels can cover all of it, then nothing is next to them.
                    it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight && keyFocus.screen?.restore() == true
                }.focusGroup()
                .selectableGroup(),
        ) {
            if (isTelevision) {
                Tab(HOME)
                Tab(SEARCH)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(Space.xxs)) {
                    libraryTabs.forEach { tab -> key(tab.route) { Tab(tab) } }
                }
                Tab(LIBRARY)
            } else {
                Tab(HOME)
                Tab(LIBRARY)
                Tab(SEARCH)
                Spacer(Modifier.weight(1f))
            }
            Tab(PROFILE)
        }
    }
}

@Composable
private fun SideTab(
    tab: NavigationTab,
    isSelected: Boolean,
    isOpen: Boolean,
    openness: () -> Float,
    badge: String?,
    user: UserPublic?,
    onClick: () -> Unit,
    focusRequester: FocusRequester?,
) {
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    var hasFocus by remember { mutableStateOf(false) }
    val isFocused = hasFocus && LocalKeyFocus.current.isShown
    val background = when {
        isFocused -> selectedTextColor
        isHovered -> colors.surfaceContainerHigh
        else -> Color.Transparent
    }
    val textColor = when {
        isFocused -> colors.background
        isSelected -> selectedTextColor
        else -> unselectedColor
    }
    // The label isn't inside of what is clicked, which doesn't cover the screen while the label is hidden.
    Box(Modifier.height(SIDE_TAB_SIZE).width(if (isOpen) OPEN_SIDE_TAB_WIDTH else SIDE_TAB_SIZE)) {
        Box(
            Modifier
                .matchParentSize()
                .then(if (focusRequester == null) Modifier else Modifier.focusRequester(focusRequester))
                .onFocusChanged { hasFocus = it.isFocused }
                .clip(Corners.medium)
                .background(background)
                .selectable(
                    selected = isSelected,
                    interactionSource = interactions,
                    indication = null,
                    role = Role.Tab,
                    onClick = onClick,
                ).semantics { contentDescription = tab.label }
                .describesBadge(badge),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxHeight()
                .wrapContentWidth(Alignment.Start, unbounded = true)
                .clearAndSetSemantics {},
        ) {
            Box(Modifier.size(SIDE_TAB_SIZE), contentAlignment = Alignment.Center) {
                TabIcon(tab, isSelected, badge, user, tint = if (isSelected && !isFocused) selectedColor else textColor)
            }
            Text(
                text = tab.label,
                style = MaterialTheme.typography.titleLarge,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = Space.xxs).widthIn(max = MAX_SIDE_LABEL_WIDTH).graphicsLayer {
                    alpha = openness()
                    translationX = (openness() - 1f) * Space.xs.toPx()
                },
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
    user: UserPublic?,
    tint: Color,
) {
    BadgedBox(badge = { if (badge != null) Badge(containerColor = colors.primary, contentColor = Color.White) { Text(badge) } }) {
        if (tab.route == Routes.Profile && user != null) {
            Avatar(user, ICON_SIZE, if (isSelected) Modifier.border(2.dp, selectedTextColor, Corners.full) else Modifier)
        } else {
            Icon(
                imageVector = if (isSelected) tab.selectedIcon else tab.icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(ICON_SIZE),
            )
        }
    }
}
