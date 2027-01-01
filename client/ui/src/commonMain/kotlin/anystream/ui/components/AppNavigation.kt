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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import anystream.presentation.app.MainMenuModel
import anystream.presentation.app.MenuEntry
import anystream.presentation.requests.RequestCounts
import anystream.presentation.requests.TabBadge
import anystream.presentation.requests.libraryBadge
import anystream.presentation.requests.serverBadge
import anystream.presentation.server.ActivityIcon
import anystream.presentation.server.ActivityMenuText
import anystream.presentation.server.menuText
import anystream.routing.Routes
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.BackHandler
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.rememberClockTime

private class NavigationTab(
    val route: Routes,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
)

private val HOME = NavigationTab(Routes.Home, "Home", Icons.Outlined.Home, Icons.Rounded.Home)
private val LIBRARY = NavigationTab(Routes.Libraries, "Library", Icons.Outlined.VideoLibrary, Icons.Rounded.VideoLibrary)
private val SEARCH = NavigationTab(Routes.Search, "Search", Icons.Outlined.Search, Icons.Rounded.Search)
private val SETTINGS = NavigationTab(Routes.Settings, "Settings", Icons.Outlined.Settings, Icons.Rounded.Settings)

private val TABS = listOf(HOME, LIBRARY, SEARCH, SETTINGS)

// Not tabs, they open in one.
private val DOWNLOADS = NavigationTab(Routes.Downloads, "Downloads", Icons.Outlined.Download, Icons.Rounded.Download)
private val SERVER = NavigationTab(Routes.SettingsPage("overview"), "Server", Icons.Outlined.Dns, Icons.Rounded.Dns)

private val selectedColor = colors.primary

/** Red text of this size would be hard to read. */
private val selectedTextColor = colors.onSurface
private val unselectedColor = colors.onSurfaceVariant

private val BAR_HEIGHT = 60.dp
private val ICON_SIZE = 24.dp
private val RING_SIZE = 28.dp
private val RING_ICON_SIZE = 16.dp

/** The labels are only a hint, so they take less of the screen than the content does. */
private const val MAX_LABEL_SCALE = 1.3f

private val SIDE_TAB_SIZE = 48.dp
private val OPEN_SIDE_TAB_WIDTH = 208.dp
private val MAX_SIDE_LABEL_WIDTH = OPEN_SIDE_TAB_WIDTH - SIDE_TAB_SIZE - Space.m

/** How far the shade reaches over the screen while the labels are shown. Nothing shines through behind them. */
private val SHADE_WIDTH = 520.dp
private const val SOLID_SHADE = 0.5f

/** What [SideNavigation] covers of the screen while it is closed, without the insets of the system. */
internal fun sideNavigationWidth(isTelevision: Boolean): Dp = if (isTelevision) TV_MARGIN + SIDE_TAB_SIZE + Space.m else 72.dp

/**
 * @param attentionCount what waits on the page of the server.
 * @param requests what is new in the lists of requests.
 * @param user whose picture is shown for the settings, null for an icon.
 */
