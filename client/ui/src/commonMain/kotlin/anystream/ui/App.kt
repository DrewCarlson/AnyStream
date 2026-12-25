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
@file:OptIn(ExperimentalAnimationApi::class)

package anystream.ui

import androidx.compose.animation.*
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import anystream.client.AnyStreamClient
import anystream.client.PlatformCoreBindings
import anystream.di.AppGraph
import anystream.models.MediaLinkId
import anystream.models.api.Notification
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.app.AppModel
import anystream.presentation.app.AppUiModel
import anystream.presentation.audiobook.AudiobookLibraryScreenModel
import anystream.presentation.audiobook.AudiobookScreenModel
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.books.BookLibraryScreenModel
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.BookScreenModel
import anystream.presentation.books.BookSeriesScreenModel
import anystream.presentation.collection.CollectionScreenModel
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.downloads.DownloadsScreenModel
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.MusicLibraryScreenModel
import anystream.presentation.music.MusicPlaylistScreenModel
import anystream.presentation.music.MusicPlaylistsScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.music.rememberListensRemoval
import anystream.presentation.music.rememberMusicSettings
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.person.PersonScreenModel
import anystream.presentation.player.VideoPlayerModel
import anystream.presentation.player.rememberCinemaSettings
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.podcast.PodcastScreenModel
import anystream.presentation.podcast.PodcastsScreenModel
import anystream.presentation.problem.ProblemReportsScreenModel
import anystream.presentation.profile.ProfileScreenModel
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.server.ServerScreenModel
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.presentation.settings.PlaybackSettingsScreenModel
import anystream.presentation.settings.SubtitleSettingsScreenModel
import anystream.presentation.stats.StatsScreenModel
import anystream.presentation.welcome.WelcomeScreenModel
import anystream.routing.Routes
import anystream.ui.audiobook.AudiobookLibraryScreen
import anystream.ui.audiobook.AudiobookScreen
import anystream.ui.audiobook.playingChapter
import anystream.ui.books.BookLibraryScreen
import anystream.ui.books.BookReaderScreen
import anystream.ui.books.BookScreen
import anystream.ui.books.BookSeriesScreen
import anystream.ui.collection.CollectionScreen
import anystream.ui.collection.CollectionsScreen
import anystream.ui.components.BottomNavigation
import anystream.ui.components.LinkPromptDialog
import anystream.ui.components.SideNavigation
import anystream.ui.home.HomeScreen
import anystream.ui.login.LoginScreen
import anystream.ui.login.SignupScreen
import anystream.ui.login.WelcomeScreen
import anystream.ui.media.LibraryScreen
import anystream.ui.media.MediaScreen
import anystream.ui.media.ThemeMusicEffect
import anystream.ui.music.AlbumScreen
import anystream.ui.music.ArtistScreen
import anystream.ui.music.MusicBar
import anystream.ui.music.MusicLibraryScreen
import anystream.ui.music.MusicPlaylistScreen
import anystream.ui.person.PersonScreen
import anystream.ui.playlist.PlaylistScreen
import anystream.ui.playlist.PlaylistsScreen
import anystream.ui.podcast.PodcastScreen
import anystream.ui.podcast.PodcastsScreen
import anystream.ui.profile.AccountScreen
import anystream.ui.profile.DevicePairingScannerScreen
import anystream.ui.profile.DownloadsScreen
import anystream.ui.profile.HistoryScreen
import anystream.ui.profile.NewEpisodesScreen
import anystream.ui.profile.ProblemReportsScreen
import anystream.ui.profile.ProfileScreen
import anystream.ui.profile.ProfilesScreen
import anystream.ui.profile.StatsScreen
import anystream.ui.search.SearchScreen
import anystream.ui.server.ServerScreen
import anystream.ui.settings.AutomaticQualityRow
import anystream.ui.settings.HomeSettingsScreen
import anystream.ui.settings.LeaveActionRow
import anystream.ui.settings.MaxQualityRow
import anystream.ui.settings.MobileQualityRow
import anystream.ui.settings.PlaybackSettingsScreen
import anystream.ui.settings.RefreshRateRow
import anystream.ui.settings.SkipModeRow
import anystream.ui.settings.StillWatchingRow
import anystream.ui.settings.SubtitleSettingsScreen
import anystream.ui.settings.ThemeMusicRow
import anystream.ui.theme.AppTheme
import anystream.ui.together.InvitationDialog
import anystream.ui.together.PlayOffer
import anystream.ui.together.RemotePlayerBar
import anystream.ui.together.TogetherMessages
import anystream.ui.together.TogetherSheet
import anystream.ui.util.ChangedPictures
import anystream.ui.util.FocusRings
import anystream.ui.util.KeyNavigation
import anystream.ui.util.LocalBottomSpace
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.PictureChecks
import anystream.ui.util.RememberFocus
import anystream.ui.util.RevalidatingCacheStrategy
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.TV_SIDE_MARGIN
import anystream.ui.util.asImageInterceptor
import anystream.ui.util.asImageProvider
import anystream.ui.util.hasSideTabs
import anystream.ui.util.isTelevision
import anystream.ui.util.pausesWithKey
import anystream.ui.util.systemBarHeight
import anystream.ui.video.VideoPlayer
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeProgressive
import dev.chrisbanes.haze.blur.blurEffect
import dev.chrisbanes.haze.blur.materials.HazeMaterials
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import io.ktor.client.HttpClient
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.withContext

