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
package anystream.presentation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import anystream.client.AnyStreamClient
import anystream.client.ServerDiscovery
import anystream.client.SignOut
import anystream.client.downloads.Downloads
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.TagId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.UserMediaState
import anystream.models.UserPublic
import anystream.models.api.CurrentlyWatching
import anystream.models.api.EpisodeResponse
import anystream.models.api.HomeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MoviesResponse
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.AccountScreenPresenter
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AppUiPresenter
import anystream.presentation.app.AppUiProps
import anystream.presentation.app.AuthState
import anystream.presentation.audiobook.AudiobookLibraryScreenPresenter
import anystream.presentation.audiobook.AudiobookScreenPresenter
import anystream.presentation.auth.AuthScreenPresenter
import anystream.presentation.auth.OidcLaunchResult
import anystream.presentation.auth.OidcLauncher
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.LoginScreenPresenter
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.auth.signup.SignupScreenPresenter
import anystream.presentation.books.BookLibraryScreenPresenter
import anystream.presentation.books.BookReaderScreenPresenter
import anystream.presentation.books.BookScreenPresenter
import anystream.presentation.books.BookSeriesScreenPresenter
import anystream.presentation.collection.CollectionScreenPresenter
import anystream.presentation.collection.CollectionsScreenPresenter
import anystream.presentation.downloads.DownloadsScreenPresenter
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.history.HistoryScreenPresenter
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.library.LibrariesScreenPresenter
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.LibraryScreenPresenter
import anystream.presentation.library.WatchlistScreenPresenter
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.music.AlbumScreenPresenter
import anystream.presentation.music.ArtistScreenPresenter
import anystream.presentation.music.MusicLibraryScreenPresenter
import anystream.presentation.music.MusicPlaylistScreenPresenter
import anystream.presentation.music.MusicPlaylistsScreenPresenter
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.newepisodes.NewEpisodesScreenPresenter
import anystream.presentation.pairing.PairingScannerScreenPresenter
import anystream.presentation.person.PersonScreenModel
import anystream.presentation.person.PersonScreenPresenter
import anystream.presentation.player.VideoPlayerModel
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistScreenPresenter
import anystream.presentation.playlist.PlaylistsScreenPresenter
import anystream.presentation.podcast.PodcastScreenPresenter
import anystream.presentation.podcast.PodcastsScreenPresenter
import anystream.presentation.problem.ProblemReportsScreenModel
import anystream.presentation.problem.ProblemReportsScreenPresenter
import anystream.presentation.profile.ProfileScreenModel
import anystream.presentation.profile.ProfileScreenPresenter
import anystream.presentation.profile.ProfilesScreenPresenter
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.search.SearchScreenModel.State
import anystream.presentation.search.SearchScreenPresenter
import anystream.presentation.server.ServerScreenModel
import anystream.presentation.server.ServerScreenPresenter
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.presentation.settings.HomeSettingsScreenPresenter
import anystream.presentation.settings.PlaybackSettingsScreenModel
import anystream.presentation.settings.PlaybackSettingsScreenPresenter
import anystream.presentation.settings.SubtitleSettingsScreenModel
import anystream.presentation.stats.StatsScreenModel
import anystream.presentation.stats.StatsScreenPresenter
import anystream.presentation.welcome.WelcomeScreenPresenter
import anystream.routing.DeepLinks
import anystream.routing.Routes
import anystream.routing.ServerPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal val authed = AuthState.Authed(UserPublic(UserId("user"), "user", "User"), emptySet())

