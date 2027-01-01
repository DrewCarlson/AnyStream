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
package anystream.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import anystream.models.Library
import anystream.models.MediaLinkId
import anystream.models.UserPublic
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.SettingsListScreenModel
import anystream.presentation.app.SettingsPageScreenModel
import anystream.presentation.app.SettingsThingScreenModel
import anystream.presentation.audiobook.AudiobookLibraryScreenModel
import anystream.presentation.audiobook.AudiobookScreenModel
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.books.BookAuthorScreenModel
import anystream.presentation.books.BookLibraryScreenModel
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.BookScreenModel
import anystream.presentation.books.BookSeriesScreenModel
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.collection.CollectionScreenModel
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.downloads.SavedScreenModel
import anystream.presentation.downloads.ServerDownloadsScreenModel
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.library.LibrariesScreenModel
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.WatchlistScreenModel
import anystream.presentation.livetv.LiveTvScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.MusicLibraryScreenModel
import anystream.presentation.music.MusicPlaylistScreenModel
import anystream.presentation.music.MusicPlaylistsScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.person.PersonScreenModel
import anystream.presentation.player.VideoPlayerModel
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.podcast.PodcastScreenModel
import anystream.presentation.podcast.PodcastsScreenModel
import anystream.presentation.policies.PolicyEditorModel
import anystream.presentation.policies.PolicyEditorProps
import anystream.presentation.problem.ProblemReportsScreenModel
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.requests.NewTitleScreenModel
import anystream.presentation.requests.PlayWhenReadyModel
import anystream.presentation.requests.RequestsScreenModel
import anystream.presentation.requests.RequestsToReviewModel
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.server.OverviewModel
import anystream.presentation.server.OverviewPageModel
import anystream.presentation.server.PlayingDetailsModel
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.welcome.WelcomeScreenModel
import anystream.routing.Routes
import anystream.ui.audiobook.AudiobookLibraryScreen
import anystream.ui.audiobook.AudiobookScreen
import anystream.ui.audiobook.playingChapter
import anystream.ui.books.BookAuthorScreen
import anystream.ui.books.BookLibraryScreen
import anystream.ui.books.BookReaderScreen
import anystream.ui.books.BookScreen
import anystream.ui.books.BookSeriesScreen
import anystream.ui.calendar.CalendarScreen
import anystream.ui.collection.CollectionScreen
import anystream.ui.collection.CollectionsScreen
import anystream.ui.forms.LocalFormServer
import anystream.ui.forms.ThingScreen
import anystream.ui.forms.rememberFormServer
import anystream.ui.home.HomeScreen
import anystream.ui.login.LoginScreen
import anystream.ui.login.SignupScreen
import anystream.ui.login.WelcomeScreen
import anystream.ui.media.LibrariesScreen
import anystream.ui.media.LibraryScreen
import anystream.ui.media.MediaScreen
import anystream.ui.media.NewTitleScreen
import anystream.ui.media.WatchlistScreen
import anystream.ui.music.AlbumScreen
import anystream.ui.music.ArtistScreen
import anystream.ui.music.MusicLibraryScreen
import anystream.ui.music.MusicPlaylistScreen
import anystream.ui.person.PersonScreen
import anystream.ui.playlist.PlaylistScreen
import anystream.ui.playlist.PlaylistsScreen
import anystream.ui.podcast.PodcastScreen
import anystream.ui.podcast.PodcastsScreen
import anystream.ui.policies.PolicyPageState
import anystream.ui.policies.PolicyScreen
import anystream.ui.policies.rememberTitlePolicies
import anystream.ui.profile.DevicePairingScannerScreen
import anystream.ui.profile.HistoryScreen
import anystream.ui.profile.ProblemReportsScreen
import anystream.ui.profile.ProfilesScreen
import anystream.ui.requests.PlayWhenReadyScreen
import anystream.ui.requests.RequestsScreen
import anystream.ui.requests.RequestsToReviewScreen
import anystream.ui.saved.SavedScreen
import anystream.ui.search.SearchScreen
import anystream.ui.server.OverviewPageScreen
import anystream.ui.server.OverviewScreen
import anystream.ui.server.PlayingDetailsScreen
import anystream.ui.server.ServerDownloadsScreen
import anystream.ui.settings.pages.SettingsListScreen
import anystream.ui.settings.pages.SettingsPageScreen
import anystream.ui.settings.pages.rememberBackupDownload
import anystream.ui.settings.pages.rememberSettingsSlots
import anystream.ui.statistics.StatsScreen
import anystream.ui.util.LocalBottomSpace
import anystream.ui.util.LocalKeyFocus
import anystream.ui.video.VideoPlayer
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.flow.Flow

