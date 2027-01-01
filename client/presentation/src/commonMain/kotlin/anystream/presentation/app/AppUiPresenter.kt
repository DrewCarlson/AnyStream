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
package anystream.presentation.app

import androidx.compose.runtime.*
import anystream.client.AnyStreamClient
import anystream.client.SignOut
import anystream.client.downloads.Downloads
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.TagId
import anystream.models.UserId
import anystream.models.api.TvPlayback
import anystream.models.api.toServerAddress
import anystream.presentation.audiobook.AudiobookGroupKey
import anystream.presentation.audiobook.AudiobookLibraryScreenPresenter
import anystream.presentation.audiobook.AudiobookLibraryScreenProps
import anystream.presentation.audiobook.AudiobookScreenPresenter
import anystream.presentation.audiobook.AudiobookScreenProps
import anystream.presentation.audiobook.AudiobookSessions
import anystream.presentation.auth.AuthScreenPresenter
import anystream.presentation.auth.AuthScreenProps
import anystream.presentation.auth.AuthScreenType
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.books.BookAuthorScreenPresenter
import anystream.presentation.books.BookAuthorScreenProps
import anystream.presentation.books.BookLibraryScreenPresenter
import anystream.presentation.books.BookLibraryScreenProps
import anystream.presentation.books.BookLibrarySessions
import anystream.presentation.books.BookReaderScreenPresenter
import anystream.presentation.books.BookReaderScreenProps
import anystream.presentation.books.BookScreenPresenter
import anystream.presentation.books.BookScreenProps
import anystream.presentation.books.BookSeriesScreenPresenter
import anystream.presentation.books.BookSeriesScreenProps
import anystream.presentation.calendar.CalendarScreenPresenter
import anystream.presentation.calendar.CalendarScreenProps
import anystream.presentation.collection.CollectionScreenPresenter
import anystream.presentation.collection.CollectionScreenProps
import anystream.presentation.collection.CollectionsScreenPresenter
import anystream.presentation.collection.CollectionsScreenProps
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.downloads.SavedScreenPresenter
import anystream.presentation.downloads.SavedScreenProps
import anystream.presentation.downloads.ServerDownloadsPresenter
import anystream.presentation.downloads.ServerDownloadsProps
import anystream.presentation.history.HistoryScreenPresenter
import anystream.presentation.history.HistoryScreenProps
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.home.HomeScreenProps
import anystream.presentation.household.householdMessage
import anystream.presentation.library.LibrariesScreenPresenter
import anystream.presentation.library.LibrariesScreenProps
import anystream.presentation.library.LibraryScreenPresenter
import anystream.presentation.library.LibraryScreenProps
import anystream.presentation.library.LibrarySession
import anystream.presentation.library.LibrarySessions
import anystream.presentation.library.WatchlistScreenPresenter
import anystream.presentation.library.WatchlistScreenProps
import anystream.presentation.livetv.LiveTvScreenModel
import anystream.presentation.livetv.Television
import anystream.presentation.livetv.reminderMessage
import anystream.presentation.media.KnownTitle
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import anystream.presentation.music.AlbumScreenPresenter
import anystream.presentation.music.ArtistScreenPresenter
import anystream.presentation.music.MusicDetailsProps
import anystream.presentation.music.MusicLibraryScreenPresenter
import anystream.presentation.music.MusicLibraryScreenProps
import anystream.presentation.music.MusicLibrarySessions
import anystream.presentation.music.MusicPlaylistScreenPresenter
import anystream.presentation.music.MusicPlaylistScreenProps
import anystream.presentation.music.MusicPlaylistsScreenPresenter
import anystream.presentation.pairing.PairingScannerScreenPresenter
import anystream.presentation.pairing.PairingScannerScreenProps
import anystream.presentation.person.PersonScreenPresenter
import anystream.presentation.person.PersonScreenProps
import anystream.presentation.player.VideoPlayerModel
import anystream.presentation.playlist.PlaylistScreenPresenter
import anystream.presentation.playlist.PlaylistScreenProps
import anystream.presentation.playlist.PlaylistsScreenPresenter
import anystream.presentation.playlist.PlaylistsScreenProps
import anystream.presentation.podcast.PodcastScreenPresenter
import anystream.presentation.podcast.PodcastScreenProps
import anystream.presentation.podcast.PodcastsScreenPresenter
import anystream.presentation.podcast.PodcastsScreenProps
import anystream.presentation.problem.ProblemReportsScreenPresenter
import anystream.presentation.problem.ProblemReportsScreenProps
import anystream.presentation.profile.ProfilesScreenPresenter
import anystream.presentation.profile.ProfilesScreenProps
import anystream.presentation.requests.NewTitleScreenModel
import anystream.presentation.requests.NewTitleScreenPresenter
import anystream.presentation.requests.NewTitleScreenProps
import anystream.presentation.requests.PlayWhenReadyPresenter
import anystream.presentation.requests.PlayWhenReadyProps
import anystream.presentation.requests.RequestsScreenPresenter
import anystream.presentation.requests.RequestsScreenProps
import anystream.presentation.requests.RequestsToReviewPresenter
import anystream.presentation.requests.RequestsToReviewProps
import anystream.presentation.requests.requestCounts
import anystream.presentation.requests.requestMessage
import anystream.presentation.search.SearchScreenPresenter
import anystream.presentation.search.SearchScreenProps
import anystream.presentation.search.SearchSession
import anystream.presentation.server.OverviewPagePresenter
import anystream.presentation.server.OverviewPageProps
import anystream.presentation.server.OverviewPresenter
import anystream.presentation.server.OverviewProps
import anystream.presentation.server.PlayingDetailsPresenter
import anystream.presentation.server.PlayingDetailsProps
import anystream.presentation.settings.AllSettingsPresenter
import anystream.presentation.settings.AllSettingsProps
import anystream.presentation.settings.things.NEW_THING
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsPresenter
import anystream.presentation.settings.things.ThingsProps
import anystream.presentation.statistics.StatsPresenter
import anystream.presentation.statistics.StatsProps
import anystream.presentation.welcome.WelcomeScreenPresenter
import anystream.presentation.welcome.WelcomeScreenProps
import anystream.routing.CommonRouter
import anystream.routing.DeepLinks
import anystream.routing.OverviewPage
import anystream.routing.PlaceRequest
import anystream.routing.Routes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlin.time.Duration.Companion.milliseconds

