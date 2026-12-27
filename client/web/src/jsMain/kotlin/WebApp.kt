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
import anystream.client.util.attentionText
import anystream.client.util.filesLabel
import anystream.client.util.text
import anystream.components.LocalToaster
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
import anystream.models.TagId
import anystream.models.UserListId
import anystream.models.api.Notification
import anystream.models.api.OperationStateView
import anystream.music.LocalMusicPlayer
import anystream.music.MusicBar
import anystream.music.MusicPlayer
import anystream.presentation.app.AppProps
import anystream.presentation.audiobook.AudiobookScreenModel
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.books.BookAuthorScreenModel
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.BookScreenModel
import anystream.presentation.collection.CollectionScreenModel
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.MusicPlaylistScreenModel
import anystream.presentation.music.MusicPlaylistsScreenModel
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.podcast.PodcastScreenModel
import anystream.presentation.podcast.PodcastsScreenModel
import anystream.routing.Routes
import anystream.routing.WebRouter
import anystream.screens.*
import anystream.screens.PlaylistScreen
import anystream.screens.PlaylistsScreen
import anystream.screens.PodcastScreen
import anystream.screens.PodcastsScreen
import anystream.screens.settings.SettingsOverview
import anystream.screens.settings.SettingsScreen
import anystream.state.LocalMediaImageVersions
import anystream.state.MediaImageVersions
import anystream.util.authorName
import app.softwork.routingcompose.BrowserRouter
import app.softwork.routingcompose.Router
import io.ktor.http.Url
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
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

val playerMediaLinkId = MutableStateFlow<MediaLinkId?>(null)

/**
 * Asks the player to ignore the stored position and to start at [position]. Every request is a new object, so a playing video
 * starts over too.
 */
class StartOver(
    val mediaLinkId: MediaLinkId,
    val position: Duration = Duration.ZERO,
)

val playerStartOver = MutableStateFlow<StartOver?>(null)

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
    playerPlaylist.value = PlayedPlaylist(mediaLinkId, playlistId)
    playerMediaLinkId.value = mediaLinkId
}

val LocalAnyStreamClient =
    compositionLocalOf<AnyStreamClient> { error("AnyStream client not provided") }

/**
 * Drives [AnyStreamClient.notifications] from the user's auth state: starts
 * the WebSocket once authenticated, stops it on logout. Without this gate
 * the client would dial `/api/ws/notifications` while logged out and the
 * server would close each handshake, looping at the backoff floor.
 */
@Composable
private fun ManageNotificationsClient(client: AnyStreamClient) {
    val authed by client.user.authenticated.collectAsState(client.user.isAuthenticated())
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
) {
    DisposableEffect(client) {
        val listener: (Event) -> Unit = { client.user.reloadSession() }
        window.addEventListener("storage", listener)
        onDispose { window.removeEventListener("storage", listener) }
    }
    LaunchedEffect(client) {
        var last = client.user.authedUser()?.id
        client.user.user.map { it?.id }.collect { next ->
            // After a logout the login leads to a new page.
            if (last != null && next != null && next != last) startOver()
            last = next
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
                val folder = run.directoryId?.let { "?directoryId=${it.value}" }.orEmpty()
                toaster.show(
                    "${run.kind.label()} of ${run.libraryName ?: run.targetPath} finished with problems",
                    ToastLevel.Warning,
                    when {
                        // Only the problem of the last file is known.
                        run.itemsFailed == 1 -> run.lastProblemCode?.filesLabel(1) ?: attentionText(1)

                        run.itemsFailed > 1 -> attentionText(run.itemsFailed)

                        else -> run.lastProblemCode?.text()?.title ?: run.lastError
                    },
                    ToastAction("Review files", "/settings/library/items$folder"),
                )
            }
    }
}

fun webApp(
    appGraph: JsAppGraph,
    startOver: () -> Unit = { window.location.assign("/home") },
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
        StartOverForOtherUsers(appGraph.client, startOver)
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
    val client = appGraph.client
    var currentRoute by remember { mutableStateOf<Routes>(Routes.Home) }
    var isWebExclusiveRoute by remember { mutableStateOf(false) }
    BrowserRouter("/") {
        ScreenContainer(client) {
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
                noMatch { redirect("/home") }
            }
            route("libraries") {
                // The navigation has all of them.
                noMatch { redirect("/home") }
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
            route("requests") {
                // The address of the downloads in earlier versions.
                noMatch { redirect("/downloads") }
            }
            route("search") {
                noMatch {
                    isWebExclusiveRoute = true
                    SearchScreen()
                }
            }
            route("settings") {
                string { subScreen ->
                    isWebExclusiveRoute = true
                    SettingsScreen(subScreen)
                }
                noMatch {
                    isWebExclusiveRoute = true
                    SettingsOverview()
                }
            }
            route("admin") {
                route("settings") {
                    noMatch { redirect("/settings/system") }
                }
                noMatch { redirect("/settings/library") }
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
            route("new-episodes") {
                isWebExclusiveRoute = false
                noMatch { currentRoute = Routes.NewEpisodes }
            }
            route("problems") {
                noMatch {
                    isWebExclusiveRoute = true
                    ProblemsScreen()
                }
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
            val webRouter = WebRouter(Router.current)
            val appModel = appGraph.appPresenter.model(
                AppProps(
                    inviteCode = launchInviteCode,
                    externalRouter = webRouter,
                    externalRoute = currentRoute,
                ),
            )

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

                    is NewEpisodesScreenModel -> {
                        NewEpisodesScreen(screenModel)
                    }

                    else -> {}
                }
            }
        }
        val metadataId by playerMediaLinkId.collectAsState()
        metadataId?.let { PlayerScreen(it) }
        MusicBar(LocalMusicPlayer.current)
    }
}

@Composable
private fun ScreenContainer(
    client: AnyStreamClient,
    content: ContentBuilder<HTMLDivElement>,
) {
    val authRoutes = remember { listOf("/signup", "/login") }
    val isAuthenticated by client.user.authenticated.collectAsState(client.user.isAuthenticated())
    val router = Router.current
    val currentPath by router.getPath("/")
    val toaster = LocalToaster.current
    SideEffect { toaster.router = router }

    val hasMenu = authRoutes.none { currentPath.startsWith(it) }
    if (hasMenu) SkipLink()
    anystream.components.ResponsiveNavigation(
        hasMenu = hasMenu,
        menu = { SideMenu() },
    ) {
        Navbar()
        Div({
            id(PAGE_CONTENT)
            classes("as-app-content")
            attr("role", "main")
        }) {
            PageHeadingEffects(currentPath.substringBefore('?'))
            DisposableEffect(currentPath) {
                scopeElement.scrollTop = 0.0
                onDispose { }
            }
            content()
        }
    }

    OpenGroupLinks(client.together, currentPath)
    LaunchedEffect(isAuthenticated, currentPath) {
        if (!isAuthenticated && !authRoutes.any { currentPath.startsWith(it) }) {
            WebRouter(router).replaceStack(Routes.LOGIN_STACK)
        }
    }
}
