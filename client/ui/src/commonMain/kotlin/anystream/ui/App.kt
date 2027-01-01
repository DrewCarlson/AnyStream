/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import anystream.client.AnyStreamClient
import anystream.di.AppGraph
import anystream.models.MediaLinkId
import anystream.presentation.app.AppModel
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AuthState
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.core.ScreenModel
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.music.produceAddToMusicPlaylist
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.player.VideoPlayerModel
import anystream.presentation.requests.NewTitleScreenModel
import anystream.presentation.requests.PlayWhenReadyModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.routing.Routes
import anystream.ui.components.AppMessageBar
import anystream.ui.components.AppMessageDialog
import anystream.ui.components.BottomNavigation
import anystream.ui.components.LinkPromptDialog
import anystream.ui.components.MenuPanes
import anystream.ui.components.SettingsNavigation
import anystream.ui.components.SideNavigation
import anystream.ui.components.SignInHintDialog
import anystream.ui.components.listOpenness
import anystream.ui.components.settingsNavigationWidth
import anystream.ui.components.sideNavigationWidth
import anystream.ui.forms.QuestionDialog
import anystream.ui.media.ThemeMusicEffect
import anystream.ui.music.MUSIC_BAR_HEIGHT
import anystream.ui.music.MusicBar
import anystream.ui.music.MusicPlayer
import anystream.ui.music.MusicPlayerState
import anystream.ui.music.MusicSheet
import anystream.ui.music.MusicSheetState
import anystream.ui.music.hasMusicSheet
import anystream.ui.music.rememberMusicSheetState
import anystream.ui.policies.PolicyPageState
import anystream.ui.theme.AppTheme
import anystream.ui.theme.Motion
import anystream.ui.together.InvitationDialog
import anystream.ui.together.PlayOffer
import anystream.ui.together.RemotePlayerBar
import anystream.ui.together.TogetherMessages
import anystream.ui.together.TogetherSheet
import anystream.ui.util.BackHandler
import anystream.ui.util.FocusRings
import anystream.ui.util.KeyNavigation
import anystream.ui.util.LocalBottomSpace
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.RememberFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.TV_SIDE_MARGIN
import anystream.ui.util.asImageProvider
import anystream.ui.util.hasListBeside
import anystream.ui.util.hasSideTabs
import anystream.ui.util.isInPictureInPicture
import anystream.ui.util.isTelevision
import anystream.ui.util.pausesWithKey
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.systemBarHeight
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeProgressive
import dev.chrisbanes.haze.blur.blurEffect
import dev.chrisbanes.haze.blur.materials.HazeMaterials
import dev.chrisbanes.haze.hazeEffect
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val LocalAppGraph = compositionLocalOf<AppGraph> { error("No AppGraph provided") }

/** A smaller picture looks the same when it is blurred, and takes much less time. */
private val BLUR_SCALE = HazeInputScale.Fixed(0.5f)

/**
 * What a screen is drawn with.
 *
 * @param padding what covers it. It draws behind that.
 * @param startWidth of the tabs next to it.
 * @param musicHeight nothing can be seen behind the music.
 */
private data class ScreenPage(
    val model: AppUiModel,
    val padding: PaddingValues,
    val startWidth: Dp,
    val isBesideList: Boolean,
    val endMargin: Dp,
    val musicHeight: Dp,
)