data class AppUiProps(
    val externalRouter: CommonRouter? = null,
    val externalRoute: Routes? = null,
    val serverUrl: String? = null,
    val inviteCode: String? = null,
    val authState: AuthState,
    val savedScreens: String? = null,
    val onRequestSent: () -> Unit = {},
    val isVisible: Boolean = true,
    val coveringRoute: Routes? = null,
    /** Somebody was signed in since the app was started, so it isn't new to them. */
    val isSignedOut: Boolean = false,
)

/** Of the web client, whose pages are in the history of the browser. */
private const val MAX_KEPT_PAGES = 10

private fun LastLoaded.genreSession(genre: TagId): LibrarySession =
    librarySession ?: LibrarySession(LibraryQuery(genre = genre)).also { librarySession = it }

/** A new one each time, as every request is only shown once. */
private fun remoteLimit() = Routes.SettingsPage("network", PlaceRequest("streaming.remote_max_mbps"))

/** Beside their list the settings always have a page. */
private fun OpenScreens.stackBesideList(): List<Routes> =
    if (tab != Routes.Settings || settingsPages == null) stack else settingsPages.orEmpty().ifEmpty { listOf(lastSettingsPage) }

/** The page that the list marks for this route, which can be below it. */
private fun Routes.settingsPage(screens: OpenScreens): String =
    Routes
        .settingsPath(this)
        ?.filterIsInstance<Routes.SettingsPage>()
        ?.firstOrNull()
        ?.page
        ?: screens.lastSettingsPage.page

/** Everything of the user that stays while other screens are open. */
private class Sessions(
    client: AnyStreamClient,
    userId: UserId?,
    val changes: WatchedChanges,
    /** The guide and a channel that isn't saved yet. */
    val television: Television,
) {
    val search = SearchSession()

    /** That the page of a title has just found, so that its new page doesn't start from a spinner. */
    var storedTitle: KnownTitle? = null

    /** That was open last, for what comes above its page. */
    var openTitle: KnownTitle? = null
    val libraries = LibrarySessions(client.librarySelections, userId)
    val music = MusicLibrarySessions(client.librarySelections, userId)
    val audiobooks = AudiobookSessions()
    val books = BookLibrarySessions(client.librarySelections, userId)
}

/** Tells each [PlaceRequest] once. They are all equal, so only the object counts. */
@Stable
private class SettingsPlaces {
    private var request: PlaceRequest? = null
    private var place: SettingsPlace? = null
    private var shown by mutableStateOf<PlaceRequest?>(null, referentialEqualityPolicy())

    fun find(latest: PlaceRequest?): SettingsPlace? {
        if (latest !== request) {
            request = latest
            place = latest?.id?.let { id -> SettingsPlace(id) { shown = latest } }
        }
        return place.takeUnless { shown === latest }
    }
}

