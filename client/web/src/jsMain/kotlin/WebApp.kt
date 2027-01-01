/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream

import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import anystream.client.AnyStreamClient
import anystream.client.api.AnyStreamApiCore
import anystream.client.together.TogetherClient
import anystream.client.util.attentionText
import anystream.client.util.filesLabel
import anystream.client.util.text
import anystream.components.LocalMobileNavigation
import anystream.components.LocalToaster
import anystream.components.MenuPane
import anystream.components.Navbar
import anystream.components.PAGE_CONTENT
import anystream.components.PageHeadingEffects
import anystream.components.SideMenu
import anystream.components.SkipLink
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.Toaster
import anystream.components.ToasterContainer
import anystream.components.activity.label
import anystream.components.together.ConnectDevices
import anystream.components.together.OpenGroupLinks
import anystream.di.JsAppGraph
import anystream.models.CollectionId
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.TagId
import anystream.models.UserListId
import anystream.models.api.Notification
import anystream.models.api.OperationStateView
import anystream.models.api.TvPlayback
import anystream.music.LocalMusicPlayer
import anystream.music.MusicBar
import anystream.music.MusicPlayer
import anystream.presentation.app.AppMessage
import anystream.presentation.app.AppProps
import anystream.presentation.audiobook.AudiobookScreenModel
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.books.BookAuthorScreenModel
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.BookScreenModel
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.collection.CollectionScreenModel
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.livetv.LiveTvScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.MusicPlaylistScreenModel
import anystream.presentation.music.MusicPlaylistsScreenModel
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.podcast.PodcastScreenModel
import anystream.presentation.podcast.PodcastsScreenModel
import anystream.presentation.requests.NewTitleScreenModel
import anystream.presentation.requests.RequestCounts
import anystream.presentation.requests.RequestsScreenModel
import anystream.presentation.settings.AllSettingsProps
import anystream.presentation.settings.pages.SettingsModel
import anystream.routing.Routes
import anystream.routing.WebRouter
import anystream.screens.*
import anystream.screens.PlayWhenReady
import anystream.screens.PlaylistScreen
import anystream.screens.PlaylistsScreen
import anystream.screens.PodcastScreen
import anystream.screens.PodcastsScreen
import anystream.screens.calendar.CalendarScreen
import anystream.screens.settings.GuardedRouter
import anystream.screens.settings.LastPlace
import anystream.screens.settings.LocalSettings
import anystream.screens.settings.LocalUnsavedChanges
import anystream.screens.settings.SettingsMenu
import anystream.screens.settings.SettingsPlace
import anystream.screens.settings.SettingsScreen
import anystream.screens.settings.SettingsSearchKeys
import anystream.screens.settings.StartScreen
import anystream.screens.settings.UnsavedChanges
import anystream.screens.settings.UnsavedChangesDialog
import anystream.screens.settings.filesAddress
import anystream.screens.settings.isOldAddress
import anystream.screens.settings.isSettingsPath
import anystream.screens.settings.leaveOldAddress
import anystream.screens.settings.pageKey
import anystream.screens.settings.pathParts
import anystream.state.LocalMediaImageVersions
import anystream.state.LocalRequestCounts
import anystream.state.MediaImageVersions
import anystream.util.GoogleCast
import anystream.util.authorName
import anystream.util.rememberPageVisible
import app.softwork.routingcompose.BrowserRouter
import app.softwork.routingcompose.RouteBuilder
import app.softwork.routingcompose.Router
import app.softwork.routingcompose.route
import io.ktor.http.Url
import io.ktor.http.decodeURLPart
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.flow.*
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLDivElement
import org.w3c.dom.events.Event
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

val playerMediaLinkId = MutableStateFlow<MediaLinkId?>(null)

/**
 * Asks the player to ignore the stored position and to start at [position]. Every request is a new object, so a playing video
 * starts over too.
 *
 * @param airing what is on when a channel is played.
 */
class StartOver(
    val mediaLinkId: MediaLinkId,
    val position: Duration = Duration.ZERO,
    val airing: TvPlayback? = null,
)

val playerStartOver = MutableStateFlow<StartOver?>(null)