val LocalAppGraph = compositionLocalOf<AppGraph> { error("No AppGraph provided") }

@Composable
fun App(
    appGraph: AppGraph,
    appModel: AppModel,
    modifier: Modifier = Modifier,
) {
    val client = appGraph.client
    val appUiModel = appModel.appUiModel
    ReceiveNotifications(client)
    val devices by client.together.devices.collectAsState()
    val isConnected by client.together.isConnected.collectAsState()
    var isTogetherOpen by remember { mutableStateOf(false) }
    var offer by remember { mutableStateOf<PlayOffer?>(null) }
    // Not the client of the API, which pictures could hold up.
    val pictureClient by remember { lazy { HttpClient(PlatformCoreBindings.provideHttpClientEngine()) } }
    val changedPictures = remember { ChangedPictures() }
    val platformContext = LocalPlatformContext.current
    val checksScope = rememberCoroutineScope()
    val cacheStrategy = remember {
        val checks = PictureChecks(checksScope, { SingletonImageLoader.get(platformContext) }, platformContext)
        RevalidatingCacheStrategy(changed = changedPictures, onOutdated = checks::start)
    }
    LaunchedEffect(client) {
        client.notifications.notifications.filterIsInstance<Notification.MediaImageChanged>().collect { change ->
            changedPictures.add(change.metadataId)
            val pictures = SingletonImageLoader.get(platformContext).memoryCache ?: return@collect
            pictures.keys.filter { "/${change.metadataId.value}/" in it.key }.forEach(pictures::remove)
        }
    }
    setSingletonImageLoaderFactory { context ->
        ImageLoader
            .Builder(context)
            .components {
                add(client.asImageInterceptor())
                add(KtorNetworkFetcherFactory(httpClient = { pictureClient }, cacheStrategy = { cacheStrategy }))
            }.build()
    }
    val showDevices = { mediaLinkId: MediaLinkId? ->
        offer = mediaLinkId?.let { PlayOffer(it) }
        isTogetherOpen = true
    }
    val hazeState = remember { HazeState() }
    val scrollToTopRequests = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val isTelevision = isTelevision()
    val hasSideTabs = hasSideTabs
    val hasNavigationRail = hasSideTabs && appUiModel.showNavigationRail
    // The navigation rail already keeps its side free.
    val sideInsets = WindowInsets.safeDrawing.only(
        if (hasNavigationRail) WindowInsetsSides.End else WindowInsetsSides.Horizontal,
    )
    val hasBottomNavigation = appUiModel.showBottomNavigation && !hasSideTabs
    val music by appGraph.musicPlayer.state.collectAsState()
    ThemeMusicEffect(client, appUiModel.screen, hasMusic = music?.isRestored == false)
    val isWatching = appUiModel.screen is VideoPlayerModel
    val shownMusic = music.takeUnless { isWatching || appUiModel.screen is PairingScannerScreenModel }
    val barInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).union(sideInsets.only(WindowInsetsSides.Horizontal))
    LaunchedEffect(isWatching) { if (isWatching) appGraph.musicPlayer.release() }
    val onTabClick = { route: Routes ->
        if (appUiModel.showBottomNavigation && route == appUiModel.selectedRoute) {
            scrollToTopRequests.tryEmit(Unit)
        } else {
            appUiModel.onNavigateToRoot(route)
        }
        Unit
    }

    CompositionLocalProvider(
        LocalImageProvider provides client.asImageProvider(),
        LocalAppGraph provides appGraph,
    ) {
        AppTheme {
            // The style takes its tint from the theme.
            val blurStyle = HazeMaterials.ultraThin()
            val pauseMusic = appGraph.musicPlayer::togglePlaying.takeIf { isTelevision && shownMusic?.isPlaying == true }
            KeyNavigation(
                isEnabled = appUiModel.screen !is VideoPlayerModel,
                modifier = modifier.fillMaxSize().pausesWithKey(pauseMusic),
            ) {
                if (hasNavigationRail) {
                    SideNavigation(
                        selectedRoute = appUiModel.selectedRoute,
                        onRouteChange = onTabClick,
                        newEpisodesCount = appUiModel.newEpisodesCount,
                        hasServer = appUiModel.hasServerTab,
                    )
                }
                Scaffold(
                    modifier = Modifier
                        .weight(1f)
                        .focusGroup()
                        .consumeWindowInsets(WindowInsets.statusBars),
                    contentWindowInsets = ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Vertical),
                    topBar = {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .hazeEffect(hazeState) {
                                    blurEffect {
                                        style = blurStyle
                                        progressive = HazeProgressive.verticalGradient(
                                            startIntensity = 0.6f,
                                            endIntensity = 0f,
                                        )
                                    }
                                },
                        ) {
                            TopAppBar(
                                title = {},
                                colors = TopAppBarDefaults.topAppBarColors(
                                    containerColor = Color.Transparent,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(
                                        WindowInsets.statusBars
                                            .asPaddingValues()
                                            .calculateTopPadding(),
                                    ),
                            )
                        }
                    },
                    bottomBar = {
                        Column {
                            // A TV is what is controlled.
                            if (!isTelevision && (hasBottomNavigation || hasNavigationRail)) {
                                RemotePlayerBar(
                                    together = client.together,
                                    devices = devices,
                                    onOpen = { showDevices(null) },
                                    modifier = when {
                                        hasBottomNavigation -> Modifier
                                        shownMusic != null -> Modifier.windowInsetsPadding(barInsets.only(WindowInsetsSides.Horizontal))
                                        else -> Modifier.windowInsetsPadding(barInsets)
                                    },
                                )
                            }
                            shownMusic?.let {
                                MusicBar(
                                    player = appGraph.musicPlayer,
                                    state = it,
                                    onAlbumClick = { id ->
                                        if (!appUiModel.isOpen(Routes.Album(id))) appUiModel.navigate(Routes.Album(id))
                                    },
                                    onBookClick = { id ->
                                        if (!appUiModel.isOpen(Routes.Audiobook(id))) appUiModel.navigate(Routes.Audiobook(id))
                                    },
                                    modifier = when {
                                        hasBottomNavigation -> Modifier
                                        isTelevision -> Modifier.padding(end = TV_SIDE_MARGIN, bottom = TV_MARGIN)
                                        else -> Modifier.windowInsetsPadding(barInsets)
                                    },
                                )
                            }
                            AnimatedVisibility(
                                visible = hasBottomNavigation,
                                enter = slideInVertically { it } + fadeIn(),
                                exit = slideOutVertically { it } + fadeOut(),
                                label = "bottom-navigation-visibility-animation",
                            ) {
                                BottomNavigation(
                                    modifier = Modifier
                                        .hazeEffect(hazeState) { blurEffect { style = blurStyle } },
                                    selectedRoute = appUiModel.selectedRoute,
                                    onRouteChange = onTabClick,
                                    newEpisodesCount = appUiModel.newEpisodesCount,
                                    hasServer = appUiModel.hasServerTab,
                                )
                            }
                        }
                    },
                ) { insets ->
                    // Nothing can be seen behind the music.
                    val coveredHeight = if (shownMusic == null) 0.dp else insets.calculateBottomPadding()
                    // Without anything in it, the bottom bar has no height, although the one of the system is there.
                    val visibleBarHeight = if (shownMusic == null) maxOf(insets.calculateBottomPadding(), systemBarHeight()) else 0.dp
                    // Only images may be where a TV cuts off the picture.
                    val padding = PaddingValues(
                        top = insets.calculateTopPadding() + if (isTelevision) TV_MARGIN else 0.dp,
                        bottom = visibleBarHeight + if (isTelevision) TV_MARGIN else 0.dp,
                    )
                    val hasEndMargin = appUiModel.screen is HomeScreenModel || appUiModel.screen is MediaScreenModel
                    Box(
                        modifier = Modifier
                            .then(
                                when (appUiModel.screen) {
                                    // Videos and web pages can't be drawn into the layer that is recorded for blurring.
                                    is VideoPlayerModel -> Modifier

                                    is BookReaderScreenModel -> Modifier.windowInsetsPadding(sideInsets)

                                    is PairingScannerScreenModel -> Modifier.hazeSource(hazeState)

                                    else -> Modifier.hazeSource(hazeState).windowInsetsPadding(sideInsets)
                                },
                            ).padding(
                                end = if (isTelevision && hasNavigationRail && !hasEndMargin) TV_SIDE_MARGIN - 16.dp else 0.dp,
                                bottom = coveredHeight,
                            ).consumeWindowInsets(PaddingValues(bottom = coveredHeight))
                            .fillMaxSize(),
                    ) {
                        key(appUiModel.userId) {
                            KeepScreenStates(appUiModel) {
                                RememberFocus {
                                    CompositionLocalProvider(LocalBottomSpace provides padding.calculateBottomPadding()) {
                                        DisplayScreenModel(
                                            appUiModel = appUiModel,
                                            padding = padding,
                                            scrollToTopRequests = scrollToTopRequests,
                                            onShowDevices = showDevices.takeIf { isConnected },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                appUiModel.linkPrompt?.let { LinkPromptDialog(it) }
                // It can also appear over the player, which has no rings.
                FocusRings(isShown = LocalKeyFocus.current.isShown) { InvitationDialog(client.together) }
                if (isTogetherOpen) TogetherSheet(client, offer = offer, onDismiss = { isTogetherOpen = false })
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { TogetherMessages(client.together) }
        }
    }
}

private fun AppUiModel.isOpen(route: Routes): Boolean = screenKeys.last().substringAfter('/') == route.path

/** Keeps open screens up to date while the app is visible. The server only accepts connections of users. */
@Composable
private fun ReceiveNotifications(client: AnyStreamClient) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(client, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            client.user.authenticated.collectLatest { isAuthenticated ->
                if (!isAuthenticated) return@collectLatest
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

/** Open screens are where the user left them, like their scroll position, when going back. */
@Composable
internal fun KeepScreenStates(
    appUiModel: AppUiModel,
    content: @Composable () -> Unit,
) {
    val states = rememberSaveableStateHolder()
    if (appUiModel.screen is VideoPlayerModel) {
        // The next episode is a new screen, but has to continue in the same player.
        content()
    } else {
        states.SaveableStateProvider(appUiModel.screenKeys.last(), content)
    }
    SideEffect {
        (states.keys - appUiModel.screenKeys.toSet()).forEach(states::removeState)
    }
}

@Composable
private fun DisplayScreenModel(
    appUiModel: AppUiModel,
    padding: PaddingValues,
    scrollToTopRequests: Flow<Unit>,
    onShowDevices: ((MediaLinkId) -> Unit)?,
) {
    val screen = appUiModel.screen
    val musicPlayer = LocalAppGraph.current.musicPlayer
    // For screens that scroll behind the bars at the bottom.
    val topPadding = PaddingValues(top = padding.calculateTopPadding())
    val codeScreen = (screen as? LoginScreenModel)?.takeIf { it.needsCode }
    @Suppress("DEPRECATION")
    BackHandler(
        enabled = appUiModel.canGoBack || codeScreen != null,
        onBack = {
            val isCreatingAccount = screen is SignupScreenModel && screen.isInputLocked
            when {
                codeScreen != null -> if (!codeScreen.isInputLocked) codeScreen.onCancelCode()
                !isCreatingAccount -> appUiModel.goBack()
            }
        },
    )
    when (val screenModel = screen) {
        is WelcomeScreenModel -> {
            WelcomeScreen(model = screenModel)
        }

        is HomeScreenModel -> {
            // Ignore top padding to draw behind TopAppBar and statusBars
            val bottomOnlyPadding = PaddingValues(
                bottom = padding.calculateBottomPadding(),
            )
            CompositionLocalProvider(LocalBottomSpace provides 0.dp) {
                HomeScreen(
                    model = screenModel,
                    modifier = Modifier
                        .padding(bottomOnlyPadding)
                        .consumeWindowInsets(bottomOnlyPadding),
                    onMetadataClick = { metadataId ->
                        appUiModel.navigate(Routes.Details(metadataId))
                    },
                    onPlayClick = { mediaLinkId ->
                        appUiModel.navigate(Routes.Player(mediaLinkId))
                    },
                    onViewLibraryClick = { libraryId ->
                        appUiModel.navigate(Routes.Library(libraryId))
                    },
                    onAlbumClick = { appUiModel.navigate(Routes.Album(it)) },
                    onAudiobookClick = { bookId ->
                        // Its page tells what is wrong.
                        musicPlayer.continueBook(bookId, onFailure = { appUiModel.navigate(Routes.Audiobook(bookId)) })
                    },
                    onBookClick = { appUiModel.navigate(Routes.Book(it)) },
                    onSettingsClick = { appUiModel.navigate(Routes.HomeSettings) },
                    scrollToTopRequests = scrollToTopRequests,
                )
            }
        }

        is LoginScreenModel -> {
            LoginScreen(
                model = screenModel,
                onSignupClick = { appUiModel.navigate(Routes.SignUp) },
                modifier = Modifier.imePadding(),
            )
        }

        is SignupScreenModel -> {
            SignupScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .imePadding(),
                onBackClick = { appUiModel.goBack() },
            )
        }

        is ProfileScreenModel -> {
            ProfileScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(padding)
                    .consumeWindowInsets(padding),
            )
        }

        is ProfilesScreenModel -> {
            ProfilesScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBackClick = { appUiModel.goBack() },
            )
        }

        is AccountScreenModel -> {
            AccountScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBackClick = { appUiModel.goBack() },
            )
        }

        is DownloadsScreenModel -> {
            DownloadsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onPlayAudio = musicPlayer::playDownload,
                onBackClick = { appUiModel.goBack() },
            )
        }

        is HistoryScreenModel -> {
            HistoryScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { metadataId ->
                    appUiModel.navigate(Routes.Details(metadataId))
                },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is StatsScreenModel -> {
            StatsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { metadataId ->
                    appUiModel.navigate(Routes.Details(metadataId))
                },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is NewEpisodesScreenModel -> {
            NewEpisodesScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { metadataId ->
                    appUiModel.navigate(Routes.Details(metadataId))
                },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is ProblemReportsScreenModel -> {
            ProblemReportsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { metadataId ->
                    appUiModel.navigate(Routes.Details(metadataId))
                },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is ServerScreenModel -> {
            ServerScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { metadataId ->
                    appUiModel.navigate(Routes.Details(metadataId))
                },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is HomeSettingsScreenModel -> {
            HomeSettingsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBackClick = { appUiModel.goBack() },
            )
        }

        is PlaybackSettingsScreenModel -> {
            PlaybackSettingsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBackClick = { appUiModel.goBack() },
                musicSettings = rememberMusicSettings(LocalAppGraph.current.client.music),
                listensRemoval = rememberListensRemoval(LocalAppGraph.current.client.musicListens),
                cinemaSettings = rememberCinemaSettings(LocalAppGraph.current.client.cinema),
                deviceSettings = {
                    MaxQualityRow()
                    MobileQualityRow()
                    AutomaticQualityRow()
                    SkipModeRow()
                    StillWatchingRow()
                    LeaveActionRow()
                    RefreshRateRow()
                    ThemeMusicRow()
                },
            )
        }

        is SubtitleSettingsScreenModel -> {
            SubtitleSettingsScreen(
                model = screenModel,
                preferences = LocalAppGraph.current.client.playbackPreferences.subtitles,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBackClick = { appUiModel.goBack() },
            )
        }

        is MediaScreenModel -> {
            MediaScreen(
                model = screenModel,
                onPlayClick = { mediaLinkId ->
                    appUiModel.navigate(Routes.Player(mediaLinkId))
                },
                onMetadataClick = { metadataId ->
                    appUiModel.navigate(Routes.Details(metadataId))
                },
                onPersonClick = { personId -> appUiModel.navigate(Routes.Person(personId)) },
                onCollectionClick = { appUiModel.navigate(Routes.Collection(it)) },
                onBackClick = { appUiModel.goBack() },
                onShowDevices = onShowDevices,
                onSceneClick = { mediaLinkId, start -> appUiModel.navigate(Routes.Player(mediaLinkId, startAt = start)) },
            )
        }

        is PersonScreenModel -> {
            PersonScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { metadataId ->
                    appUiModel.navigate(Routes.Details(metadataId))
                },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is PlaylistsScreenModel -> {
            PlaylistsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onPlaylistClick = { appUiModel.navigate(Routes.Playlist(it)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is PlaylistScreenModel -> {
            PlaylistScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onPlayClick = { mediaLinkId, playlistId -> appUiModel.navigate(Routes.Player(mediaLinkId, playlistId)) },
                onMetadataClick = { metadataId -> appUiModel.navigate(Routes.Details(metadataId)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is PairingScannerScreenModel -> {
            DevicePairingScannerScreen(
                model = screenModel,
                // note: Don't provide modifiers consuming padding, enabling edge-to-edge display
                modifier = Modifier,
            )
        }

        is CollectionsScreenModel -> {
            CollectionsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onCollectionClick = { appUiModel.navigate(Routes.Collection(it)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is CollectionScreenModel -> {
            CollectionScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onPlayMediaClick = { appUiModel.navigate(Routes.Player(it)) },
                onMediaClick = { appUiModel.navigate(Routes.Details(it)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is LibraryScreenModel -> {
            LibraryScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { metadataId ->
                    appUiModel.navigate(Routes.Details(metadataId))
                },
                onPlayMediaClick = { mediaLinkId ->
                    appUiModel.navigate(Routes.Player(mediaLinkId))
                },
                onCollectionsClick = { appUiModel.navigate(Routes.Collections(it)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is MusicLibraryScreenModel -> {
            MusicLibraryScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onAlbumClick = { appUiModel.navigate(Routes.Album(it)) },
                onArtistClick = { appUiModel.navigate(Routes.Artist(it)) },
                onPlaylistsClick = { appUiModel.navigate(Routes.MusicPlaylists) },
                onBackClick = { appUiModel.goBack() },
                onPlay = musicPlayer::play,
            )
        }

        is MusicPlaylistsScreenModel -> {
            PlaylistsScreen(
                model = screenModel.playlists,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                title = "Music playlists",
                emptyMessage = "No playlists yet. Create one to play tracks in the order you like.",
                onPlaylistClick = { appUiModel.navigate(Routes.MusicPlaylist(it)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is MusicPlaylistScreenModel -> {
            val music by musicPlayer.state.collectAsState()
            MusicPlaylistScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                playingId = music?.queue?.current?.mediaLinkId,
                onPlay = musicPlayer::play,
                onShuffle = musicPlayer::shuffle,
                onBackClick = { appUiModel.goBack() },
            )
        }

        is AlbumScreenModel -> {
            val music by musicPlayer.state.collectAsState()
            AlbumScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                playingId = music?.queue?.current?.mediaLinkId,
                onPlay = musicPlayer::play,
                onShuffle = musicPlayer::shuffle,
                onArtistClick = { appUiModel.navigate(Routes.Artist(it)) },
                onBackClick = { appUiModel.goBack() },
                onPlayNext = musicPlayer::playNext,
                onAddToQueue = musicPlayer::addToQueue,
            )
        }

        is ArtistScreenModel -> {
            ArtistScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onAlbumClick = { appUiModel.navigate(Routes.Album(it)) },
                onBackClick = { appUiModel.goBack() },
                onPlayMix = { musicPlayer.play(it) },
            )
        }

        is AudiobookLibraryScreenModel -> {
            AudiobookLibraryScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBookClick = { appUiModel.navigate(Routes.Audiobook(it)) },
                onGroupClick = { appUiModel.navigate(Routes.AudiobookGroup(it.libraryId, it.name, it.isSeries)) },
                onPodcastsClick = { appUiModel.navigate(Routes.Podcasts) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is PodcastsScreenModel -> {
            val music by musicPlayer.state.collectAsState()
            PodcastsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                playingId = music?.book?.book?.id,
                onPodcastClick = { appUiModel.navigate(Routes.Podcast(it)) },
                onEpisodeClick = { appUiModel.navigate(Routes.Audiobook(it)) },
                onPlay = { id -> musicPlayer.continueBook(id, onFailure = { appUiModel.navigate(Routes.Audiobook(id)) }) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is PodcastScreenModel -> {
            val music by musicPlayer.state.collectAsState()
            PodcastScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                playingId = music?.book?.book?.id,
                onEpisodeClick = { appUiModel.navigate(Routes.Audiobook(it)) },
                onPlay = { id -> musicPlayer.continueBook(id, onFailure = { appUiModel.navigate(Routes.Audiobook(id)) }) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is BookLibraryScreenModel -> {
            BookLibraryScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBookClick = { appUiModel.navigate(Routes.Book(it)) },
                onSeriesClick = { libraryId, name -> appUiModel.navigate(Routes.BookSeries(libraryId, name)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is AudiobookScreenModel -> {
            val music by musicPlayer.state.collectAsState()
            val shownId = (screenModel.state as? MusicState.Loaded)?.content?.book?.id
            val playing = music?.book?.takeIf { it.book.id == shownId }
            AudiobookScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                isInPlayer = playing != null,
                playingChapter = playing?.let { musicPlayer.playingChapter(it) },
                onPlay = { book, position ->
                    if (position == null) {
                        musicPlayer.continueBook(book.book.id, onFailure = { musicPlayer.playBook(book) })
                    } else {
                        musicPlayer.playBook(book, position)
                    }
                },
                onGroupClick = { appUiModel.navigate(Routes.AudiobookGroup(it.libraryId, it.name, it.isSeries)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is BookSeriesScreenModel -> {
            BookSeriesScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBookClick = { appUiModel.navigate(Routes.Book(it)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is BookScreenModel -> {
            BookScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onReadClick = { bookId, mediaLinkId -> appUiModel.navigate(Routes.ReadBook(bookId, mediaLinkId)) },
                onSeriesClick = { libraryId, name -> appUiModel.navigate(Routes.BookSeries(libraryId, name)) },
                onBookClick = { appUiModel.navigate(Routes.Book(it)) },
                onBackClick = { appUiModel.goBack() },
            )
        }

        is BookReaderScreenModel -> {
            BookReaderScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(padding)
                    .consumeWindowInsets(padding),
                onBackClick = { appUiModel.goBack() },
            )
        }

        is SearchScreenModel -> {
            // It ends above the tabs.
            CompositionLocalProvider(LocalBottomSpace provides 0.dp) {
                SearchScreen(
                    model = screenModel,
                    modifier = Modifier
                        .padding(padding)
                        .consumeWindowInsets(padding)
                        .imePadding(),
                    onMediaClick = { metadataId ->
                        appUiModel.navigate(Routes.Details(metadataId))
                    },
                    onPlayMediaClick = { mediaLinkId ->
                        appUiModel.navigate(Routes.Player(mediaLinkId))
                    },
                    onPersonClick = { personId -> appUiModel.navigate(Routes.Person(personId)) },
                    onCollectionClick = { appUiModel.navigate(Routes.Collection(it)) },
                    onAlbumClick = { appUiModel.navigate(Routes.Album(it)) },
                    onArtistClick = { appUiModel.navigate(Routes.Artist(it)) },
                    onAudiobookClick = { appUiModel.navigate(Routes.Audiobook(it)) },
                    onPlayTrackClick = { musicPlayer.play(listOf(it)) },
                    onBookClick = { appUiModel.navigate(Routes.Book(it)) },
                    onLibraryClick = { appUiModel.navigate(Routes.Library(it)) },
                    scrollToTopRequests = scrollToTopRequests,
                )
            }
        }

        is VideoPlayerModel -> {
            VideoPlayer(
                model = screenModel,
                modifier = Modifier,
            )
        }
    }
}