/** @param onCloseApp for Back on the home screen, null where the system has no such button. */
@Composable
fun App(
    appGraph: AppGraph,
    appModel: AppModel,
    modifier: Modifier = Modifier,
    onCloseApp: (() -> Unit)? = null,
) {
    val client = appGraph.client
    val appUiModel = appModel.appUiModel
    ReceiveNotifications(client)
    SetUpPictures(appGraph.pictures, client)
    // A new one would compose everything again.
    val imageProvider = remember(client) { client.asImageProvider() }
    val isConnected by client.together.isConnected.collectAsState()
    var isTogetherOpen by remember { mutableStateOf(false) }
    var offer by remember { mutableStateOf<PlayOffer?>(null) }
    val showDevices = { mediaLinkId: MediaLinkId? ->
        offer = mediaLinkId?.let { PlayOffer(it) }
        isTogetherOpen = true
    }
    val hazeState = remember { HazeState() }
    val scrollToTopRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val isTelevision = isTelevision()
    val hasSideTabs = hasSideTabs
    // Without a bar at the bottom or the top nothing is blurred, and the screens don't have to be recorded for it.
    val blurSource = hazeState.takeIf { !hasSideTabs || WindowInsets.statusBars.getTop(LocalDensity.current) > 0 }
    val hasSideNavigation = hasSideTabs && appUiModel.showTabs
    val hasBottomNavigation = appUiModel.showTabs && !hasSideTabs
    val menu = appUiModel.menu
    val isListBeside = hasListBeside(isTelevision)
    LaunchedEffect(isListBeside, appUiModel.userId) { menu.onListBeside(isListBeside) }
    val settings = appUiModel.settings
    val isListOpen = hasSideNavigation && isListBeside && menu.isInSettings && settings != null
    val menuWidth = sideNavigationWidth(isTelevision)
    val listWidth = settingsNavigationWidth(isTelevision)
    val startWidth = when {
        !hasSideNavigation -> 0.dp
        isListOpen -> listWidth
        else -> menuWidth
    }
    val user = (appModel.authState as? AuthState.Authed)?.user
    val music by appGraph.musicPlayer.state.collectAsState()
    ThemeMusicEffect(client, appUiModel.screen, hasMusic = music?.isRestored == false)
    val isWatching = appUiModel.screen is VideoPlayerModel
    // It goes on while a book is open, where the tabs are hidden.
    val shownMusic = music.takeUnless { appUiModel.screen.fillsWindow || appUiModel.isAtStart }
    val musicSheet = rememberMusicSheetState(hasMusic = shownMusic != null)
    val hasMusicSheet = hasMusicSheet
    LaunchedEffect(isWatching) { if (isWatching) appGraph.musicPlayer.release() }
    val onTabClick = { tab: Routes ->
        if (tab == appUiModel.selectedTab && appUiModel.screenKeys.size == 1) {
            scrollToTopRequests.tryEmit(Unit)
        } else {
            appUiModel.onSelectTab(tab)
        }
        Unit
    }

    // There it would cover the picture and couldn't be pressed. What has to be seen waits for the large window.
    val isInSmallWindow = isInPictureInPicture()
    val message = appUiModel.message.takeUnless { isInSmallWindow }
    val policyPages = remember(appUiModel.userId) { PolicyPageState() }
    CompositionLocalProvider(
        LocalImageProvider provides imageProvider,
        LocalAppGraph provides appGraph,
    ) {
        AppTheme {
            // The style takes its tint from the theme.
            val blurStyle = HazeMaterials.ultraThin()
            val pauseMusic = appGraph.musicPlayer::togglePlaying.takeIf { isTelevision && shownMusic?.isPlaying == true }
            KeyNavigation(
                isEnabled = !isWatching,
                modifier = modifier.fillMaxSize().pausesWithKey(pauseMusic),
            ) {
                HandleBack(
                    appUiModel = appUiModel,
                    isListOpen = isListOpen,
                    onScrollToTop = { scrollToTopRequests.tryEmit(Unit) },
                    onCloseApp = onCloseApp,
                    closeHint = music?.closeHint,
                )
                val sheetMusic = shownMusic?.takeIf { hasMusicSheet }
                // The player can still be open for a moment.
                val behindPlayer = if (sheetMusic == null) Modifier else Modifier.behindPlayer(musicSheet)
                sheetMusic?.let {
                    PhonePlayer(client, musicSheet, appGraph.musicPlayer, it, appUiModel, Modifier.zIndex(2f).overRow())
                }
                if (hasSideNavigation) {
                    val libraries by client.library.libraries.collectAsState()
                    // On top of the screens, so that they keep their size when it opens and disappears.
                    Box(behindPlayer.zIndex(1f).width(0.dp).wrapContentWidth(Alignment.Start, unbounded = true)) {
                        MenuPanes(
                            isListOpen = isListOpen,
                            menuWidth = menuWidth,
                            listWidth = listWidth,
                            menu = { isActive, settingsFocus ->
                                SideNavigation(
                                    selectedTab = appUiModel.selectedLibrary?.takeIf { isTelevision } ?: appUiModel.selectedTab,
                                    onTabClick = onTabClick,
                                    newEpisodesCount = appUiModel.newEpisodesCount,
                                    user = user,
                                    libraries = libraries,
                                    menu = menu,
                                    isListBeside = isListBeside,
                                    isActive = isActive,
                                    settingsFocus = settingsFocus,
                                    requests = appUiModel.requestCounts,
                                )
                            },
                            list = { isActive ->
                                // The settings are already closed while it fades out.
                                val shown = remember { ShownSettings(menu.settingsPage, menu.leaveTitle, settings) }
                                if (isActive) {
                                    shown.page = menu.settingsPage
                                    shown.leaveTitle = menu.leaveTitle
                                    shown.settings = settings
                                }
                                shown.settings?.let {
                                    SettingsNavigation(
                                        settings = it,
                                        activePage = shown.page,
                                        leaveTitle = shown.leaveTitle,
                                        onOpen = appUiModel.navigate,
                                        onLeave = menu.onLeaveSettings,
                                        isActive = isActive,
                                        signOut = menu.signOut,
                                        user = user,
                                        onSwitchProfile = menu.onSwitchProfileClicked,
                                    )
                                }
                            },
                        )
                    }
                }
                Scaffold(
                    modifier = Modifier
                        .weight(1f)
                        .then(behindPlayer)
                        .focusGroup()
                        .consumeWindowInsets(WindowInsets.statusBars),
                    contentWindowInsets = ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Vertical),
                    topBar = {
                        Spacer(
                            Modifier
                                .fillMaxWidth()
                                .followsMoves(hazeState)
                                .hazeEffect(hazeState) {
                                    inputScale = BLUR_SCALE
                                    blurEffect {
                                        style = blurStyle
                                        progressive = HazeProgressive.verticalGradient(
                                            startIntensity = 0.6f,
                                            endIntensity = 0f,
                                        )
                                    }
                                }.height(WindowInsets.statusBars.asPaddingValues().calculateTopPadding()),
                        )
                    },
                    bottomBar = {
                        Column {
                            val openness by listOpenness(isListOpen)
                            val barStart = if (hasSideNavigation) menuWidth + (listWidth - menuWidth) * openness else 0.dp
                            val sides = Modifier
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                .padding(start = barStart)
                            val aboveSystemBar = sides.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                            // A TV is what is controlled.
                            if (!isTelevision && appUiModel.showTabs) {
                                val devices by client.together.devices.collectAsState()
                                RemotePlayerBar(
                                    together = client.together,
                                    devices = devices,
                                    onOpen = { showDevices(null) },
                                    modifier = if (hasBottomNavigation) Modifier else sides,
                                    isLowest = !hasBottomNavigation && shownMusic == null,
                                )
                            }
                            shownMusic?.let {
                                val place = when {
                                    hasBottomNavigation -> Modifier
                                    isTelevision -> Modifier.padding(start = barStart, end = TV_SIDE_MARGIN, bottom = TV_MARGIN)
                                    else -> aboveSystemBar
                                }
                                if (hasMusicSheet) {
                                    // The bar is part of the player, which covers everything once it opens.
                                    Spacer(place.fillMaxWidth().height(MUSIC_BAR_HEIGHT).onGloballyPositioned(musicSheet::placeBar))
                                } else {
                                    MusicBar(
                                        player = appGraph.musicPlayer,
                                        state = it,
                                        onAlbumClick = { id -> appUiModel.navigate(Routes.Album(id)) },
                                        onBookClick = { id -> appUiModel.navigate(Routes.Audiobook(id)) },
                                        modifier = place,
                                    )
                                }
                            }
                            val isReduced = prefersReducedMotion()
                            AnimatedVisibility(
                                visible = hasBottomNavigation,
                                enter = when {
                                    isReduced -> EnterTransition.None
                                    else -> slideInVertically(Motion.enter()) { it } + fadeIn(Motion.enter())
                                },
                                exit = when {
                                    isReduced -> ExitTransition.None
                                    else -> slideOutVertically(Motion.exit()) { it } + fadeOut(Motion.exit())
                                },
                                label = "bottom-navigation",
                            ) {
                                BottomNavigation(
                                    modifier = Modifier
                                        .followsMoves(hazeState)
                                        .hazeEffect(hazeState) {
                                            inputScale = BLUR_SCALE
                                            blurEffect { style = blurStyle }
                                        },
                                    selectedTab = appUiModel.selectedTab,
                                    onTabClick = onTabClick,
                                    newEpisodesCount = appUiModel.newEpisodesCount,
                                    attentionCount = menu.attentionCount,
                                    user = user,
                                    requests = appUiModel.requestCounts,
                                )
                            }
                        }
                    },
                ) { insets ->
                    val bottomHeight = insets.calculateBottomPadding()
                    val screen = appUiModel.screen
                    // Images reach to the edge there, everything else keeps its distance.
                    val hasEndMargin = screen is HomeScreenModel || screen is MediaScreenModel || screen is NewTitleScreenModel
                    val page = ScreenPage(
                        model = appUiModel,
                        // Only images may be where a TV cuts off the picture.
                        padding = PaddingValues(
                            top = insets.calculateTopPadding() + if (isTelevision) TV_MARGIN else 0.dp,
                            // Without anything in it, the bottom bar has no height, although the one of the system is there.
                            bottom = (if (shownMusic == null) maxOf(bottomHeight, systemBarHeight()) else 0.dp) +
                                if (isTelevision) TV_MARGIN else 0.dp,
                        ),
                        startWidth = startWidth,
                        isBesideList = isListOpen,
                        endMargin = if (isTelevision && hasSideNavigation && !hasEndMargin) TV_SIDE_MARGIN - 16.dp else 0.dp,
                        musicHeight = if (shownMusic == null) 0.dp else bottomHeight,
                    )
                    key(appUiModel.userId) {
                        ScreenTransitions(
                            screen = appUiModel.openScreen(isBesideList = isListOpen),
                            page = page,
                            states = rememberScreenStates(appUiModel.openScreenKeys),
                            modifier = Modifier.fillMaxSize(),
                            blurSource = blurSource,
                        ) { shown, isOpen ->
                            Box(Modifier.placeScreen(shown).fillMaxSize()) {
                                RememberFocus(isOpen) {
                                    CompositionLocalProvider(LocalBottomSpace provides shown.padding.calculateBottomPadding()) {
                                        AppScreen(
                                            appUiModel = shown.model,
                                            padding = shown.padding,
                                            scrollToTopRequests = scrollToTopRequests,
                                            onShowDevices = showDevices.takeIf { isConnected },
                                            user = user,
                                            isBesideList = shown.isBesideList,
                                            policyPages = policyPages,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                appUiModel.linkPrompt?.let { LinkPromptDialog(it) }
                appUiModel.onSignInHintRead?.let { SignInHintDialog(it) }
                // They can also appear over the player, which has no rings.
                FocusRings(isShown = LocalKeyFocus.current.isShown) {
                    InvitationDialog(client.together)
                    if (isTelevision) AppMessageDialog(message)
                    if (isTogetherOpen) TogetherSheet(client, offer = offer, onDismiss = { isTogetherOpen = false })
                }
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                AppMessageBar(message, isTelevision)
                if (!isInSmallWindow) TogetherMessages(client.together)
            }
        }
    }
}

private class ShownSettings(
    var page: String?,
    var leaveTitle: String,
    var settings: SettingsModel?,
)

@Composable
private fun PhonePlayer(
    client: AnyStreamClient,
    sheet: MusicSheetState,
    player: MusicPlayer,
    state: MusicPlayerState,
    appUiModel: AppUiModel,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        MusicSheet(
            sheet = sheet,
            player = player,
            state = state,
            adding = produceAddToMusicPlaylist(client),
            onAlbumClick = { appUiModel.navigate(Routes.Album(it)) },
            onBookClick = { appUiModel.navigate(Routes.Audiobook(it)) },
        )
    }
}

/** Covers a whole row from its start without taking any of its width. */
private fun Modifier.overRow(): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, constraints.maxHeight))
        layout(0, constraints.maxHeight) { placeable.placeRelative(0, 0) }
    }

/** The blur after it is only drawn again for a new picture, and would stay where a screen was when it started to move. */
internal fun Modifier.followsMoves(source: HazeState): Modifier =
    drawWithContent {
        source.areas.forEach { it.position }
        drawContent()
    }

/** What the open player covers isn't drawn, can't be focused and isn't there for screen readers. */
@Composable
private fun Modifier.behindPlayer(sheet: MusicSheetState): Modifier =
    then(if (sheet.player.isOpen) Modifier.clearAndSetSemantics {} else Modifier)
        .drawWithContent { if (sheet.player.progress < 1f) drawContent() }
        .focusProperties { onEnter = { if (sheet.player.isOpen) cancelFocusChange() } }

@Composable
private fun Modifier.placeScreen(page: ScreenPage): Modifier {
    val sides = Modifier
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(start = page.startWidth, end = page.endMargin, bottom = page.musicHeight)
        .consumeWindowInsets(PaddingValues(bottom = page.musicHeight))
    return if (page.model.screen.fillsWindow) this else then(sides)
}

private val ScreenModel.fillsWindow: Boolean
    get() = this is VideoPlayerModel || this is PlayWhenReadyModel || this is PairingScannerScreenModel

/**
 * Screens can use Back before this does, for what is open on them.
 *
 * @param onCloseApp once the user has confirmed it on the home screen, null to leave Back to the system there.
 * @param closeHint what goes on then.
 */
@Composable
internal fun HandleBack(
    appUiModel: AppUiModel,
    isListOpen: Boolean,
    onScrollToTop: () -> Unit,
    onCloseApp: (() -> Unit)? = null,
    closeHint: String? = null,
) {
    val keyFocus = LocalKeyFocus.current
    val scope = rememberCoroutineScope()
    val screen = appUiModel.screen
    val codeScreen = (screen as? LoginScreenModel)?.takeIf { it.needsCode }
    val leadsToTabs = keyFocus.navigation != null && keyFocus.isTelevision &&
        appUiModel.screenKeys.size == 1 && !keyFocus.isNavigationFocused && !isListOpen
    // A finger doesn't need the list to have the focus, then the settings are closed at once.
    val leadsToList = isListOpen && keyFocus.isShown && !appUiModel.menu.isBelowPage && !keyFocus.isNavigationFocused
    val leavesList = isListOpen && keyFocus.isNavigationFocused && keyFocus.isShown
    val asksToClose = onCloseApp != null && screen is HomeScreenModel && !appUiModel.canGoBack
    var isClosing by rememberSaveable { mutableStateOf(false) }
    BackHandler(
        enabled = appUiModel.canGoBack || codeScreen != null || leadsToTabs || leavesList || leadsToList || asksToClose,
        onBack = {
            val isCreatingAccount = screen is SignupScreenModel && screen.isInputLocked
            when {
                codeScreen != null -> if (!codeScreen.isInputLocked) codeScreen.onCancelCode()
                leavesList -> appUiModel.menu.onLeaveSettings()
                leadsToList -> if (!keyFocus.focusNavigation()) appUiModel.goBack()
                leadsToTabs -> scope.launch { keyFocus.goBack(onScrollToTop) }
                asksToClose -> isClosing = true
                !isCreatingAccount -> appUiModel.goBack()
            }
        },
    )
    if (isClosing && onCloseApp != null) {
        QuestionDialog(
            title = "Close AnyStream?",
            text = closeHint,
            confirm = "Close",
            onDismiss = { isClosing = false },
            onConfirm = {
                isClosing = false
                onCloseApp()
            },
            isDangerous = false,
        )
    }
}

/**
 * Keeps open screens up to date while the app is visible. The server only accepts connections of users. Other devices can play
 * something here through it, so it waits until the user has shown who they are.
 */
@Composable
private fun ReceiveNotifications(client: AnyStreamClient) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(client, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            client.user.hasEntered.collectLatest { hasEntered ->
                if (!hasEntered) return@collectLatest
                client.notifications.start()
                try {
                    client.together.stayConnected()
                } finally {
                    withContext(NonCancellable) { client.notifications.stop() }
                }
            }
        }
    }
}