fun tuneChannel(
    together: TogetherClient,
    playback: TvPlayback,
) {
    val id = playback.file ?: return
    // A group watches a title from its start to its end, and would get the file of every program.
    together.leaveGroup()
    playerPlaylist.value = null
    playerStartOver.value = StartOver(id, playback.position.milliseconds, playback)
    playerMediaLinkId.value = id
}

/** The channel that is on can play the same file, and would just go on. */
private fun leaveChannel() = playerStartOver.update { it?.takeIf { start -> start.airing == null } }

/** From where it was left, also when a channel plays it now. */
fun playTitle(mediaLinkId: MediaLinkId) {
    leaveChannel()
    playerMediaLinkId.value = mediaLinkId
}

fun startOver(
    mediaLinkId: MediaLinkId,
    position: Duration = Duration.ZERO,
) {
    playerPlaylist.value = null
    playerStartOver.value = StartOver(mediaLinkId, position)
    playerMediaLinkId.value = mediaLinkId
}

/** The playlist that goes on after [mediaLinkId]. */
class PlayedPlaylist(
    val mediaLinkId: MediaLinkId,
    val playlistId: UserListId,
)

val playerPlaylist = MutableStateFlow<PlayedPlaylist?>(null)

fun playFromPlaylist(
    mediaLinkId: MediaLinkId,
    playlistId: UserListId,
) {
    leaveChannel()
    playerPlaylist.value = PlayedPlaylist(mediaLinkId, playlistId)
    playerMediaLinkId.value = mediaLinkId
}

val LocalAnyStreamClient =
    compositionLocalOf<AnyStreamClient> { error("AnyStream client not provided") }

/**
 * Drives [AnyStreamClient.notifications] from the user's auth state: starts
 * the WebSocket once the user has signed in and entered their PIN, stops it on logout. Without this gate
 * the client would dial `/api/ws/notifications` while logged out and the
 * server would close each handshake, looping at the backoff floor.
 */
@Composable
private fun ManageNotificationsClient(client: AnyStreamClient) {
    val authed by client.user.hasEntered.collectAsState(
        client.user
            .signedIn()
            ?.gate
            ?.isOpen == true,
    )
    LaunchedEffect(authed) {
        if (authed) client.notifications.start() else client.notifications.stop()
    }
}

/** Lets the browser load images as the current user, it can't send the header that all other requests have. */
@Composable
private fun ShareSessionWithImages(client: AnyStreamClient) {
    LaunchedEffect(client) {
        client.images.sessionToken.collect { token ->
            val lifetime = if (token == null) "; Max-Age=0" else ""
            val security = if (window.location.protocol == "https:") "; Secure" else ""
            // Servers on other ports of the host have the same cookies.
            val name = "${AnyStreamApiCore.SESSION_KEY}-${window.location.port}"
            document.cookie = "$name=${token.orEmpty()}; Path=/api/image/; SameSite=Strict$lifetime$security"
        }
    }
}

/** Pages keep what they have loaded, so another profile starts with new ones. Also when it was chosen in another tab. */
@Composable
private fun StartOverForOtherUsers(
    client: AnyStreamClient,
    startOver: () -> Unit,
    reload: () -> Unit,
) {
    DisposableEffect(client) {
        val listener: (Event) -> Unit = { client.user.reloadSession() }
        // The PIN may have been entered in another tab.
        val onVisible: (Event) -> Unit = { if (!client.user.startGate().isOpen) client.user.reloadSession() }
        window.addEventListener("storage", listener)
        document.addEventListener("visibilitychange", onVisible)
        onDispose {
            window.removeEventListener("storage", listener)
            document.removeEventListener("visibilitychange", onVisible)
        }
    }
    LaunchedEffect(client) {
        var last = client.user.signedIn()
        client.user.signedIn.collect { next ->
            val previous = last
            last = next
            // After a logout the login leads to a new page.
            if (previous == null || next == null || next.user.id == previous.user.id) return@collect
            // Whoever is chosen at the start has opened this address.
            if (previous.gate.isOpen) startOver() else reload()
        }
    }
}