@Composable
internal fun BottomNavigation(
    selectedTab: Routes,
    onTabClick: (Routes) -> Unit,
    modifier: Modifier = Modifier,
    newEpisodesCount: Int? = null,
    attentionCount: Int = 0,
    user: UserPublic? = null,
    requests: RequestCounts = RequestCounts(),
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
                    badge = when (tab) {
                        LIBRARY -> libraryBadge(newEpisodesCount, requests.news)
                        SETTINGS -> serverBadge(attentionCount, requests.waiting, requests.household)
                        else -> null
                    },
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
    badge: TabBadge?,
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
 * @param isListBeside whether there is room for the list of the settings, which takes the place of this then. Only there the server and
 * its downloads fit in here as well.
 * @param isActive false while the list of the settings takes its place.
 * @param settingsFocus where the focus goes when that list is closed.
 */
@Composable
internal fun SideNavigation(
    selectedTab: Routes,
    onTabClick: (Routes) -> Unit,
    modifier: Modifier = Modifier,
    newEpisodesCount: Int? = null,
    user: UserPublic? = null,
    libraries: List<Library> = emptyList(),
    menu: MainMenuModel = MainMenuModel(),
    isListBeside: Boolean = false,
    isActive: Boolean = true,
    settingsFocus: FocusRequester? = null,
    requests: RequestCounts = RequestCounts(),
) {
    val keyFocus = LocalKeyFocus.current
    val focusManager = LocalFocusManager.current
    val isTelevision = keyFocus.isTelevision
    val selected = remember { FocusRequester() }
    var browsingLibraries by remember { mutableStateOf(false) }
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
    val isCurrent by rememberUpdatedState(isActive)
    val libraryPage = selectedTab == Routes.Libraries || selectedTab is Routes.Library
    // Dismissing the library menu must not pop the page behind it.
    if (isActive && isTelevision && isOpen && (libraryPage || browsingLibraries)) {
        BackHandler {
            if (keyFocus.screen?.restore() != true) focusManager.clearFocus()
        }
    }
    DisposableEffect(keyFocus, selected, isActive) {
        if (isActive) keyFocus.navigation = selected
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
    val hasServerEntries = isListBeside
    val selectedRoute = when {
        hasServerEntries && menu.selected == MenuEntry.DOWNLOADS && menu.onDownloadsClicked != null -> DOWNLOADS.route
        hasPlace -> selectedTab
        else -> Routes.Libraries
    }
    // What waits is where it can be seen without opening the settings.
    val attentionTab = if (hasServerEntries && menu.onServerClicked != null) SERVER else SETTINGS
    val requestsTab = if (hasServerEntries && menu.onDownloadsClicked != null) DOWNLOADS else SETTINGS

    @Composable
    fun Tab(
        tab: NavigationTab,
        onClick: () -> Unit = { onTabClick(tab.route) },
    ) {
        val isSelected = tab.route == selectedRoute
        val badge = if (tab == LIBRARY) {
            libraryBadge(newEpisodesCount, requests.news)
        } else {
            serverBadge(
                attention = if (tab == attentionTab) menu.attentionCount else 0,
                requests = if (tab == requestsTab) requests.waiting else 0,
                household = if (tab == SETTINGS) requests.household else 0,
            )
        }
        // The list of the settings gets the focus from here.
        val opensList = isListBeside && (tab == SETTINGS || tab == SERVER)
        SideTab(
            label = tab.label,
            isSelected = isSelected,
            isOpen = isOpen,
            openness = { openness.value },
            badge = badge,
            onClick = {
                onClick()
                // The page of the tab takes the focus then, which also closes the labels.
                if (keyFocus.isShown && !opensList) focusManager.clearFocus()
            },
            modifier = Modifier
                .onFocusChanged {
                    if (it.isFocused) browsingLibraries = tab == LIBRARY || tab.route is Routes.Library
                }.then(if (isSelected) Modifier.focusRequester(selected) else Modifier)
                .then(if (tab == SETTINGS && settingsFocus != null) Modifier.focusRequester(settingsFocus) else Modifier),
        ) { tint, isFocused ->
            TabIcon(tab, isSelected, badge, user, tint = if (isSelected && !isFocused) selectedColor else tint)
        }
    }
    // Back can select another tab.
    LaunchedEffect(selectedRoute) { if (keyFocus.isNavigationFocused) selected.requestFocus() }
    val shade = remember { arrayOf(SOLID_SHADE to colors.background, 1f to colors.background.copy(alpha = 0f)) }
    Box(
        modifier = modifier
            .zIndex(1f)
            .fillMaxHeight()
            .drawBehind {
                if (openness.value > 0f) {
                    val width = SHADE_WIDTH.toPx()
                    drawRect(
                        brush = Brush.horizontalGradient(*shade, startX = 0f, endX = width),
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
                ).onFocusChanged { if (isCurrent) keyFocus.isNavigationFocused = it.hasFocus }
                .focusProperties {
                    onEnter = {
                        when {
                            !isCurrent -> cancelFocusChange()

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
                Tab(LIBRARY)
                val scroll = rememberScrollState()
                Column(Modifier.weight(1f).fadesAtEnds(scroll).verticalScroll(scroll), Arrangement.spacedBy(Space.xxs)) {
                    libraryTabs.forEach { tab -> key(tab.route) { Tab(tab) } }
                }
            } else {
                Tab(HOME)
                Tab(LIBRARY)
                Tab(SEARCH)
                Spacer(Modifier.weight(1f))
            }
            if (hasServerEntries) {
                activityText(menu, isKept = keyFocus.isNavigationFocused && keyFocus.isShown)?.let { text ->
                    SideTab(
                        label = text.title,
                        isSelected = false,
                        isOpen = isOpen,
                        openness = { openness.value },
                        badge = null,
                        onClick = menu.onActivityClicked,
                        description = text.label,
                    ) { tint, _ -> ActivityRing(text, tint) }
                }
                menu.onDownloadsClicked?.let { Tab(DOWNLOADS, onClick = it) }
                menu.onServerClicked?.let { Tab(SERVER, onClick = it) }
            }
            Tab(SETTINGS)
        }
    }
}

/** What the server does. Null while it is idle, but not while the focus could be on it. */
@Composable
private fun activityText(
    menu: MainMenuModel,
    isKept: Boolean,
): ActivityMenuText? {
    val clockTime = rememberClockTime()
    // What needs attention is at the server already.
    val current = remember(menu.activity, clockTime) { menu.activity?.menuText(hasNewProblems = false, formatTime = clockTime) }
    var last by remember { mutableStateOf<ActivityMenuText?>(null) }
    SideEffect { last = current ?: last.takeIf { isKept } }
    return current ?: last.takeIf { isKept }
}

@Composable
private fun ActivityRing(
    text: ActivityMenuText,
    tint: Color,
) {
    val progress = text.progress
    val modifier = Modifier.size(RING_SIZE)
    val track = colors.surfaceContainerHighest
    Box(contentAlignment = Alignment.Center) {
        when {
            text.icon != null -> Unit
            progress != null -> CircularProgressIndicator({ progress }, modifier, selectedColor, trackColor = track, strokeWidth = 3.dp)
            prefersReducedMotion() -> CircularProgressIndicator({ 0.25f }, modifier, selectedColor, trackColor = track, strokeWidth = 3.dp)
            else -> CircularProgressIndicator(modifier, selectedColor, trackColor = track, strokeWidth = 3.dp)
        }
        Icon(
            imageVector = when (text.icon) {
                ActivityIcon.WAITING -> Icons.Rounded.Pause
                ActivityIcon.DONE -> Icons.Rounded.CheckCircle
                ActivityIcon.ATTENTION -> Icons.Rounded.PriorityHigh
                null -> Icons.Rounded.Sync
            },
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(if (text.icon == null) RING_ICON_SIZE else ICON_SIZE),
        )
    }
}

/** @param description what is read instead of the [label]. */
@Suppress("ktlint:compose:modifier-not-used-at-root")
@Composable
private fun SideTab(
    label: String,
    isSelected: Boolean,
    isOpen: Boolean,
    openness: () -> Float,
    badge: TabBadge?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = label,
    icon: @Composable (tint: Color, isFocused: Boolean) -> Unit,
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
                .then(modifier)
                .onFocusChanged { hasFocus = it.isFocused }
                .clip(Corners.medium)
                .background(background)
                .selectable(
                    selected = isSelected,
                    interactionSource = interactions,
                    indication = null,
                    role = Role.Tab,
                    onClick = onClick,
                ).semantics { contentDescription = description }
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
                icon(textColor, isFocused)
            }
            Text(
                text = label,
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

internal val FocusDirection.isVertical: Boolean get() = this == FocusDirection.Up || this == FocusDirection.Down

/** The icon isn't read to the user, because there is a label. */
private fun Modifier.describesBadge(badge: TabBadge?): Modifier = if (badge == null) this else semantics { stateDescription = badge.spoken }

@Composable
private fun TabIcon(
    tab: NavigationTab,
    isSelected: Boolean,
    badge: TabBadge?,
    user: UserPublic?,
    tint: Color,
) {
    BadgedBox(
        badge = {
            if (badge != null) {
                // The letter of the user stays readable.
                val place = when {
                    tab.route == Routes.Settings -> Modifier.offset(x = 6.dp, y = (-2).dp)

                    // The label beside it as well.
                    (tab == SERVER || tab == DOWNLOADS) && badge.text.length > 2 -> Modifier.offset(x = (-6).dp)

                    else -> Modifier
                }
                Badge(
                    place,
                    containerColor = colors.primary,
                    contentColor = Color.White,
                ) { Text(badge.text, Modifier.clearAndSetSemantics {}) }
            }
        },
    ) {
        if (tab.route == Routes.Settings && user != null) {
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
