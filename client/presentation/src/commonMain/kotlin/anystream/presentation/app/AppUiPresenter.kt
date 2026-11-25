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
import anystream.presentation.account.AccountScreenPresenter
import anystream.presentation.account.AccountScreenProps
import anystream.presentation.auth.AuthScreenPresenter
import anystream.presentation.auth.AuthScreenProps
import anystream.presentation.auth.AuthScreenType
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.history.HistoryScreenPresenter
import anystream.presentation.history.HistoryScreenProps
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.home.HomeScreenProps
import anystream.presentation.library.LibraryScreenPresenter
import anystream.presentation.library.LibraryScreenProps
import anystream.presentation.library.LibrarySessions
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import anystream.presentation.pairing.PairingScannerScreenPresenter
import anystream.presentation.pairing.PairingScannerScreenProps
import anystream.presentation.person.PersonScreenPresenter
import anystream.presentation.person.PersonScreenProps
import anystream.presentation.player.VideoPlayerModel
import anystream.presentation.playlist.PlaylistScreenPresenter
import anystream.presentation.playlist.PlaylistScreenProps
import anystream.presentation.playlist.PlaylistsScreenPresenter
import anystream.presentation.playlist.PlaylistsScreenProps
import anystream.presentation.profile.ProfileScreenPresenter
import anystream.presentation.profile.ProfileScreenProps
import anystream.presentation.search.SearchScreenPresenter
import anystream.presentation.search.SearchScreenProps
import anystream.presentation.search.SearchSession
import anystream.presentation.settings.PlaybackSettingsScreenPresenter
import anystream.presentation.settings.PlaybackSettingsScreenProps
import anystream.presentation.welcome.WelcomeScreenPresenter
import anystream.presentation.welcome.WelcomeScreenProps
import anystream.routing.CommonRouter
import anystream.routing.Routes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.filter

data class AppUiProps(
    val externalRouter: CommonRouter? = null,
    val externalRoute: Routes? = null,
    val serverUrl: String? = null,
    val inviteCode: String? = null,
    val authState: AuthState,
)

private val TABS = listOf(Routes.Home, Routes.Search, Routes.Profile)