/** Tells the user when a run they started finishes with files that need attention. */
@Composable
private fun RunResultToasts(client: AnyStreamClient) {
    val toaster = LocalToaster.current
    val user by client.user.user.collectAsState(null)
    val userId = user?.id ?: return
    LaunchedEffect(userId) {
        val shown = mutableSetOf<Long>()
        val running = mutableSetOf<Long>()
        client.notifications.notifications
            .filterIsInstance<Notification.RunChanged>()
            .collect { (run) ->
                val failed = run.state == OperationStateView.Failed || run.itemsFailed > 0
                val completedAt = run.completedAt
                if (run.requestedBy != userId) return@collect
                if (completedAt == null) {
                    running += run.rootJobId
                    return@collect
                }
                if (!failed || !shown.add(run.rootJobId)) return@collect
                // It still changes while its artwork is loaded, also when the page is opened again after its end.
                val isOld = Clock.System.now() - Instant.fromEpochMilliseconds(completedAt) > 1.minutes
                if (isOld && run.rootJobId !in running) return@collect
                val folder = run.directoryId?.let { "directoryId=${it.value}" }.orEmpty()
                toaster.show(
                    "${run.kind.label()} of ${run.libraryName ?: run.targetPath} finished with problems",
                    ToastLevel.Warning,
                    when {
                        // Only the problem of the last file is known.
                        run.itemsFailed == 1 -> {
                            // A folder that couldn't be read isn't what is wrong with the file.
                            run.lastProblemCode?.takeIf { it != ProblemCode.PATH_UNAVAILABLE }?.filesLabel(1) ?: attentionText(1)
                        }

                        run.itemsFailed > 1 -> {
                            attentionText(run.itemsFailed)
                        }

                        else -> {
                            run.lastProblemCode?.text()?.title ?: run.lastError
                        }
                    },
                    ToastAction("Review files", filesAddress(folder)),
                )
            }
    }
}

/** Tells the user what is new. While something is watched, only what has to be seen in time. */
@Composable
private fun MessageToast(
    message: AppMessage?,
    isPageVisible: Boolean,
) {
    val toaster = LocalToaster.current
    val playing by playerMediaLinkId.collectAsState()
    if (message == null || !isPageVisible || (playing != null && message.onDismiss == null)) return
    LaunchedEffect(message.notice) {
        val notice = message.notice
        if (!message.wasTold()) {
            toaster.show(notice.title, detail = notice.text, action = ToastAction(message.openLabel, onClick = message.onOpen))
        }
        message.onShown()
    }
}

fun webApp(
    appGraph: JsAppGraph,
    startOver: () -> Unit = { window.location.assign("/home") },
    reload: () -> Unit = { window.location.reload() },
) = renderComposable(rootElementId = "root") {
    Div(
        attrs = {
            id("main-panel")
            classes("d-flex", "flex-column", "h-100", "w-100")
        },
    ) {
        val toaster = remember { Toaster() }
        val imageVersions = remember { MediaImageVersions() }
        imageVersions.Bind(appGraph.client)
        val musicPlayer = remember { MusicPlayer(appGraph.client) }
        ManageNotificationsClient(appGraph.client)
        ShareSessionWithImages(appGraph.client)
        StartOverForOtherUsers(appGraph.client, startOver, reload)
        LaunchedEffect(Unit) { appGraph.client.household.keepKnown() }
        CompositionLocalProvider(
            LocalAnyStreamClient provides appGraph.client,
            LocalMediaImageVersions provides imageVersions,
            LocalMusicPlayer provides musicPlayer,
        ) {
            ToasterContainer(toaster) {
                RunResultToasts(appGraph.client)
                ConnectDevices(appGraph.client)
                ContentContainer(appGraph = appGraph)
            }
        }
    }
}

@Composable
private fun ContentContainer(appGraph: JsAppGraph) {
    val changes = remember { UnsavedChanges() }
    changes.WatchBrowser()
    BrowserRouter("/") {
        val browser = Router.current
        val router = remember(browser) { GuardedRouter(browser, changes) }
        CompositionLocalProvider(LocalUnsavedChanges provides changes) {
            router.route("/") {
                StartOrContent(appGraph)
                UnsavedChangesDialog(changes)
            }
        }
    }
}

/** Nothing of the user is there before they have shown who they are. */
@Composable
private fun RouteBuilder.StartOrContent(appGraph: JsAppGraph) {
    val signedIn by appGraph.client.user.signedIn
        .collectAsState(appGraph.client.user.signedIn())
    val user = signedIn?.takeUnless { it.gate.isOpen }?.user
    val path by Router.current.getPath("/")
    when {
        user != null -> key(user.id) { StartScreen(appGraph.startScreenPresenter) }

        // Also for those who aren't signed in, so it has nothing of the other pages.
        path.substringBefore('?').trim('/') == PAIR_PAGE -> PairScreen(appGraph.pairingPresenter)

        else -> AppContent(appGraph)
    }
}