class AppUiPresenterTest :
    FunSpec({
        test("the query and results are kept when coming back from details but not for another user") {
            val server = FakeServer()
            server.bodies["/api/search"] = { results("alien") }
            server.bodies["/api/media/alien"] = { details("alien") }
            val presenter = appUiPresenter(server)
            var authState by mutableStateOf<AuthState>(authed)
            present({ presenter.model(AppUiProps(authState = authState)) }) { models ->
                models.awaitModel<AppUiModel>().onSelectTab(Routes.Search)
                val search = models.awaitModel<AppUiModel> { it.screen is SearchScreenModel }
                search.showTabs shouldBe true
                (search.screen as SearchScreenModel).onQueryChanged("alien")
                models.awaitModel<AppUiModel> { it.hasResults() }

                search.navigate(Routes.Details(MetadataId("alien")))
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }
                // It may have been watched in between.
                server.bodies["/api/search"] = { results("aliens") }
                search.goBack() shouldBe true
                val back = models.awaitModel<AppUiModel> { it.screen is SearchScreenModel }
                back.hasResults() shouldBe true
                (back.screen as SearchScreenModel).query shouldBe "alien"
                models.awaitModel<AppUiModel> { it.resultIds() == listOf("aliens") }

                authState = authed.copy(user = UserPublic(UserId("other"), "other", "Other"))
                models.awaitModel<AppUiModel> { (it.screen as? SearchScreenModel)?.query == "" }
            }
            server.searches() shouldContainExactly listOf("alien", "alien")
        }

        test("signup is reached from login and leads back to it") {
            val presenter = appUiPresenter(FakeServer(signedIn = false))
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed)) }) { models ->
                val welcome = models.awaitModel<AppUiModel>()
                welcome.navigate(Routes.Login)
                models.awaitModel<AppUiModel> { it.screen is LoginScreenModel }
                welcome.navigate(Routes.SignUp)
                models.awaitModel<AppUiModel> { it.screen is SignupScreenModel }.showTabs shouldBe false
                welcome.goBack() shouldBe true
                models.awaitModel<AppUiModel> { it.screen is LoginScreenModel }
            }
        }

        test("going back from another tab leads to home and from home nowhere") {
            val presenter = appUiPresenter(FakeServer())
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.canGoBack shouldBe false
                home.onSelectTab(Routes.Search)
                models.awaitModel<AppUiModel> { it.selectedTab == Routes.Search }
                home.onSelectTab(Routes.Profile)
                models.awaitModel<AppUiModel> { it.selectedTab == Routes.Profile }.canGoBack shouldBe true
                home.goBack() shouldBe true
                models.awaitModel<AppUiModel> { it.selectedTab == Routes.Home }.canGoBack shouldBe false
                home.goBack() shouldBe false
            }
        }

        test("the open screens are there again after the system has ended the app, but not for another user") {
            val presenter = appUiPresenter(FakeServer())
            var saved: String? = null
            val group = Routes.AudiobookGroup(LibraryId("books"), "A/B", isSeries = true)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.navigate(Routes.Details(MetadataId("show")))
                home.onSelectTab(Routes.Libraries)
                listOf(Routes.Library(LibraryId("books")), group, Routes.Player(MediaLinkId("file"))).forEach(home.navigate)
                saved = models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }.saveScreens()
            }

            fun screensOf(
                savedScreens: String?,
                server: FakeServer = FakeServer(),
            ): List<String> {
                val next = appUiPresenter(server)
                var keys = emptyList<String>()
                present({ next.model(AppUiProps(authState = authed, savedScreens = savedScreens)) }) { models ->
                    keys = models.awaitModel<AppUiModel>().screenKeys
                }
                return keys
            }
            // The player doesn't start by itself.
            screensOf(saved) shouldContainExactly listOf("libraries/libraries", "libraries/library/books", "libraries/${group.path}")
            screensOf(saved?.replace("\"user\"", "\"other\"")) shouldContainExactly listOf("home/home")
            screensOf("[]") shouldContainExactly listOf("home/home")
            screensOf(saved, FakeServer(signedIn = false)) shouldContainExactly listOf("welcome/welcome")
        }

        test("titles that are already open are returned to instead of being opened again") {
            val presenter = appUiPresenter(FakeServer())
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                val show = Routes.Details(MetadataId("show"))
                listOf(show, show, Routes.Details(MetadataId("episode")), show).forEach(home.navigate)
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel }.screenKeys shouldContainExactly
                    listOf("home/home", "home/media/show")
            }
        }

        test("a person opens on top of the title and belongs to the same tab") {
            val presenter = appUiPresenter(FakeServer())
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.navigate(Routes.Details(MetadataId("show")))
                home.navigate(Routes.Person(TagId("person")))
                val person = models.awaitModel<AppUiModel> { it.screen is PersonScreenModel }
                person.screenKeys shouldContainExactly listOf("home/home", "home/media/show", "home/person/person")
                person.selectedTab shouldBe Routes.Home
                person.showTabs shouldBe true
            }
        }

        test("the settings belong to the profile tab and the player hides all tabs") {
            val presenter = appUiPresenter(FakeServer())
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                models.awaitModel<AppUiModel>().onSelectTab(Routes.Profile)
                val profile = models.awaitModel<AppUiModel> { it.screen is ProfileScreenModel }
                (profile.screen as ProfileScreenModel).serverUrl shouldBe "https://test.local"
                (profile.screen as ProfileScreenModel).onAccountClicked()
                val account = models.awaitModel<AppUiModel> { it.screen is AccountScreenModel }
                account.selectedTab shouldBe Routes.Profile
                account.goBack()
                profile.navigate(Routes.History)
                val history = models.awaitModel<AppUiModel> { it.screen is HistoryScreenModel }
                history.selectedTab shouldBe Routes.Profile
                (history.screen as HistoryScreenModel).onStatsClicked()
                val stats = models.awaitModel<AppUiModel> { it.screen is StatsScreenModel }
                stats.selectedTab shouldBe Routes.Profile
                stats.goBack()
                models.awaitModel<AppUiModel> { it.screen is HistoryScreenModel }.goBack()
                (profile.screen as ProfileScreenModel).onNewEpisodesClicked()
                models.awaitModel<AppUiModel> { it.screen is NewEpisodesScreenModel }.goBack()
                (profile.screen as ProfileScreenModel).onProblemReportsClicked()
                models.awaitModel<AppUiModel> { it.screen is ProblemReportsScreenModel }.goBack()
                (profile.screen as ProfileScreenModel).onHomeSettingsClicked()
                models.awaitModel<AppUiModel> { it.screen is HomeSettingsScreenModel }.goBack()
                (profile.screen as ProfileScreenModel).onSubtitleSettingsClicked()
                val subtitles = models.awaitModel<AppUiModel> { it.screen is SubtitleSettingsScreenModel }
                subtitles.selectedTab shouldBe Routes.Profile
                subtitles.goBack()
                (profile.screen as ProfileScreenModel).onPlaybackSettingsClicked()
                val settings = models.awaitModel<AppUiModel> { it.screen is PlaybackSettingsScreenModel }
                settings.selectedTab shouldBe Routes.Profile
                settings.showTabs shouldBe true

                settings.navigate(Routes.Player(MediaLinkId("file")))
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }.showTabs shouldBe false
            }
        }

        test("the server is only there for those who manage it") {
            val server = FakeServer()
            val presenter = appUiPresenter(server)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                models.awaitModel<AppUiModel>().onSelectTab(Routes.Profile)
                val profile = models.awaitModel<AppUiModel> { it.screen is ProfileScreenModel }
                (profile.screen as ProfileScreenModel).onServerClicked.shouldBeNull()
                server.session.writePermissions(setOf(Permission.ViewCollection, Permission.ManageCollection))
                val manager = models.awaitModel<AppUiModel> { (it.screen as? ProfileScreenModel)?.onServerClicked != null }
                (manager.screen as ProfileScreenModel).onServerClicked.shouldNotBeNull()()
                val overview = models.awaitModel<AppUiModel> { it.screen is ServerScreenModel.Overview }
                overview.selectedTab shouldBe Routes.Profile
                overview.showTabs shouldBe true
                (overview.screen as ServerScreenModel.Overview).onPageClicked(ServerPage.LIBRARIES)
                val libraries = models.awaitModel<AppUiModel> { it.screen is ServerScreenModel.Libraries }
                libraries.selectedTab shouldBe Routes.Profile
                libraries.goBack()
                models.awaitModel<AppUiModel> { it.screen is ServerScreenModel.Overview }
            }
        }

        test("every tab keeps its pages and what they have loaded, until they are closed") {
            val server = FakeServer()
            server.bodies["/api/home"] = { home("old") }
            server.bodies["/api/media/old"] = { details("old") }
            val presenter = appUiPresenter(server)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel> { it.homeShows() == listOf("old") }
                home.navigate(Routes.Details(MetadataId("old")))
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }

                home.onSelectTab(Routes.Search)
                val search = models.awaitModel<AppUiModel> { it.screen is SearchScreenModel }
                search.openScreenKeys shouldBe setOf("home/home", "home/media/old", "search/search")
                server.bodies["/api/media/old"] = { CompletableDeferred<String>().await() }
                home.onSelectTab(Routes.Home)
                val details = models.awaitModel<AppUiModel> { it.screen is MediaScreenModel }
                (details.screen is MediaScreenModel.Loaded) shouldBe true
                details.selectedTab shouldBe Routes.Home

                // A second time leads to the first page of the tab.
                home.onSelectTab(Routes.Home)
                models.awaitModel<AppUiModel> { it.screen is HomeScreenModel }.screenKeys shouldContainExactly listOf("home/home")
                home.navigate(Routes.Details(MetadataId("old")))
                (models.awaitModel<AppUiModel> { it.screen is MediaScreenModel }.screen is MediaScreenModel.Loading) shouldBe true
            }
        }

        test("a genre from the search leaves the library in its tab as it is") {
            val library = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
            val server = FakeServer(stored = listOf(library))
            server.libraries = listOf(library)
            server.bodies["/api/library/movies"] = {
                json.encodeToString(MoviesResponse(emptyList(), emptyMap(), total = 0, offset = 0, limit = 0, userStates = emptyMap()))
            }
            val client = server.client()
            val presenter = appUiPresenter(server, client)
            val genre = LibraryQuery(genre = TagId("horror"))
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                fun AppUiModel.query() = (screen as? LibraryScreenModel.Loaded)?.loadedQuery
                val home = models.awaitModel<AppUiModel>()
                home.onSelectTab(Routes.Search)
                val search = models.awaitModel<AppUiModel> { it.screen is SearchScreenModel }.screen as SearchScreenModel
                search.onGenreClicked(library.id, TagId("horror"))
                models.awaitModel<AppUiModel> { it.query() == genre }

                home.onSelectTab(Routes.Libraries)
                home.navigate(Routes.Library(library.id))
                models.awaitModel<AppUiModel> { it.query() == LibraryQuery() }
                home.onSelectTab(Routes.Search)
                models.awaitModel<AppUiModel> { it.query() == genre }
            }
            client.librarySelections.find(UserId("user"), library.id).query shouldBe LibraryQuery()
        }

        test("the player continues with the playlist it was opened from") {
            val presenter = appUiPresenter(FakeServer())
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.onSelectTab(Routes.Profile)
                home.navigate(Routes.Playlists)
                home.navigate(Routes.Playlist(UserListId("list")))
                models.awaitModel<AppUiModel> { it.screen is PlaylistScreenModel }.selectedTab shouldBe Routes.Profile
                home.navigate(Routes.Player(MediaLinkId("first"), UserListId("list")))
                val player = models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }.screen as VideoPlayerModel
                player.onPlayEpisode(MediaLinkId("second"))
                val next = models.awaitModel<AppUiModel> { (it.screen as? VideoPlayerModel)?.mediaLinkId == MediaLinkId("second") }
                (next.screen as VideoPlayerModel).playlistId shouldBe UserListId("list")
                next.goBack()
                models.awaitModel<AppUiModel> { it.screen is PlaylistScreenModel }
            }
        }

        test("returning to home shows what was loaded until it is loaded again") {
            val server = FakeServer()
            server.bodies["/api/home"] = { home("old") }
            val presenter = appUiPresenter(server)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel> { it.homeShows() == listOf("old") }
                home.navigate(Routes.Details(MetadataId("old")))
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel }

                val reloaded = CompletableDeferred<String>()
                server.bodies["/api/home"] = { reloaded.await() }
                home.goBack()
                models.awaitModel<AppUiModel> { it.screen is HomeScreenModel }.homeShows() shouldBe listOf("old")
                reloaded.complete(home("new"))
                models.awaitModel<AppUiModel> { it.homeShows() == listOf("new") }
            }
        }

        test("returning to a page of the web client shows what was loaded") {
            val server = FakeServer()
            server.bodies["/api/home"] = { home("old") }
            val presenter = appUiPresenter(server)
            var route by mutableStateOf<Routes>(Routes.Home)
            present({ presenter.model(AppUiProps(authState = authed, externalRoute = route)) }) { models ->
                models.awaitModel<AppUiModel> { it.homeShows() == listOf("old") }
                Snapshot.withMutableSnapshot { route = Routes.Details(MetadataId("old")) }
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel }

                val reloaded = CompletableDeferred<String>()
                server.bodies["/api/home"] = { reloaded.await() }
                Snapshot.withMutableSnapshot { route = Routes.Home }
                models.awaitModel<AppUiModel> { it.screen is HomeScreenModel }.homeShows() shouldBe listOf("old")
                reloaded.complete(home("new"))
                models.awaitModel<AppUiModel> { it.homeShows() == listOf("new") }
            }
        }

        test("titles can be changed and started over while they are loaded again") {
            val server = FakeServer()
            val first = episode(1, 1)

            fun title(isWatched: Boolean) =
                json.encodeToString<MediaLookupResponse>(
                    EpisodeResponse(
                        episode = first,
                        show = show("show"),
                        mediaLinks = listOf(link(first)),
                        playbackState = watched(first, 10.minutes).takeUnless { isWatched },
                        userStates = mapOf(first.id to if (isWatched) watchedState else UserMediaState(progress = .25f)),
                    ),
                )
            server.bodies["/api/media/s1e1"] = { title(false) }
            server.bodies["/api/media/s1e1/watched"] = { "" }
            val presenter = appUiPresenter(server)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.navigate(Routes.Details(first.id))
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }
                home.navigate(Routes.Player(link(first).id))
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }

                val reloaded = CompletableDeferred<String>()
                server.bodies["/api/media/s1e1"] = { reloaded.await() }
                home.goBack()
                val cached = models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }.screen as MediaScreenModel.Loaded
                cached.onStartOver.shouldNotBeNull()()
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }

                home.goBack()
                val again = models.awaitModel<AppUiModel> { it.screen is MediaScreenModel.Loaded }.screen as MediaScreenModel.Loaded
                again.onSetWatched.shouldNotBeNull()(first.id, true)
                models.awaitModel<AppUiModel> { (it.screen as? MediaScreenModel.Loaded)?.isWatched == true }

                server.bodies.remove("/api/media/s1e1/watched")
                again.onSetWatched.shouldNotBeNull()(first.id, false)
                models.awaitModel<AppUiModel> { (it.screen as? MediaScreenModel.Loaded)?.feedback != null }
                reloaded.complete(title(true))
                models.awaitModel<AppUiModel> { (it.screen as? MediaScreenModel.Loaded)?.play?.label == "Play" }
            }
        }

        test("changes that are still being sent are shown on the next screen, which loads again after them") {
            val server = FakeServer()
            val answer = CompletableDeferred<String>()

            fun show(unwatchedCount: Int) =
                json.encodeToString<MediaLookupResponse>(
                    TvShowResponse(
                        tvShow = show("show"),
                        seasons = listOf(season(1)),
                        userStates = listOf(
                            show("show").id,
                            season(1).id,
                        ).associateWith { UserMediaState(unwatchedCount = unwatchedCount) },
                    ),
                )
            server.bodies["/api/media/show"] = { show(3) }
            server.bodies["/api/media/s1"] = {
                val season = seasonResponse(1)
                json.encodeToString<MediaLookupResponse>(
                    SeasonResponse(
                        show = season.show,
                        season = season.season,
                        episodes = season.episodes,
                        mediaLinkMap = season.mediaLinkMap,
                        userStates = season.episodes.associate { it.id to UserMediaState() } +
                            (season(1).id to UserMediaState(unwatchedCount = 3)),
                    ),
                )
            }
            server.bodies["/api/media/s1e1/watched"] = { "" }
            server.bodies["/api/media/s1e2/watched"] = { answer.await() }
            val presenter = appUiPresenter(server)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                fun AppUiModel.count() = (screen as? MediaScreenModel.Loaded)?.userStates?.get(show("show").id)?.unwatchedCount
                val home = models.awaitModel<AppUiModel>()
                home.navigate(Routes.Details(show("show").id))
                models.awaitModel<AppUiModel> { it.count() == 3 }
                home.navigate(Routes.Details(season(1).id))
                val setWatched = (
                    models
                        .awaitModel<AppUiModel> { (it.screen as? MediaScreenModel.Loaded)?.episodes?.size == 3 }
                        .screen as MediaScreenModel.Loaded
                ).onSetWatched.shouldNotBeNull()
                setWatched(episode(1, 1).id, true)
                setWatched(episode(1, 2).id, true)

                server.bodies["/api/media/show"] = { show(2) }
                home.goBack()
                models.awaitModel<AppUiModel> { it.count() == 2 }
                server.bodies["/api/media/show"] = { show(1) }
                answer.complete("")
                models.awaitModel<AppUiModel> { it.count() == 1 }
            }
        }

        test("changes that wait are neither sent for nor shown to the next user") {
            val server = FakeServer()
            server.bodies["/api/media/show"] = {
                json.encodeToString<MediaLookupResponse>(
                    TvShowResponse(show("show"), emptyList(), userStates = mapOf(show("show").id to UserMediaState(unwatchedCount = 3))),
                )
            }
            val answer = CompletableDeferred<String>()
            server.bodies["/api/media/show/watched"] = { answer.await() }
            val client = server.client()
            val presenter = appUiPresenter(server, client)
            var authState by mutableStateOf<AuthState>(authed)
            present({ presenter.model(AppUiProps(authState = authState)) }) { models ->
                fun AppUiModel.count() = (screen as? MediaScreenModel.Loaded)?.userStates?.get(show("show").id)?.unwatchedCount
                models.awaitModel<AppUiModel>().navigate(Routes.Details(show("show").id))
                val loaded = models.awaitModel<AppUiModel> { it.count() == 3 }.screen as MediaScreenModel.Loaded
                repeat(2) { loaded.onSetWatched.shouldNotBeNull()(show("show").id, true) }
                models.awaitModel<AppUiModel> { it.count() == 0 }
                withTimeout(5.seconds) { while (server.marks() == 0) delay(5.milliseconds) }

                val other = UserPublic(UserId("other"), "other", "Other")
                server.session.writeUser(other)
                authState = authed.copy(user = other)
                models.awaitModel<AppUiModel> { it.count() == 3 }
                answer.completeExceptionally(IllegalStateException("offline"))
                delay(200.milliseconds)
                server.marks() shouldBe 1
                (models.value as AppUiModel).run {
                    count() shouldBe 3
                    (screen as MediaScreenModel.Loaded).feedback.shouldBeNull()
                }
            }
        }

        test("a retry shows that it is loading") {
            val server = FakeServer()
            server.bodies["/api/home"] = { home("old") }
            val presenter = appUiPresenter(server)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel> { it.homeShows() == listOf("old") }
                home.navigate(Routes.Details(MetadataId("old")))
                models.awaitModel<AppUiModel> { it.screen is MediaScreenModel }
                server.bodies.remove("/api/home")
                home.goBack()
                val failed = models.awaitModel<AppUiModel> { it.screen is HomeScreenModel.LoadingFailed }

                server.bodies["/api/home"] = { CompletableDeferred<String>().await() }
                (failed.screen as HomeScreenModel.LoadingFailed).onRetry()
                models.awaitModel<AppUiModel> { it.screen is HomeScreenModel.Loading }
            }
        }

        test("logging out closes all screens") {
            val server = FakeServer()
            val client = server.client()
            val presenter = appUiPresenter(server, client)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.onSelectTab(Routes.Profile)
                models.awaitModel<AppUiModel> { it.screen is ProfileScreenModel }
                client.user.logout()
                models.awaitModel<AppUiModel> { it.screen is LoginScreenModel }.screenKeys shouldContainExactly
                    listOf("welcome/welcome", "welcome/login")
            }
        }
    })