@SingleIn(AppScope::class)
@Inject
class AppUiPresenter(
    private val client: AnyStreamClient,
    private val deepLinks: DeepLinks,
    private val calendarScreenPresenter: CalendarScreenPresenter,
    private val collectionScreenPresenter: CollectionScreenPresenter,
    private val collectionsScreenPresenter: CollectionsScreenPresenter,
    private val albumScreenPresenter: AlbumScreenPresenter,
    private val artistScreenPresenter: ArtistScreenPresenter,
    private val audiobookScreenPresenter: AudiobookScreenPresenter,
    private val audiobookLibraryScreenPresenter: AudiobookLibraryScreenPresenter,
    private val bookAuthorScreenPresenter: BookAuthorScreenPresenter,
    private val bookLibraryScreenPresenter: BookLibraryScreenPresenter,
    private val bookReaderScreenPresenter: BookReaderScreenPresenter,
    private val bookScreenPresenter: BookScreenPresenter,
    private val bookSeriesScreenPresenter: BookSeriesScreenPresenter,
    private val historyScreenPresenter: HistoryScreenPresenter,
    private val homeScreenPresenter: HomeScreenPresenter,
    private val librariesScreenPresenter: LibrariesScreenPresenter,
    private val libraryScreenPresenter: LibraryScreenPresenter,
    private val authScreenPresenter: AuthScreenPresenter,
    private val mediaScreenPresenter: MediaScreenPresenter,
    private val musicLibraryScreenPresenter: MusicLibraryScreenPresenter,
    private val musicPlaylistScreenPresenter: MusicPlaylistScreenPresenter,
    private val musicPlaylistsScreenPresenter: MusicPlaylistsScreenPresenter,
    private val pairingScannerScreenPresenter: PairingScannerScreenPresenter,
    private val personScreenPresenter: PersonScreenPresenter,
    private val playingDetailsPresenter: PlayingDetailsPresenter,
    private val playlistScreenPresenter: PlaylistScreenPresenter,
    private val playlistsScreenPresenter: PlaylistsScreenPresenter,
    private val problemReportsScreenPresenter: ProblemReportsScreenPresenter,
    private val podcastScreenPresenter: PodcastScreenPresenter,
    private val podcastsScreenPresenter: PodcastsScreenPresenter,
    private val profilesScreenPresenter: ProfilesScreenPresenter,
    private val searchScreenPresenter: SearchScreenPresenter,
    private val statsPresenter: StatsPresenter,
    private val watchlistScreenPresenter: WatchlistScreenPresenter,
    private val welcomeScreenPresenter: WelcomeScreenPresenter,
    private val signOut: SignOut,
    private val allSettingsPresenter: AllSettingsPresenter,
    private val savedScreenPresenter: SavedScreenPresenter,
    private val newTitleScreenPresenter: NewTitleScreenPresenter,
    private val playWhenReadyPresenter: PlayWhenReadyPresenter,
    private val requestsScreenPresenter: RequestsScreenPresenter,
    private val requestsToReviewPresenter: RequestsToReviewPresenter,
    private val serverDownloadsPresenter: ServerDownloadsPresenter,
    private val overviewPresenter: OverviewPresenter,
    private val overviewPagePresenter: OverviewPagePresenter,
    private val things: Map<ThingKind, ThingsPresenter>,
    private val downloads: Downloads? = null,
) : Presenter<AppUiProps, AppUiModel> {
    @Composable
    override fun model(props: AppUiProps): AppUiModel {
        val internalRouter = remember {
            val saved = props.savedScreens?.let { SavedScreens.decode(it) }?.takeIf { it.userId == client.user.authedUser()?.id }
            ComposeRouter(
                when {
                    !client.user.isAuthenticated() -> OpenScreens.of(if (props.isSignedOut) Routes.LOGIN_STACK else listOf(Routes.Welcome))
                    else -> saved?.toOpenScreens() ?: OpenScreens.of(listOf(Routes.Home))
                },
            )
        }

        val router = props.externalRouter ?: internalRouter
        val screens = props.externalRoute?.let { OpenScreens.of(listOf(it)) } ?: internalRouter.screens
        // Only the apps know it, after they have measured the window.
        var isListBeside by remember { mutableStateOf(false) }
        // Not remembered, as the same page with another place is equal.
        val shownStack = if (isListBeside) screens.stackBesideList() else screens.stack
        val currentRoute = shownStack.last()
        val screenKeys = remember(screens.tab, shownStack) { shownStack.map { OpenScreens.keyOf(screens.tab, it) } }
        val openScreenKeys = remember(screens, screenKeys) { screens.keys() + screenKeys }
        val screenKey = screenKeys.last()

        // Track authentication state — redirect to Login if session lost
        LaunchedEffect(currentRoute) {
            client.user
                .authenticated
                .filter { authed ->
                    !authed && !Routes.isOnboardingRoute(currentRoute)
                }.collect {
                    router.replaceStack(Routes.LOGIN_STACK)
                }
        }

        LaunchedEffect(Unit) { client.newEpisodes.keepUnseenCount() }
        val newEpisodesCount by client.newEpisodes.unseenCount.collectAsState()
        LaunchedEffect(Unit) { client.requests.keepNews() }
        LaunchedEffect(Unit) { client.household.keepRequests() }
        LaunchedEffect(Unit) { client.tvReminders.keep() }

        // These live outside their screens so that they are still there when returning from details.
        val userId = (props.authState as? AuthState.Authed)?.user?.id
        val scope = rememberCoroutineScope()

        fun watchChannel(playback: TvPlayback) {
            val route = playback.toRoute() ?: return
            // A reminder can be about another channel than the one that plays.
            if (currentRoute is Routes.Player) router.replaceTop(route) else router.pushRoute(route)
        }
        val currentOnWatchChannel by rememberUpdatedState(::watchChannel)
        val sessions = remember(userId) {
            Sessions(
                client = client,
                userId = userId,
                changes = WatchedChanges(client, scope, onPlay = { router.pushRoute(Routes.Player(it)) }),
                television = Television(
                    api = client.liveTv,
                    scope = scope,
                    onPlay = { currentOnWatchChannel(it) },
                    onOpenTitle = { router.pushRoute(Routes.Details(it)) },
                    onPreferenceChanged = client.tvReminders::refresh,
                ),
            )
        }
        // A player tells its last position after the screen below it is back.
        LaunchedEffect(sessions) { downloads?.positionsSent?.collect { sessions.changes.reload() } }
        LaunchedEffect(sessions) {
            // A new episode that was watched isn't counted anymore.
            snapshotFlow { sessions.changes.settledRevision }.drop(1).collect { client.newEpisodes.refreshCount() }
        }

        // Returning to a screen loads it again, which would lose its place if it started from a spinner.
        val lastLoaded = remember(userId) { mutableMapOf<String, LastLoaded>() }
        SideEffect {
            if (props.externalRoute == null) {
                lastLoaded.keys.retainAll(openScreenKeys)
            } else {
                // The browser has the other pages, so the ones opened last are kept.
                lastLoaded.remove(screenKey)?.let { lastLoaded[screenKey] = it }
                while (lastLoaded.size > MAX_KEPT_PAGES) lastLoaded.remove(lastLoaded.keys.first())
            }
        }

        var linkedServer by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(userId) { if (userId != null) linkedServer = null }

        // Nothing of another user stays, but signing in has to finish.
        val screenUserId = userId.takeUnless { Routes.isOnboardingRoute(currentRoute) }
        // The same title can be open in two tabs. The pages of the login share what was entered.
        val pageKey = screenKey.takeUnless { props.externalRoute != null || Routes.isOnboardingRoute(currentRoute) }
        val requestCounts = requestCounts(client, screenUserId)
        val shownRoute = props.coveringRoute ?: currentRoute.takeIf { props.isVisible }
        // One after the other, first the one that somebody waits for.
        val householdMessage = householdMessage(client, screenUserId, shownRoute, onOpen = router::pushRoute)
        val requestMessage = requestMessage(client, screenUserId, shownRoute, onOpen = router::pushRoute)
        val latestRoute by rememberUpdatedState(currentRoute)
        val reminderMessage = reminderMessage(client, screenUserId, shownRoute) { reminder ->
            val route = latestRoute
            sessions.television.watch(
                channelId = reminder.channel.id,
                // The next episode can have started, but another page means that the user does something else.
                isWanted = { latestRoute == route || (latestRoute is Routes.Player && route is Routes.Player) },
                // Its page tells why it can't be watched.
                onFailed = { if (latestRoute != Routes.LiveTv) router.pushRoute(Routes.LiveTv) },
            )
        }
        val screen = key(screenUserId, pageKey) {
            produceScreenModel(
                props = if (linkedServer == null) props else props.copy(serverUrl = linkedServer),
                route = currentRoute,
                linkedServer = linkedServer,
                router = router,
                sessions = sessions,
                lastLoaded = lastLoaded.getOrPut(screenKey, ::LastLoaded),
                onKeepPage = { internalRouter.keepShownPage(isListBeside) },
                waitingRequests = requestCounts.waiting,
            )
        }

        SideEffect {
            when (screen) {
                is MediaScreenModel.Loaded -> {
                    sessions.openTitle = KnownTitle(screen.details.mediaId.value, screen.response, screen.earlierPictures)
                }

                is NewTitleScreenModel.Loaded -> {
                    sessions.openTitle = KnownTitle(screen.remoteId, screen.response, screen.pictures)
                }
            }
        }

        // Its search and what is typed stay while the pages of it change.
        val hasSettings = userId != null && screens.stack.any { Routes.settingsPath(it) != null }
        val settings = if (hasSettings) allSettingsPresenter.model(AllSettingsProps()) else null
        val settingsPlaces = remember { SettingsPlaces() }
        // What is typed on the page that nobody has opened must still be there when the window gets narrow.
        val hasForm = settings?.form != null
        LaunchedEffect(hasForm) { if (hasForm) internalRouter.keepShownPage(isListBeside) }

        val libraries by client.library.libraries.collectAsState()
        val settingsPages = screens.settingsPages
        val isBelowPage = isListBeside && settingsPages != null && settingsPages.size > 1
        val leavesSettings = isListBeside && settingsPages != null && !isBelowPage
        val menu = if (userId == null || props.externalRoute != null) {
            MainMenuModel(onListBeside = { isListBeside = it })
        } else {
            key(userId) { mainMenu(client, signOut, downloads, router::pushRoute, internalRouter::openSettings) }.copy(
                selected = MenuEntry.DOWNLOADS.takeIf { currentRoute == Routes.Downloads || currentRoute == Routes.RequestsToReview },
                settingsPage = if (settingsPages == null) null else currentRoute.settingsPage(screens),
                leaveTitle = screens.leaveTitle { tab -> libraries.find { it.id == tab.libraryId }?.name },
                onLeaveSettings = internalRouter::leaveSettings,
                isBelowPage = isBelowPage,
                onListBeside = { isListBeside = it },
            )
        }

        var playedId by remember(userId) { mutableStateOf<MetadataId?>(null) }
        val linkPrompt = openLinks(
            props = props,
            currentRoute = currentRoute,
            router = router,
            linkedServer = linkedServer,
            isSigningIn = (screen as? LoginScreenModel)?.isInputLocked == true || (screen as? SignupScreenModel)?.isInputLocked == true,
            onSwitchServer = { server ->
                linkedServer = server
                if (userId != null) signOut.start()
                if (currentRoute == Routes.Welcome) router.replaceStack(Routes.LOGIN_STACK)
            },
            onPlay = { id ->
                playedId = id
                // What to play can have changed, and a player that is open has to start again.
                lastLoaded.keys.removeAll { it.endsWith("/${Routes.Details(id).path}") }
            },
        )
        // The details know which file to play and where to continue.
        val linkedDetails = screen as? MediaScreenModel.Loaded
        LaunchedEffect(playedId, currentRoute, linkedDetails != null) {
            val isOpen = currentRoute == Routes.Details(playedId ?: return@LaunchedEffect)
            if (isOpen && linkedDetails == null) return@LaunchedEffect
            playedId = null
            if (isOpen) linkedDetails?.play?.let { router.pushRoute(Routes.Player(it.mediaLinkId)) }
        }

        // Another device or the group of the user wants to see it here.
        val openRequest by client.together.openRequest.collectAsState()
        // The web client has its player outside of the pages.
        val canOpen = userId != null && props.externalRoute == null && !Routes.isOnboardingRoute(currentRoute)
        LaunchedEffect(openRequest, canOpen) {
            val request = openRequest?.takeIf { canOpen } ?: return@LaunchedEffect
            val route = Routes.Player(request.mediaLinkId)
            when ((currentRoute as? Routes.Player)?.mediaLinkId) {
                null -> if (currentRoute is Routes.PlayWhenReady) router.replaceTop(route) else router.pushRoute(route)
                request.mediaLinkId -> Unit
                else -> router.replaceTop(route)
            }
            client.together.finishOpening(request)
        }

        val shortcut by deepLinks.shortcut.collectAsState()
        LaunchedEffect(shortcut, canOpen) {
            val opened = shortcut?.takeIf { canOpen } ?: return@LaunchedEffect
            internalRouter.openTab(opened.stack)
            deepLinks.finish(opened)
        }

        return AppUiModel(
            screen = screen,
            userId = screenUserId,
            showTabs = !Routes.isOnboardingRoute(currentRoute) &&
                !Routes.isPlayer(currentRoute) &&
                currentRoute !is Routes.ReadBook &&
                currentRoute !is Routes.PairingScanner,
            selectedTab = screens.tab,
            selectedLibrary = screens.library,
            screenKeys = screenKeys,
            openScreenKeys = openScreenKeys,
            onSelectTab = internalRouter::selectTab,
            navigate = router::pushRoute,
            replace = router::replaceTop,
            goBack = { if (leavesSettings) internalRouter.leaveSettings() else router.popCurrentRoute() },
            canGoBack = leavesSettings || screens.canGoBack,
            linkPrompt = linkPrompt,
            onSignInHintRead = openCodes(props, currentRoute, router),
            newEpisodesCount = newEpisodesCount,
            requestCounts = requestCounts,
            message = reminderMessage ?: householdMessage ?: requestMessage,
            settings = settings,
            menu = menu,
            settingsPlace = settingsPlaces.find((currentRoute as? Routes.SettingsPage)?.place),
            saveScreens = { SavedScreens.of(userId, screens)?.encode() },
        )
    }

    /**
     * Opens links once the user is signed in. They can come from anywhere, so using another server is up to the user.
     *
     * @param linkedServer the one from a link where the user wants to sign in.
     * @param isSigningIn then the server can't change, or it would get the session of the other one.
     */
    @Composable
    private fun openLinks(
        props: AppUiProps,
        currentRoute: Routes,
        router: CommonRouter,
        linkedServer: String?,
        isSigningIn: Boolean,
        onSwitchServer: (String) -> Unit,
        onPlay: (MetadataId) -> Unit,
    ): LinkPrompt? {
        val currentOnPlay by rememberUpdatedState(onPlay)
        val pending by deepLinks.pending.collectAsState()
        val link = pending ?: return null
        val isSignedIn = props.authState is AuthState.Authed
        val currentServer = props.serverUrl
        // It is still being read from the storage.
        if (isSignedIn && currentServer == null) return null

        val server = link.server
        if (server != null && server != currentServer?.toServerAddress()) {
            if (isSigningIn || (!isSignedIn && server == linkedServer)) return null
            val downloadCount by remember { downloads?.count ?: flowOf(0) }.collectAsState(0)
            val isSigningOut by signOut.isRunning.collectAsState()
            return LinkPrompt(
                server = server,
                currentServer = currentServer.takeIf { isSignedIn },
                onSwitchServer = { onSwitchServer(server) },
                onOpenHere = if (isSignedIn) ({ deepLinks.finish(link, next = link.copy(server = null)) }) else null,
                onDismiss = { deepLinks.finish(link) },
                downloadCount = downloadCount,
                isSigningOut = isSigningOut,
            )
        }

        // Signing in ends with its own navigation.
        val canOpen = isSignedIn && !Routes.isOnboardingRoute(currentRoute)
        LaunchedEffect(link, canOpen) {
            if (!canOpen) return@LaunchedEffect
            if (Routes.isPlayer(currentRoute)) router.popCurrentRoute()
            router.pushRoute(Routes.Details(link.metadataId))
            if (link.isPlaying) currentOnPlay(link.metadataId)
            link.groupId?.let(client.together::askToJoin)
            deepLinks.finish(link)
        }
        return null
    }

    /**
     * Opens the page that asks about another device, on top of what is open. Another link never changes the server here.
     *
     * @return see [AppUiModel.onSignInHintRead].
     */
    @Composable
    private fun openCodes(
        props: AppUiProps,
        currentRoute: Routes,
        router: CommonRouter,
    ): (() -> Unit)? {
        val pairing by deepLinks.pairing.collectAsState()
        val code = pairing ?: return null
        val canOpen = props.authState is AuthState.Authed && !Routes.isOnboardingRoute(currentRoute)
        LaunchedEffect(code, canOpen) {
            if (canOpen && !code.isOld) router.pushRoute(Routes.PairingScanner(code.text))
            if (canOpen || code.isOld) deepLinks.finish(code)
        }
        return if (props.authState is AuthState.Unauthed) ({ deepLinks.finish(code) }) else null
    }

    @Composable
    private fun produceScreenModel(
        props: AppUiProps,
        route: Routes,
        linkedServer: String?,
        router: CommonRouter,
        sessions: Sessions,
        lastLoaded: LastLoaded,
        onKeepPage: () -> Unit,
        waitingRequests: Int,
    ): ScreenModel {
        val changes = sessions.changes
        return when (route) {
            Routes.Home -> {
                homeScreenPresenter.model(
                    HomeScreenProps(
                        changes = changes,
                        lastLoaded = lastLoaded,
                        onDownloadsClicked = { router.pushRoute(Routes.Saved) },
                    ),
                )
            }

            Routes.Login,
            Routes.SignUp,
            -> {
                val authType = remember(route) { AuthScreenType.fromRoute(route) }
                authScreenPresenter.model(
                    AuthScreenProps(
                        authType = authType,
                        inviteCode = props.inviteCode,
                        serverUrl = props.serverUrl.orEmpty(),
                        linkedServer = linkedServer,
                        onAuthComplete = {
                            router.replaceStack(listOf(Routes.Home))
                        },
                    ),
                )
            }

            is Routes.Details -> {
                mediaScreenPresenter.model(
                    MediaScreenProps(
                        mediaId = route.metadataId,
                        changes = changes,
                        lastLoaded = lastLoaded,
                        onPlay = { router.pushRoute(Routes.Player(it)) },
                        onPlayFrom = { file, listId -> router.pushRoute(Routes.Player(file, listId)) },
                        onDownloadsClicked = { router.pushRoute(Routes.Saved) },
                        storedTitle = sessions.storedTitle?.takeIf { it.mediaId == route.metadataId },
                        // The web page loads its title and season on its own.
                        hasStatus = props.externalRoute == null,
                        onRequestSent = props.onRequestSent,
                        onSetUpFileNames = { router.pushRoute(Routes.SettingsPage(ThingKind.FILE_NAMES.page)) },
                    ),
                )
            }

            is Routes.Album -> {
                albumScreenPresenter.model(
                    MusicDetailsProps(route.albumId, lastLoaded, onDownloadsClicked = { router.pushRoute(Routes.Saved) }),
                )
            }

            is Routes.Artist -> {
                artistScreenPresenter.model(MusicDetailsProps(route.artistId, lastLoaded))
            }

            is Routes.Audiobook -> {
                audiobookScreenPresenter.model(
                    AudiobookScreenProps(route.bookId, lastLoaded, onDownloadsClicked = { router.pushRoute(Routes.Saved) }),
                )
            }

            is Routes.AudiobookGroup -> {
                val group = AudiobookGroupKey(route.libraryId, route.name, route.isSeries)
                audiobookLibraryScreenPresenter.model(
                    AudiobookLibraryScreenProps(route.libraryId, group, sessions.audiobooks, lastLoaded),
                )
            }

            is Routes.Book -> {
                bookScreenPresenter.model(BookScreenProps(route.bookId, lastLoaded))
            }

            is Routes.BookAuthor -> {
                bookAuthorScreenPresenter.model(BookAuthorScreenProps(route.name, lastLoaded))
            }

            is Routes.BookSeries -> {
                bookSeriesScreenPresenter.model(BookSeriesScreenProps(route.libraryId, route.name, lastLoaded))
            }

            is Routes.ReadBook -> {
                bookReaderScreenPresenter.model(BookReaderScreenProps(route.bookId, route.mediaLinkId))
            }

            is Routes.Library -> {
                libraryScreenModel(route.libraryId, router, sessions, lastLoaded, route.genre)
            }

            Routes.Libraries -> {
                librariesScreenPresenter.model(
                    LibrariesScreenProps(
                        lastLoaded = lastLoaded,
                        libraryModel = { libraryId, last -> libraryScreenModel(libraryId, router, sessions, last) },
                    ),
                )
            }

            Routes.Watchlist -> {
                watchlistScreenPresenter.model(WatchlistScreenProps(changes, lastLoaded))
            }

            is Routes.PairingScanner -> {
                pairingScannerScreenPresenter.model(
                    PairingScannerScreenProps(
                        link = route.link,
                        onPairingCompleted = router::popCurrentRoute,
                        onPairingCancelled = router::popCurrentRoute,
                    ),
                )
            }

            is Routes.Person -> {
                personScreenPresenter.model(PersonScreenProps(route.personId, changes, lastLoaded))
            }

            is Routes.Player -> {
                VideoPlayerModel(
                    mediaLinkId = route.mediaLinkId,
                    playlistId = route.playlistId,
                    downloads = downloads,
                    startAt = route.startAt,
                    airing = route.airing,
                    onTune = { playback -> playback.toRoute()?.let(router::replaceAiring) == true },
                    onClose = router::popCurrentRoute,
                    onPlayEpisode = { router.replaceTop(Routes.Player(it, route.playlistId)) },
                    onPlayOther = { router.replaceTop(Routes.Player(it)) },
                )
            }

            Routes.Playlists -> {
                playlistsScreenPresenter.model(PlaylistsScreenProps)
            }

            is Routes.Playlist -> {
                playlistScreenPresenter.model(
                    PlaylistScreenProps(
                        playlistId = route.playlistId,
                        changes = changes,
                        lastLoaded = lastLoaded,
                        onDeleted = { router.closeDeleted(route, list = Routes.Playlists) },
                    ),
                )
            }

            Routes.MusicPlaylists -> {
                musicPlaylistsScreenPresenter.model(PlaylistsScreenProps)
            }

            is Routes.MusicPlaylist -> {
                musicPlaylistScreenPresenter.model(
                    MusicPlaylistScreenProps(
                        playlistId = route.playlistId,
                        lastLoaded = lastLoaded,
                        onDeleted = { router.closeDeleted(route, list = Routes.MusicPlaylists) },
                        onDownloadsClicked = { router.pushRoute(Routes.Saved) },
                    ),
                )
            }

            Routes.Podcasts -> {
                podcastsScreenPresenter.model(
                    PodcastsScreenProps(lastLoaded, onSubscribe = { router.pushRoute(Routes.Podcast(it)) }),
                )
            }

            is Routes.Podcast -> {
                podcastScreenPresenter.model(
                    PodcastScreenProps(
                        podcastId = route.podcastId,
                        lastLoaded = lastLoaded,
                        onUnsubscribed = { router.closeDeleted(route, list = Routes.Podcasts) },
                    ),
                )
            }

            is Routes.Collections -> {
                collectionsScreenPresenter.model(CollectionsScreenProps(route.libraryId))
            }

            is Routes.Collection -> {
                collectionScreenPresenter.model(
                    CollectionScreenProps(
                        collectionId = route.collectionId,
                        changes = changes,
                        lastLoaded = lastLoaded,
                        onPlay = { mediaLinkId, listId -> router.pushRoute(Routes.Player(mediaLinkId, listId)) },
                        onDeleted = { router.closeDeleted(route) },
                    ),
                )
            }

            Routes.History -> {
                historyScreenPresenter.model(HistoryScreenProps(lastLoaded, onStatsClicked = { router.pushRoute(Routes.Stats) }))
            }

            Routes.Stats -> {
                statsModel(isServer = false, router, lastLoaded)
            }

            Routes.LiveTv -> {
                LiveTvScreenModel(sessions.television)
            }

            Routes.NewEpisodes -> {
                calendarScreenPresenter.model(CalendarScreenProps(lastLoaded, props.isVisible))
            }

            Routes.ProblemReports -> {
                problemReportsScreenPresenter.model(ProblemReportsScreenProps(lastLoaded))
            }

            Routes.Profiles -> {
                profilesScreenPresenter.model(
                    ProfilesScreenProps(
                        onSwitched = {
                            deepLinks.clear()
                            router.replaceStack(listOf(Routes.Home))
                        },
                        onManageClicked = { router.pushRoute(Routes.SettingsPage("profiles")) },
                    ),
                )
            }

            Routes.Search -> {
                searchScreenPresenter.model(
                    SearchScreenProps(
                        session = sessions.search,
                        changes = changes,
                        onOpenGenre = { libraryId, genre -> router.pushRoute(Routes.Library(libraryId, genre)) },
                    ),
                )
            }

            is Routes.PlayingDetails -> {
                playingDetailsPresenter.model(
                    PlayingDetailsProps(
                        sessionId = route.sessionId,
                        lastLoaded = lastLoaded,
                        onBack = { router.popCurrentRoute() },
                        onPlayingClicked = { router.pushRoute(Routes.PlayingDetails(it)) },
                        onRemoteLimitClicked = { router.pushRoute(remoteLimit()) },
                    ),
                )
            }

            Routes.Settings -> {
                settingsList(client, lastLoaded)
            }

            is Routes.SettingsPage -> {
                settingsPageModel(route, router, lastLoaded, onKeepPage)
            }

            is Routes.SettingsThing -> {
                things[route.kind]?.let { presenter ->
                    val model = presenter.model(
                        ThingsProps(
                            isOneForm = false,
                            openId = route.id,
                            onOpen = { router.pushRoute(route.copy(id = it)) },
                            onClose = { router.closeDeleted(route, list = Routes.SettingsPage(route.page)) },
                            lastLoaded = lastLoaded,
                        ),
                    )
                    SettingsThingScreenModel(route.page, route.kind, route.id, model)
                } ?: SettingsPageScreenModel(route.page)
            }

            Routes.Saved -> {
                savedScreenPresenter.model(
                    SavedScreenProps(
                        onPlay = { router.pushRoute(Routes.Player(it)) },
                        onSettingsClicked = { router.pushRoute(Routes.SettingsPage("device-downloads")) },
                    ),
                )
            }

            is Routes.Overview -> {
                overviewPagePresenter.model(
                    OverviewPageProps(
                        page = route.page,
                        taskId = route.taskId,
                        lastLoaded = lastLoaded,
                        onSettingClicked = { router.pushRoute(Routes.SettingsPage(it.page, PlaceRequest(it.id))) },
                        onForbidden = { router.closeDeleted(route, list = Routes.Settings) },
                    ),
                )
            }

            is Routes.NewTitle -> {
                newTitleScreenPresenter.model(
                    NewTitleScreenProps(
                        remoteId = route.remoteId,
                        lastLoaded = lastLoaded,
                        isVisible = props.isVisible,
                        // The web client has a form for all of it.
                        hasOwnDownloads = props.externalRoute != null,
                        onStored = { title ->
                            sessions.storedTitle = title
                            router.replaceTop(Routes.Details(title.mediaId))
                        },
                        onRequestSent = props.onRequestSent,
                        onSetUpFileNames = { router.pushRoute(Routes.SettingsPage(ThingKind.FILE_NAMES.page)) },
                    ),
                )
            }

            is Routes.PlayWhenReady -> {
                playWhenReadyPresenter.model(
                    PlayWhenReadyProps(
                        titleId = route.titleId,
                        isStored = route.isStored,
                        known = sessions.openTitle?.takeIf { it.id == route.titleId },
                        isVisible = props.isVisible,
                        onPlay = { router.replaceTop(Routes.Player(it)) },
                    ),
                )
            }

            Routes.Requests -> {
                requestsScreenPresenter.model(RequestsScreenProps(lastLoaded, props.isVisible, props.onRequestSent))
            }

            Routes.RequestsToReview -> {
                requestsToReviewPresenter.model(
                    RequestsToReviewProps(
                        lastLoaded = lastLoaded,
                        onShowDownload = { router.pushRoute(Routes.Downloads) },
                        onSetUpFileNames = { router.pushRoute(Routes.SettingsPage(ThingKind.FILE_NAMES.page)) },
                    ),
                )
            }

            Routes.Downloads -> {
                serverDownloadsPresenter.model(
                    ServerDownloadsProps(
                        lastLoaded = lastLoaded,
                        onSettingsClicked = { router.pushRoute(Routes.SettingsPage("downloads")) },
                        waitingRequests = waitingRequests,
                        onRequestsClicked = { router.pushRoute(Routes.RequestsToReview) },
                    ),
                )
            }

            Routes.Welcome -> {
                welcomeScreenPresenter.model(
                    WelcomeScreenProps(
                        onCtaClicked = { router.pushRoute(Routes.Login) },
                    ),
                )
            }
        }
    }

    @Composable
    private fun settingsPageModel(
        route: Routes.SettingsPage,
        router: CommonRouter,
        lastLoaded: LastLoaded,
        onKeepPage: () -> Unit,
    ): ScreenModel {
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val allowed = permissions.orEmpty()
        // Without the permission the page says so, as every other one.
        if (route.page == STATISTICS_PAGE && Permission.check(Permission.Global, allowed)) {
            return statsModel(isServer = true, router, lastLoaded)
        }
        if (route.page == OVERVIEW_PAGE && OverviewPage.allowed(allowed).isNotEmpty()) {
            return overviewPresenter.model(
                OverviewProps(
                    lastLoaded = lastLoaded,
                    onPageClicked = { router.pushRoute(Routes.Overview(it)) },
                    onTaskClicked = { router.pushRoute(Routes.Overview(OverviewPage.ACTIVITY, taskId = it)) },
                    onPlayingClicked = { router.pushRoute(Routes.PlayingDetails(it)) },
                ),
            )
        }
        var added by remember { mutableStateOf<ThingKind?>(null) }
        val models = things.filterKeys { it.page == route.page }.mapValues { (kind, presenter) ->
            key(kind) {
                presenter.model(
                    ThingsProps(
                        isOneForm = false,
                        openId = NEW_THING.takeIf { added == kind },
                        onOpen = { id ->
                            if (id == NEW_THING) {
                                onKeepPage()
                                added = kind
                            } else {
                                added = null
                                router.pushRoute(Routes.SettingsThing(route.page, kind, id))
                            }
                        },
                        onClose = { added = null },
                        lastLoaded = lastLoaded.at(kind.path),
                    ),
                )
            }
        }
        return SettingsPageScreenModel(route.page, models)
    }

    @Composable
    private fun statsModel(
        isServer: Boolean,
        router: CommonRouter,
        lastLoaded: LastLoaded,
    ): ScreenModel =
        statsPresenter.model(
            StatsProps(
                isServer = isServer,
                lastLoaded = lastLoaded,
                onOpenTitle = { router.pushRoute(Routes.Details(it)) },
                onOpenAlbum = { router.pushRoute(Routes.Album(it)) },
                onOpenAudiobook = { router.pushRoute(Routes.Audiobook(it)) },
            ),
        )

    @Composable
    private fun libraryScreenModel(
        libraryId: LibraryId,
        router: CommonRouter,
        sessions: Sessions,
        lastLoaded: LastLoaded,
        genre: TagId? = null,
    ): ScreenModel {
        val libraries by client.library.libraries.collectAsState()
        val library = libraries.firstOrNull { it.id == libraryId }
        return when (library?.mediaKind) {
            MediaKind.MUSIC -> musicLibraryScreenPresenter.model(
                MusicLibraryScreenProps(library, sessions.music[library.id], lastLoaded),
            )

            MediaKind.AUDIOBOOK -> audiobookLibraryScreenPresenter.model(
                AudiobookLibraryScreenProps(library.id, sessions = sessions.audiobooks, lastLoaded = lastLoaded),
            )

            MediaKind.BOOK -> bookLibraryScreenPresenter.model(
                BookLibraryScreenProps(library, sessions.books[library.id], lastLoaded),
            )

            else -> libraryScreenPresenter.model(
                LibraryScreenProps(
                    libraryId = libraryId,
                    changes = sessions.changes,
                    session = if (genre == null) sessions.libraries[libraryId] else lastLoaded.genreSession(genre),
                    lastLoaded = lastLoaded,
                    onPlay = { router.pushRoute(Routes.Player(it)) },
                ),
            )
        }
    }
}

/** Null for what this app can't play. */
private fun TvPlayback.toRoute(): Routes.Player? = file?.let { Routes.Player(it, startAt = position.milliseconds, airing = this) }