@Composable
private fun RouteBuilder.AppContent(appGraph: JsAppGraph) {
    val client = appGraph.client
    var currentRoute by remember { mutableStateOf<Routes>(Routes.Home) }
    var isWebExclusiveRoute by remember { mutableStateOf(false) }
    val isOld = leaveOldAddress()
    var requestCounts by remember { mutableStateOf(RequestCounts()) }
    ScreenContainer(appGraph, requestCounts) {
        route("home") {
            isWebExclusiveRoute = false
            noMatch { currentRoute = Routes.Home }
        }
        route("login") {
            isWebExclusiveRoute = false
            noMatch { currentRoute = Routes.Login }
        }
        route("signup") {
            isWebExclusiveRoute = false
            noMatch { currentRoute = Routes.SignUp }
        }
        route("library") {
            string { id ->
                route("collections") {
                    isWebExclusiveRoute = false
                    noMatch { currentRoute = Routes.Collections(LibraryId(id)) }
                }
                noMatch {
                    isWebExclusiveRoute = true
                    LibraryScreen(LibraryId(id))
                }
            }
            noMatch {
                isWebExclusiveRoute = true
                LibrariesPage()
            }
        }
        route("libraries") {
            noMatch { redirect("/library") }
        }
        route("collections") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Collection(CollectionId(id)) }
            noMatch { redirect("/home") }
        }
        route("downloads") {
            noMatch {
                isWebExclusiveRoute = true
                val path by Router.current.getPath("/")
                // The tabs share what they have loaded.
                DownloadsScreen(DownloadsTab.at(path))
            }
        }
        // Addresses of earlier versions, which leaveOldAddress() replaces.
        listOf("problems", "admin").forEach { old ->
            route(old) { noMatch { isWebExclusiveRoute = true } }
        }
        route("history") {
            route("stats") {
                noMatch {
                    isWebExclusiveRoute = true
                    OwnStatisticsScreen()
                }
            }
            noMatch {
                isWebExclusiveRoute = true
                HistoryScreen()
            }
        }
        route("watchlist") {
            noMatch {
                isWebExclusiveRoute = true
                WatchlistScreen()
            }
        }
        route("requests") {
            isWebExclusiveRoute = false
            noMatch { currentRoute = Routes.Requests }
        }
        route("search") {
            noMatch {
                isWebExclusiveRoute = true
                SearchScreen()
            }
        }
        route("title") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.NewTitle(id.decodeURLPart()) }
            noMatch { redirect("/search") }
        }
        route("settings") {
            // Always the same page, so that it stays while its dialogs are opened and closed.
            noMatch {
                isWebExclusiveRoute = true
                if (!isOld) SettingsScreen(appGraph.things, appGraph.policyPresenters)
            }
        }
        route("media") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Details(MetadataId(id)) }
            noMatch { redirect("/home") }
        }
        route("playlists") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Playlist(UserListId(id)) }
            noMatch { currentRoute = Routes.Playlists }
        }
        route("music") {
            route("playlists") {
                isWebExclusiveRoute = false
                string { id -> currentRoute = Routes.MusicPlaylist(UserListId(id)) }
                noMatch { currentRoute = Routes.MusicPlaylists }
            }
            noMatch { redirect("/home") }
        }
        route("album") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Album(MetadataId(id)) }
            noMatch { redirect("/home") }
        }
        route("artist") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Artist(MetadataId(id)) }
            noMatch { redirect("/home") }
        }
        route("audiobook") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Audiobook(MetadataId(id)) }
            noMatch { redirect("/home") }
        }
        route("podcasts") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Podcast(MetadataId(id)) }
            noMatch { currentRoute = Routes.Podcasts }
        }
        route("live-tv") {
            isWebExclusiveRoute = false
            noMatch { currentRoute = Routes.LiveTv }
        }
        route("new-episodes") {
            isWebExclusiveRoute = false
            noMatch { currentRoute = Routes.NewEpisodes }
        }
        route("book") {
            isWebExclusiveRoute = false
            string { id -> currentRoute = Routes.Book(MetadataId(id)) }
            noMatch { redirect("/home") }
        }
        route("author") {
            isWebExclusiveRoute = false
            noMatch {
                val address by Router.current.getPath("/")
                val name = authorName(address)
                if (name == null) redirect("/home") else currentRoute = Routes.BookAuthor(name)
            }
        }
        route("read") {
            isWebExclusiveRoute = false
            string { id ->
                string { file -> currentRoute = Routes.ReadBook(MetadataId(id), MediaLinkId(file)) }
                noMatch { currentRoute = Routes.ReadBook(MetadataId(id)) }
            }
            noMatch { redirect("/home") }
        }
        route("person") {
            string { id ->
                isWebExclusiveRoute = true
                PersonScreen(TagId(id))
            }
            noMatch { redirect("/home") }
        }
        noMatch { redirect(if (client.user.isAuthenticated()) "/home" else "/login") }

        // Otherwise the login stays alive behind these pages, with everything that was entered.
        if (isWebExclusiveRoute && Routes.isOnboardingRoute(currentRoute)) currentRoute = Routes.Home

        val launchInviteCode = remember { Url(window.location.href).parameters["inviteCode"] }
        val webRouter = WebRouter(Router.current, onTune = { tuneChannel(client.together, it) })
        val isAuthenticated by client.user.authenticated.collectAsState(client.user.isAuthenticated())
        val isPageVisible = rememberPageVisible()
        val address by Router.current.getPath("/")
        val settingsPage = if (isSettingsPath(address)) pathParts(address).getOrNull(1) else null
        val appModel = appGraph.appPresenter.model(
            AppProps(
                inviteCode = launchInviteCode,
                externalRouter = webRouter,
                externalRoute = if (isAuthenticated || Routes.isOnboardingRoute(currentRoute)) currentRoute else Routes.Login,
                isVisible = isPageVisible && !isWebExclusiveRoute,
                coveringRoute = settingsPage?.let { Routes.SettingsPage(it) }.takeIf { isPageVisible },
            ),
        )
        val newCounts = appModel.appUiModel.requestCounts
        SideEffect { requestCounts = newCounts }
        MessageToast(appModel.appUiModel.message, isPageVisible)

        if (!isWebExclusiveRoute) {
            ThemeMusicEffect(appModel.appUiModel.screen)
            when (val screenModel = appModel.appUiModel.screen) {
                is LoginScreenModel -> {
                    LoginScreen(screenModel)
                }

                is SignupScreenModel -> {
                    SignupScreen(screenModel)
                }

                is HomeScreenModel -> {
                    HomeScreen(screenModel)
                }

                is MediaScreenModel -> {
                    MediaScreen(screenModel)
                }

                is CollectionsScreenModel -> {
                    CollectionsScreen(screenModel)
                }

                is CollectionScreenModel -> {
                    CollectionScreen(screenModel)
                }

                is AlbumScreenModel -> {
                    AlbumScreen(screenModel)
                }

                is ArtistScreenModel -> {
                    ArtistScreen(screenModel)
                }

                is MusicPlaylistsScreenModel -> {
                    PlaylistsScreen(
                        model = screenModel.playlists,
                        title = "Music playlists",
                        path = Routes.MusicPlaylists.path,
                        advice = "Open an album and choose \"Add to playlist\" in a track's menu.",
                        hasBackButton = true,
                    )
                }

                is MusicPlaylistScreenModel -> {
                    MusicPlaylistScreen(screenModel)
                }

                is AudiobookScreenModel -> {
                    AudiobookScreen(screenModel)
                }

                is PodcastsScreenModel -> {
                    PodcastsScreen(screenModel)
                }

                is PodcastScreenModel -> {
                    PodcastScreen(screenModel)
                }

                is BookScreenModel -> {
                    BookScreen(screenModel)
                }

                is BookAuthorScreenModel -> {
                    BookAuthorScreen(screenModel)
                }

                is BookReaderScreenModel -> {
                    BookReaderScreen(screenModel)
                }

                is PlaylistsScreenModel -> {
                    PlaylistsScreen(screenModel)
                }

                is PlaylistScreenModel -> {
                    PlaylistScreen(screenModel)
                }

                is NewTitleScreenModel -> {
                    (currentRoute as? Routes.NewTitle)?.let { NewTitleScreen(it.remoteId, screenModel) }
                }

                is RequestsScreenModel -> {
                    RequestsScreen(screenModel)
                }

                is LiveTvScreenModel -> {
                    LiveTvScreen(screenModel)
                }

                is CalendarScreenModel -> {
                    CalendarScreen(screenModel)
                }

                else -> {}
            }
        }
    }
    val metadataId by playerMediaLinkId.collectAsState()
    metadataId?.let { PlayerScreen(it) }
    PlayWhenReady()
    MusicBar(LocalMusicPlayer.current)
}