private val watchedState = UserMediaState(watchedAt = Instant.fromEpochSeconds(1))

private fun FakeServer.marks() = requests.count { it.url.encodedPath.endsWith("/watched") }

private fun AppUiModel.homeShows() =
    (screen as? HomeScreenModel.Loaded)
        ?.recentlyAdded
        ?.tvShows
        ?.map { it.id.value }

private fun home(showId: String): String =
    json.encodeToString(
        HomeResponse(
            currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
            recentlyAdded = RecentlyAdded(emptyMap(), listOf(show(showId))),
            popular = Popular(emptyMap(), emptyList()),
        ),
    )

private fun AppUiModel.resultIds() =
    ((screen as? SearchScreenModel)?.state as? State.Loaded)
        ?.results
        ?.tvShows
        ?.map { it.tvShow.id.value }

private fun AppUiModel.hasResults() = (screen as? SearchScreenModel)?.state is State.Loaded

internal fun appUiPresenter(
    server: FakeServer,
    client: AnyStreamClient = server.client(),
    deepLinks: DeepLinks = DeepLinks(),
    downloads: Downloads? = null,
    serverDiscovery: ServerDiscovery = ServerDiscovery { emptyFlow() },
    oidcLauncher: OidcLauncher = NoOidcLauncher,
): AppUiPresenter {
    val signOut = SignOut(client, downloads)
    return AppUiPresenter(
        client = client,
        deepLinks = deepLinks,
        accountScreenPresenter = AccountScreenPresenter(client),
        collectionScreenPresenter = CollectionScreenPresenter(client),
        collectionsScreenPresenter = CollectionsScreenPresenter(client),
        downloadsScreenPresenter = DownloadsScreenPresenter(),
        albumScreenPresenter = AlbumScreenPresenter(client),
        artistScreenPresenter = ArtistScreenPresenter(client),
        audiobookScreenPresenter = AudiobookScreenPresenter(client),
        audiobookLibraryScreenPresenter = AudiobookLibraryScreenPresenter(client),
        bookLibraryScreenPresenter = BookLibraryScreenPresenter(client),
        bookReaderScreenPresenter = BookReaderScreenPresenter(client),
        bookScreenPresenter = BookScreenPresenter(client),
        bookSeriesScreenPresenter = BookSeriesScreenPresenter(client),
        historyScreenPresenter = HistoryScreenPresenter(client),
        homeScreenPresenter = HomeScreenPresenter(client),
        homeSettingsScreenPresenter = HomeSettingsScreenPresenter(client),
        librariesScreenPresenter = LibrariesScreenPresenter(client, downloads),
        libraryScreenPresenter = LibraryScreenPresenter(client),
        authScreenPresenter = AuthScreenPresenter(
            client = client,
            signupPresenter = SignupScreenPresenter(client),
            loginPresenter = LoginScreenPresenter(client),
            oidcLauncher = oidcLauncher,
            serverDiscovery = serverDiscovery,
        ),
        mediaScreenPresenter = MediaScreenPresenter(client),
        musicLibraryScreenPresenter = MusicLibraryScreenPresenter(client),
        musicPlaylistScreenPresenter = MusicPlaylistScreenPresenter(client),
        musicPlaylistsScreenPresenter = MusicPlaylistsScreenPresenter(client),
        newEpisodesScreenPresenter = NewEpisodesScreenPresenter(client),
        pairingScannerScreenPresenter = PairingScannerScreenPresenter(client),
        personScreenPresenter = PersonScreenPresenter(client),
        playbackSettingsScreenPresenter = PlaybackSettingsScreenPresenter(client),
        playlistScreenPresenter = PlaylistScreenPresenter(client),
        playlistsScreenPresenter = PlaylistsScreenPresenter(client),
        podcastScreenPresenter = PodcastScreenPresenter(client),
        podcastsScreenPresenter = PodcastsScreenPresenter(client),
        problemReportsScreenPresenter = ProblemReportsScreenPresenter(client),
        profileScreenPresenter = ProfileScreenPresenter(client, signOut, downloads),
        profilesScreenPresenter = ProfilesScreenPresenter(client),
        searchScreenPresenter = SearchScreenPresenter(client),
        serverScreenPresenter = ServerScreenPresenter(client),
        statsScreenPresenter = StatsScreenPresenter(client),
        watchlistScreenPresenter = WatchlistScreenPresenter(client),
        welcomeScreenPresenter = WelcomeScreenPresenter(),
        signOut = signOut,
        downloads = downloads,
    )
}

private object NoOidcLauncher : OidcLauncher {
    override fun observeOidcResult(): Flow<OidcLaunchResult> = emptyFlow()

    override fun launchOidcLogin() = Unit

    override fun onAuthResult(urlString: String): Boolean = false

    override fun clearAuthResult(urlString: String): String = urlString
}