/**
 * The screen of a model, and where everything on it leads to.
 *
 * @param isBesideList whether the list of the settings is beside it, where the way back is.
 */
@Composable
internal fun AppScreen(
    appUiModel: AppUiModel,
    padding: PaddingValues,
    scrollToTopRequests: Flow<Unit>,
    onShowDevices: ((MediaLinkId) -> Unit)?,
    user: UserPublic? = null,
    isBesideList: Boolean = false,
    policyPages: PolicyPageState = remember { PolicyPageState() },
) {
    val musicPlayer = LocalAppGraph.current.musicPlayer
    // For screens that scroll behind the bars at the bottom.
    val topPadding = PaddingValues(top = padding.calculateTopPadding())
    when (val screenModel = appUiModel.screen) {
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
                    onAudiobookDetailsClick = { appUiModel.navigate(Routes.Audiobook(it)) },
                    onBookClick = { appUiModel.navigate(Routes.Book(it)) },
                    onSettingsClick = { appUiModel.navigate(Routes.SettingsPage("home")) },
                    onWatchlistClick = { appUiModel.navigate(Routes.Watchlist) },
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
                onBackClick = appUiModel.goBack,
            )
        }

        is ProfilesScreenModel -> {
            ProfilesScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
            )
        }

        is StatsPageModel -> {
            StatsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBackClick = appUiModel.goBack.takeUnless { isBesideList },
            )
        }

        is PlayingDetailsModel -> {
            PlayingDetailsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
            )
        }

        is LiveTvScreenModel -> {
            LiveTvScreen(
                model = screenModel,
                onBackClick = appUiModel.goBack,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
            )
        }

        is CalendarScreenModel -> {
            CalendarScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { metadataId ->
                    appUiModel.navigate(Routes.Details(metadataId))
                },
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
            )
        }

        is SettingsListScreenModel -> {
            appUiModel.settings?.let { settings ->
                SettingsListScreen(
                    settings = settings,
                    model = screenModel,
                    menu = appUiModel.menu,
                    user = user,
                    onOpen = appUiModel.navigate,
                    waitingRequests = appUiModel.requestCounts.waiting,
                    modifier = Modifier
                        .padding(topPadding)
                        .consumeWindowInsets(topPadding),
                )
            }
        }

        is SettingsPageScreenModel -> {
            appUiModel.settings?.let { settings ->
                SettingsPageScreen(
                    model = screenModel,
                    settings = settings,
                    onOpen = appUiModel.navigate,
                    onBackClick = appUiModel.goBack.takeUnless { isBesideList },
                    modifier = Modifier
                        .padding(topPadding)
                        .consumeWindowInsets(topPadding),
                    place = appUiModel.settingsPlace,
                    slots = rememberSettingsSlots(screenModel.page, appUiModel.navigate, policyPages),
                )
            }
        }

        is SettingsThingScreenModel -> {
            val policy = if (screenModel.kind == ThingKind.QUALITY) policyModel(screenModel.id, policyPages, appUiModel.goBack) else null
            if (policy != null && policy != PolicyEditorModel.Unsupported) {
                PolicyScreen(
                    model = policy,
                    onBackClick = appUiModel.goBack,
                    modifier = Modifier
                        .padding(topPadding)
                        .consumeWindowInsets(topPadding),
                )
                return
            }
            val client = LocalAppGraph.current.client
            val serverUrl by client.core.serverUrlFlow.collectAsState()
            val address = "settings/${screenModel.page}/${screenModel.kind.path}/${screenModel.id.encodeURLPathPart()}"
            val backups = if (screenModel.kind == ThingKind.BACKUP) rememberBackupDownload(client) else null
            CompositionLocalProvider(LocalFormServer provides rememberFormServer(client, serverUrl, address)) {
                ThingScreen(
                    model = backups?.withFeedback(screenModel.things) ?: screenModel.things,
                    modifier = Modifier
                        .padding(topPadding)
                        .consumeWindowInsets(topPadding),
                    onBackClick = appUiModel.goBack,
                    moreActions = { backups?.actionsOf(it).orEmpty() },
                )
            }
        }

        is OverviewModel -> {
            OverviewScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBackClick = appUiModel.goBack.takeUnless { isBesideList },
            )
        }

        is SavedScreenModel -> {
            SavedScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onPlayAudio = musicPlayer::playDownload,
                onBackClick = appUiModel.goBack,
            )
        }

        is ServerDownloadsScreenModel -> {
            ServerDownloadsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBackClick = appUiModel.goBack,
            )
        }

        is OverviewPageModel -> {
            OverviewPageScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { appUiModel.navigate(Routes.Details(it)) },
                onBackClick = appUiModel.goBack,
            )
        }

        is RequestsScreenModel -> {
            RequestsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onOpen = appUiModel.navigate,
                onSearchClick = { appUiModel.onSelectTab(Routes.Search) },
                onBackClick = appUiModel.goBack,
            )
        }

        is RequestsToReviewModel -> {
            RequestsToReviewScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onOpen = appUiModel.navigate,
                onBackClick = appUiModel.goBack,
            )
        }

        is NewTitleScreenModel -> {
            NewTitleScreen(
                model = screenModel,
                onRequestsClick = { appUiModel.navigate(Routes.RequestsToReview) },
                onBackClick = appUiModel.goBack,
                onPlayWhenReady = {
                    val id = (screenModel as? NewTitleScreenModel.Loaded)?.remoteId
                    if (id != null) appUiModel.navigate(Routes.PlayWhenReady(id, isStored = false))
                },
            )
        }

        is PlayWhenReadyModel -> {
            PlayWhenReadyScreen(screenModel, appUiModel.goBack)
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
                onBackClick = appUiModel.goBack,
                onShowDevices = onShowDevices,
                onSceneClick = { mediaLinkId, start -> appUiModel.navigate(Routes.Player(mediaLinkId, startAt = start)) },
                onPlayWhenReady = {
                    val id = (screenModel as? MediaScreenModel.Loaded)?.details?.mediaId
                    if (id != null) appUiModel.navigate(Routes.PlayWhenReady(id.value, isStored = true))
                },
                onRequestsClick = { appUiModel.navigate(Routes.RequestsToReview) },
                policies = rememberTitlePolicies(LocalAppGraph.current.policyPresenters, screenModel),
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
                onBackClick = appUiModel.goBack,
            )
        }

        is PlaylistsScreenModel -> {
            PlaylistsScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onPlaylistClick = { appUiModel.navigate(Routes.Playlist(it)) },
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
            )
        }

        is LibrariesScreenModel -> {
            val music by musicPlayer.state.collectAsState()
            LibrariesScreen(
                model = screenModel,
                playingId = music?.book?.book?.id,
                onOpen = appUiModel.navigate,
                scrollToTopRequests = scrollToTopRequests,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onPlayTracks = musicPlayer::play,
            )
        }

        is WatchlistScreenModel -> {
            WatchlistScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onMediaClick = { appUiModel.navigate(Routes.Details(it)) },
                onPlayMediaClick = { appUiModel.navigate(Routes.Player(it)) },
                onBackClick = appUiModel.goBack,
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
                libraries = allLibraries(),
                onSwitchLibrary = { appUiModel.replace(Routes.Library(it)) },
                onBackClick = appUiModel.goBack,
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
                libraries = allLibraries(),
                onSwitchLibrary = { appUiModel.replace(Routes.Library(it)) },
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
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
                onPlayNext = musicPlayer::playNext,
                onAddToQueue = musicPlayer::addToQueue,
                onAlbumClick = { appUiModel.navigate(Routes.Album(it)) },
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
                onPlayMix = { musicPlayer.play(it) },
            )
        }

        is AudiobookLibraryScreenModel -> {
            val music by musicPlayer.state.collectAsState()
            AudiobookLibraryScreen(
                model = screenModel,
                playingId = music?.book?.book?.id,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBookClick = { appUiModel.navigate(Routes.Audiobook(it)) },
                onGroupClick = { appUiModel.navigate(Routes.AudiobookGroup(it.libraryId, it.name, it.isSeries)) },
                onPodcastsClick = { appUiModel.navigate(Routes.Podcasts) },
                libraries = allLibraries(),
                onSwitchLibrary = { appUiModel.replace(Routes.Library(it)) },
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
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
                onBackClick = appUiModel.goBack,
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
                libraries = allLibraries(),
                onSwitchLibrary = { appUiModel.replace(Routes.Library(it)) },
                onBackClick = appUiModel.goBack,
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
                onAuthorClick = { appUiModel.navigate(Routes.BookAuthor(it)) },
                onBookClick = { appUiModel.navigate(Routes.Audiobook(it)) },
                onEbookClick = { appUiModel.navigate(Routes.Book(it)) },
                onBackClick = appUiModel.goBack,
            )
        }

        is BookSeriesScreenModel -> {
            BookSeriesScreen(
                model = screenModel,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBookClick = { appUiModel.navigate(Routes.Book(it)) },
                onBackClick = appUiModel.goBack,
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
                onAuthorClick = { appUiModel.navigate(Routes.BookAuthor(it)) },
                onAudiobookClick = { appUiModel.navigate(Routes.Audiobook(it)) },
                onBackClick = appUiModel.goBack,
            )
        }

        is BookAuthorScreenModel -> {
            val music by musicPlayer.state.collectAsState()
            BookAuthorScreen(
                model = screenModel,
                playingId = music?.book?.book?.id,
                modifier = Modifier
                    .padding(topPadding)
                    .consumeWindowInsets(topPadding),
                onBookClick = { appUiModel.navigate(Routes.Book(it)) },
                onAudiobookClick = { appUiModel.navigate(Routes.Audiobook(it)) },
                onBackClick = appUiModel.goBack,
            )
        }

        is BookReaderScreenModel -> {
            // The background of a page reaches to the edges of a TV.
            val isTelevision = LocalKeyFocus.current.isTelevision
            BookReaderScreen(
                model = screenModel,
                modifier = if (isTelevision) Modifier else Modifier.padding(padding).consumeWindowInsets(padding),
                onBackClick = appUiModel.goBack,
                contentPadding = if (isTelevision) padding else PaddingValues(),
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
                    onNewTitleClick = { appUiModel.navigate(it.route) },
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

/** What a library can be switched to. */
@Composable
private fun allLibraries(): List<Library> {
    val libraries by LocalAppGraph.current.client.library.libraries
        .collectAsState()
    return libraries
}

/** The list, which is shown next, tells what has happened. */
@Composable
private fun policyModel(
    id: String,
    pages: PolicyPageState,
    onClose: () -> Unit,
): PolicyEditorModel {
    val props = PolicyEditorProps(
        id = id,
        onDone = { message ->
            pages.tell(message)
            onClose()
        },
        drafts = pages.drafts,
    )
    return LocalAppGraph.current.policyPresenters.editor
        .model(props)
}