@Composable
private fun ScreenContainer(
    appGraph: JsAppGraph,
    requestCounts: RequestCounts,
    content: ContentBuilder<HTMLDivElement>,
) {
    val client = appGraph.client
    val authRoutes = remember { listOf("/signup", "/login") }
    val isAuthenticated by client.user.authenticated.collectAsState(client.user.isAuthenticated())
    val router = Router.current
    val currentPath by router.getPath("/")
    val toaster = LocalToaster.current
    SideEffect { toaster.router = router }

    val hasMenu = authRoutes.none { currentPath.startsWith(it) }
    // What is searched and typed stays while pages of the settings change.
    val isInSettings = isAuthenticated && isSettingsPath(currentPath)
    val settings = if (isInSettings) appGraph.allSettingsPresenter.model(AllSettingsProps()) else null
    RememberLastPlace(currentPath, isInSettings, hasMenu)
    if (settings != null) {
        val usesGoogleCast = client.playbackPreferences.usesGoogleCast
        // Otherwise the player loads it.
        LaunchedEffect(usesGoogleCast) { if (!usesGoogleCast) GoogleCast.turnOff() }
    }
    if (hasMenu) SkipLink()
    CompositionLocalProvider(LocalSettings provides settings, LocalRequestCounts provides requestCounts) {
        anystream.components.ResponsiveNavigation(
            // The way to the login passes other pages, which can't load anything yet.
            hasMenu = hasMenu && isAuthenticated,
            menu = {
                MenuPane(
                    isSettings = settings != null && LocalMobileNavigation.current?.mobile != true,
                    main = { SideMenu() },
                    settings = { LastSettingsMenu(settings, currentPath) },
                )
            },
        ) {
            if (isAuthenticated && hasMenu) SettingsSearchKeys(isInSettings)
            Navbar()
            val page = pageKey(currentPath)
            Div({
                id(PAGE_CONTENT)
                classes("as-app-content", if (isInSettings) "is-in-settings" else "is-outside-settings")
                attr("role", "main")
            }) {
                PageHeadingEffects(page)
                // What is only shown differently, like with another sorting, also starts at the top.
                DisposableEffect(page, currentPath.substringAfter('?', "")) {
                    scopeElement.scrollTop = 0.0
                    onDispose { }
                }
                content()
            }
        }
    }

    SettingsPlace.Follow()
    OpenGroupLinks(client.together, currentPath)
    LaunchedEffect(isAuthenticated, currentPath) {
        if (!isAuthenticated && !authRoutes.any { currentPath.startsWith(it) }) {
            WebRouter(router).replaceStack(Routes.LOGIN_STACK)
        }
    }
}

/** For the way back out of the settings. */
@Composable
private fun RememberLastPlace(
    path: String,
    isInSettings: Boolean,
    hasMenu: Boolean,
) {
    val wasInSettings = remember { arrayOf(isInSettings) }
    if (isInSettings && !wasInSettings[0]) LastPlace.rememberTitle()
    wasInSettings[0] = isInSettings
    if (hasMenu && path != "/" && !isSettingsPath(path) && !isOldAddress(path)) LastPlace.remember(path)
}

/** It keeps what it showed until it has left the window. */
@Composable
private fun LastSettingsMenu(
    settings: SettingsModel?,
    path: String,
) {
    val last = remember { arrayOf<SettingsModel?>(null) }
    val lastPage = remember { arrayOf<String?>(null) }
    if (settings != null) {
        last[0] = settings
        lastPage[0] = pathParts(path).getOrNull(1) ?: LastPlace.page
    }
    last[0]?.let { SettingsMenu(it, lastPage[0], onLeave = {}) }
}
