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
package anystream.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.UserPublic
import anystream.presentation.app.SignOutModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.routing.Routes
import anystream.ui.ignoresTouches
import anystream.ui.settings.pages.PersonRow
import anystream.ui.settings.pages.SettingsList
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.ListFocus
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.ScreenFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.focusShape
import anystream.ui.util.isNarrowWindow
import anystream.ui.util.prefersReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/** Pages that are only passed with held keys aren't loaded. */
private val PAGE_DELAY = 150.milliseconds

/** How long the list can take until it has something for the focus. */
private val LONGEST_WAIT = 500.milliseconds

/** How far the list moves when it takes the place of the menu. */
private val DISTANCE = 24.dp

/** What the list of the settings covers of the screen, without the insets of the system. */
@Composable
internal fun settingsNavigationWidth(isTelevision: Boolean): Dp =
    when {
        isTelevision -> TV_MARGIN + 262.dp
        isNarrowWindow -> 260.dp
        else -> 300.dp
    }

/** How far the list of the settings has taken the place of the menu. What reaches up to them moves along with it. */
@Composable
internal fun listOpenness(isListOpen: Boolean): State<Float> =
    animateFloatAsState(
        targetValue = if (isListOpen) 1f else 0f,
        animationSpec = if (prefersReducedMotion()) snap() else Motion.enter(Motion.STANDARD),
        label = "settings-list",
    )

/**
 * The [menu] of the app, or the list of the settings in its place. The page beside it has its final width from the start, so this only
 * moves on top of it.
 *
 * @param menuWidth what the menu covers.
 * @param listWidth what the list covers.
 */