@SingleIn(AppScope::class)
@Inject
class AppUiPresenter(
    private val client: AnyStreamClient,
    private val accountScreenPresenter: AccountScreenPresenter,
    private val historyScreenPresenter: HistoryScreenPresenter,
    private val homeScreenPresenter: HomeScreenPresenter,
    private val libraryScreenPresenter: LibraryScreenPresenter,
    private val authScreenPresenter: AuthScreenPresenter,
    private val mediaScreenPresenter: MediaScreenPresenter,
    private val pairingScannerScreenPresenter: PairingScannerScreenPresenter,
    private val personScreenPresenter: PersonScreenPresenter,
    private val playbackSettingsScreenPresenter: PlaybackSettingsScreenPresenter,
    private val playlistScreenPresenter: PlaylistScreenPresenter,
    private val playlistsScreenPresenter: PlaylistsScreenPresenter,
    private val profileScreenPresenter: ProfileScreenPresenter,
    private val searchScreenPresenter: SearchScreenPresenter,
    private val welcomeScreenPresenter: WelcomeScreenPresenter,
) : Presenter<AppUiProps, AppUiModel> {
    @Composable
    override fun model(props: AppUiProps): AppUiModel {
        val internalRouter = remember {
            val initialRoute = when {
                client.user.isAuthenticated() -> Routes.Home
                else -> Routes.Welcome
            }
            ComposeRouter(initialRoute)
        }

        val router = props.externalRouter ?: internalRouter
        val routes = props.externalRoute?.let(::listOf) ?: internalRouter.stack
        val currentRoute = routes.last()
        val screenKeys = routes.mapIndexed { index, route -> "$index/${route.path}" }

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

        // These live outside their screens so that they are still there when returning from details.
        val userId = (props.authState as? AuthState.Authed)?.user?.id
        val searchSession = remember(userId) { SearchSession() }
        val librarySessions = remember(userId) { LibrarySessions() }
        val scope = rememberCoroutineScope()
        val changes = remember(userId) { WatchedChanges(client, scope) }

        // Returning to a screen loads it again, which would lose its place if it started from a spinner.
        val lastLoaded = remember(userId) { mutableMapOf<String, LastLoaded>() }
        SideEffect { lastLoaded.keys.retainAll(screenKeys) }

        // Nothing of another user stays, but signing in has to finish.
        val screen = key(userId.takeUnless { Routes.isOnboardingRoute(currentRoute) }) {
            produceScreenModel(
                props = props,
                route = currentRoute,
                router = router,
                searchSession = searchSession,
                librarySessions = librarySessions,
                changes = changes,
                lastLoaded = lastLoaded.getOrPut(screenKeys.last(), ::LastLoaded),
            )
        }

        return AppUiModel(
            screen = screen,
            showBottomNavigation = currentRoute in TABS,
            showNavigationRail = !Routes.isOnboardingRoute(currentRoute) &&
                currentRoute !is Routes.Player &&
                currentRoute != Routes.PairingScanner,
            selectedRoute = routes.lastOrNull { it in TABS } ?: currentRoute,
            screenKeys = screenKeys,
            // Going back from the other tabs leads to Home.
            onNavigateToRoot = { route -> router.replaceStack(listOf(Routes.Home, route).distinct()) },
            navigate = router::pushRoute,
            goBack = router::popCurrentRoute,
        )
    }

    @Composable
    private fun produceScreenModel(
        props: AppUiProps,
        route: Routes,
        router: CommonRouter,
        searchSession: SearchSession,
        librarySessions: LibrarySessions,
        changes: WatchedChanges,
        lastLoaded: LastLoaded,
    ): ScreenModel {
        return when (route) {
            Routes.Home -> {
                homeScreenPresenter.model(HomeScreenProps(changes, lastLoaded))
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
                    ),
                )
            }

            is Routes.Library -> {
                libraryScreenPresenter.model(
                    LibraryScreenProps(route.libraryId, changes, librarySessions[route.libraryId], lastLoaded),
                )
            }

            Routes.PairingScanner -> {
                pairingScannerScreenPresenter.model(
                    PairingScannerScreenProps(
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
                    onClose = router::popCurrentRoute,
                    onPlayEpisode = { router.replaceTop(Routes.Player(it, route.playlistId)) },
                )
            }

            Routes.Playlists -> {
                playlistsScreenPresenter.model(PlaylistsScreenProps(lastLoaded))
            }

            is Routes.Playlist -> {
                playlistScreenPresenter.model(
                    PlaylistScreenProps(
                        playlistId = route.playlistId,
                        changes = changes,
                        lastLoaded = lastLoaded,
                        onDeleted = { router.replaceStack(listOf(Routes.Home, Routes.Profile, Routes.Playlists)) },
                    ),
                )
            }

            Routes.Account -> {
                accountScreenPresenter.model(AccountScreenProps)
            }

            Routes.History -> {
                historyScreenPresenter.model(HistoryScreenProps(lastLoaded))
            }

            Routes.PlaybackSettings -> {
                playbackSettingsScreenPresenter.model(PlaybackSettingsScreenProps)
            }

            Routes.Profile -> {
                profileScreenPresenter.model(
                    ProfileScreenProps(
                        onAccountClicked = { router.pushRoute(Routes.Account) },
                        onHistoryClicked = { router.pushRoute(Routes.History) },
                        onPlaylistsClicked = { router.pushRoute(Routes.Playlists) },
                        onPlaybackSettingsClicked = { router.pushRoute(Routes.PlaybackSettings) },
                        onPairDeviceClicked = { router.pushRoute(Routes.PairingScanner) },
                    ),
                )
            }

            Routes.Search -> {
                searchScreenPresenter.model(SearchScreenProps(searchSession, changes))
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
}