@Composable
internal fun MenuPanes(
    isListOpen: Boolean,
    menuWidth: Dp,
    listWidth: Dp,
    menu: @Composable (isActive: Boolean, settingsFocus: FocusRequester) -> Unit,
    list: @Composable (isActive: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyFocus = LocalKeyFocus.current
    val focusManager = LocalFocusManager.current
    val settingsFocus = remember { FocusRequester() }
    // The one that leaves loses the focus with this composition.
    val hadFocus = remember(isListOpen) { keyFocus.isNavigationFocused }
    val openness = listOpenness(isListOpen)
    val isMenuGone by remember { derivedStateOf { openness.value >= 1f } }
    val isListGone by remember { derivedStateOf { openness.value <= 0f } }
    LaunchedEffect(isListOpen) {
        if (!hadFocus) return@LaunchedEffect
        if (!keyFocus.isShown) {
            focusManager.clearFocus()
            return@LaunchedEffect
        }
        keyFocus.isNavigationChanging = true
        try {
            withTimeoutOrNull(LONGEST_WAIT) {
                fun hasMoved() = if (isListOpen) keyFocus.focusNavigation() else settingsFocus.requestFocus(FocusDirection.Enter)
                do withFrameNanos {} while (!hasMoved())
            }
        } finally {
            keyFocus.isNavigationChanging = false
        }
    }
    val background = colors.background
    Box(
        modifier.drawBehind {
            if (openness.value > 0f) {
                val width = menuWidth.toPx() + (listWidth - menuWidth).toPx() * openness.value
                drawRect(background, size = Size(width, size.height), alpha = openness.value)
            }
        },
    ) {
        if (!isListOpen || !isMenuGone) {
            Box(Modifier.graphicsLayer { alpha = 1f - openness.value }.leavesUnless(!isListOpen)) { menu(!isListOpen, settingsFocus) }
        }
        if (isListOpen || !isListGone) {
            Box(
                Modifier
                    .graphicsLayer {
                        alpha = openness.value
                        translationX = (openness.value - 1f) * DISTANCE.toPx()
                    }.leavesUnless(isListOpen),
            ) { list(isListOpen) }
        }
    }
}

/** What is only there until it has faded out can't be used anymore. */
private fun Modifier.leavesUnless(isOpen: Boolean): Modifier = if (isOpen) this else ignoresTouches().clearAndSetSemantics {}

/**
 * The list of the settings beside their pages, in the place of the menu. With a remote control the page of the entry with the focus is
 * shown.
 *
 * @param activePage is marked.
 * @param leaveTitle where [onLeave] leads to.
 * @param onOpen gets a page of the list or what the search has found.
 * @param isActive false while the menu takes its place again.
 * @param user is shown above the list, with [onSwitchProfile]. Null to leave both out.
 */
@Composable
internal fun SettingsNavigation(
    settings: SettingsModel,
    activePage: String?,
    leaveTitle: String,
    onOpen: (Routes) -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    signOut: SignOutModel? = null,
    user: UserPublic? = null,
    onSwitchProfile: () -> Unit = {},
) {
    val keyFocus = LocalKeyFocus.current
    val focusManager = LocalFocusManager.current
    val isTelevision = keyFocus.isTelevision
    val root = remember { FocusRequester() }
    val focus = remember { ScreenFocus() }
    val isCurrent by rememberUpdatedState(isActive)
    val currentOnOpen by rememberUpdatedState(onOpen)
    val currentPage by rememberUpdatedState(activePage)
    var nextPage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(nextPage) {
        val page = nextPage ?: return@LaunchedEffect
        delay(PAGE_DELAY)
        nextPage = null
        currentOnOpen(Routes.SettingsPage(page))
    }
    var hasOpenedResult by remember { mutableStateOf(false) }
    // A link on a page can lead to another one, where the way back starts then. From a result it leads to the result.
    LaunchedEffect(activePage) {
        if (!keyFocus.isNavigationFocused && !hasOpenedResult) focus.forget()
        hasOpenedResult = false
    }
    DisposableEffect(keyFocus, root, isActive) {
        if (isActive) {
            keyFocus.navigation = root
            keyFocus.list = focus
        }
        onDispose {
            if (keyFocus.navigation === root) {
                keyFocus.navigation = null
                keyFocus.isNavigationFocused = false
            }
            if (keyFocus.list === focus) keyFocus.list = null
        }
    }

    /** Leads into the page, also when it isn't shown yet. */
    fun enterPage() {
        val page = nextPage
        nextPage = null
        if (page != null) currentOnOpen(Routes.SettingsPage(page))
        // Without the focus the page takes it as soon as it is there.
        if (page != null || keyFocus.screen?.restore() != true) focusManager.clearFocus()
    }
    Column(
        modifier = modifier
            .fillMaxHeight()
            .windowInsetsPadding(
                WindowInsets.systemBars
                    .union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
            ).width(settingsNavigationWidth(isTelevision))
            .padding(
                start = if (isTelevision) TV_MARGIN else Space.s,
                end = Space.s,
                top = if (isTelevision) TV_MARGIN else Space.s,
            ).focusRequester(root)
            .onFocusChanged { if (isCurrent) keyFocus.isNavigationFocused = it.hasFocus }
            .focusProperties {
                onEnter = {
                    when {
                        !isCurrent || requestedFocusDirection.isVertical -> cancelFocusChange()
                        requestedFocusDirection != FocusDirection.Enter -> focus.restore()
                    }
                }
                onExit = { if (requestedFocusDirection.isVertical) cancelFocusChange() }
            }.onKeyEvent {
                val isRight = it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight
                if (isRight) enterPage()
                isRight
            }.focusGroup(),
    ) {
        // Nothing around it has a color for texts.
        CompositionLocalProvider(LocalContentColor provides colors.onBackground) {
            ListFocus(focus) {
                // The remote control has a button for it.
                if (!isTelevision) LeaveRow(leaveTitle, onLeave)
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = Space.s, vertical = Space.xs).semantics { heading() },
                )
                if (user != null) {
                    PersonRow(
                        user = user,
                        onSwitch = {
                            nextPage = null
                            onSwitchProfile()
                            // The page that opens takes it.
                            if (keyFocus.isShown) focusManager.clearFocus()
                        },
                        modifier = Modifier.padding(horizontal = Space.s, vertical = Space.xs),
                        isFirst = false,
                        avatarSize = 36.dp,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SettingsList(
                        model = settings,
                        activePage = nextPage ?: activePage,
                        onPage = { page ->
                            if (isTelevision) nextPage = page.takeIf { it != currentPage } else currentOnOpen(Routes.SettingsPage(page))
                        },
                        onLeave = onLeave,
                        onOpen = { route ->
                            nextPage = null
                            hasOpenedResult = (route as? Routes.SettingsPage)?.page != currentPage
                            currentOnOpen(route)
                            if (keyFocus.isShown) focusManager.clearFocus()
                        },
                        onEnter = ::enterPage,
                        signOut = signOut,
                    )
                }
            }
        }
    }
}

@Composable
private fun LeaveRow(
    title: String,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
        modifier = Modifier
            .fillMaxWidth()
            .focusShape(Corners.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = Space.xs),
    ) {
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = null, tint = colors.onSurfaceVariant)
        Text(
            text = "Back to $title",
            style = MaterialTheme.typography.titleSmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
