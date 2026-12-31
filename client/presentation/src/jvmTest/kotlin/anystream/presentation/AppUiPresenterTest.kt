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
import anystream.models.api.FindingUsers
import anystream.models.api.HomeResponse
import anystream.models.api.JoinRequest
import anystream.models.api.JoinRequestsResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MoviesResponse
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.app.AppPresenter
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AppUiPresenter
import anystream.presentation.app.AppUiProps
import anystream.presentation.app.AuthState
import anystream.presentation.app.MenuEntry
import anystream.presentation.app.SettingsListScreenModel
import anystream.presentation.app.SettingsPageScreenModel
import anystream.presentation.app.SettingsThingScreenModel
import anystream.presentation.audiobook.AudiobookLibraryScreenPresenter
import anystream.presentation.audiobook.AudiobookScreenPresenter
import anystream.presentation.auth.AuthScreenPresenter
import anystream.presentation.auth.OidcLaunchResult
import anystream.presentation.auth.OidcLauncher
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.LoginScreenPresenter
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.auth.signup.SignupScreenPresenter
import anystream.presentation.books.BookAuthorScreenPresenter
import anystream.presentation.books.BookLibraryScreenPresenter
import anystream.presentation.books.BookReaderScreenPresenter
import anystream.presentation.books.BookScreenPresenter
import anystream.presentation.books.BookSeriesScreenPresenter
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.CalendarScreenPresenter
import anystream.presentation.collection.CollectionScreenPresenter
import anystream.presentation.collection.CollectionsScreenPresenter
import anystream.presentation.downloads.SavedScreenModel
import anystream.presentation.downloads.SavedScreenPresenter
import anystream.presentation.downloads.ServerDownloadsPresenter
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
import anystream.presentation.profile.ProfilesScreenPresenter
import anystream.presentation.profile.StartScreenPresenter
import anystream.presentation.releases.ReleaseListPresenter
import anystream.presentation.requests.NewTitleScreenPresenter
import anystream.presentation.requests.PlayWhenReadyPresenter
import anystream.presentation.requests.RequestReleasesPresenter
import anystream.presentation.requests.RequestReviewPresenter
import anystream.presentation.requests.RequestsScreenPresenter
import anystream.presentation.requests.RequestsToReviewPresenter
import anystream.presentation.requests.TitleStatusPresenter
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.search.SearchScreenModel.State
import anystream.presentation.search.SearchScreenPresenter
import anystream.presentation.server.ActivityModel
import anystream.presentation.server.FilesModel
import anystream.presentation.server.OverviewModel
import anystream.presentation.server.OverviewPagePresenter
import anystream.presentation.server.OverviewPresenter
import anystream.presentation.server.PlayingDetailsPresenter
import anystream.presentation.settings.AllSettingsPresenter
import anystream.presentation.settings.pages.SettingsPresenter
import anystream.presentation.settings.things.FakeThingsPresenter
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsPresenter
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsPresenter
import anystream.presentation.welcome.WelcomeScreenPresenter
import anystream.routing.DeepLinks
import anystream.routing.OverviewPage
import anystream.routing.PlaceRequest
import anystream.routing.Routes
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
                search.goBack()
                val back = models.awaitModel<AppUiModel> { it.screen is SearchScreenModel }
                back.hasResults() shouldBe true
                (back.screen as SearchScreenModel).query shouldBe "alien"
                models.awaitModel<AppUiModel> { it.resultIds() == listOf("aliens") }

                authState = authed.copy(user = UserPublic(UserId("other"), "other", "Other"))
                models.awaitModel<AppUiModel> { (it.screen as? SearchScreenModel)?.query == "" }
            }
            server.searches() shouldContainExactly listOf("alien", "alien")
        }

        test("the settings keep their search between pages, and a place is shown once") {
            val presenter = appUiPresenter(FakeServer())
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.settings.shouldBeNull()
                home.navigate(Routes.Settings)
                val list = models.awaitModel<AppUiModel> { it.settings != null }
                list.selectedTab shouldBe Routes.Settings
                list.settings
                    .shouldNotBeNull()
                    .search
                    .onQuery("skip")
                home.navigate(Routes.SettingsPage("playback", PlaceRequest("device.skip")))
                val page = models.awaitModel<AppUiModel> { it.settingsPlace != null }
                page.settings?.search?.query shouldBe "skip"
                page.settings
                    ?.search
                    ?.results
                    ?.map { it.title } shouldBe listOf("Intros, recaps and credits")
                page.settingsPlace?.run {
                    id shouldBe "device.skip"
                    onShown()
                }
                models.awaitModel<AppUiModel> { it.settingsPlace == null }.screenKeys shouldContainExactly
                    listOf("settings/settings", "settings/settings/playback")
                home.navigate(Routes.SettingsPage("playback", PlaceRequest("device.skip")))
                models.awaitModel<AppUiModel> { it.settingsPlace != null }
                home.onSelectTab(Routes.Home)
                models.awaitModel<AppUiModel> { it.settings == null }.settingsPlace.shouldBeNull()
            }
        }

        test("signup is reached from login and leads back to it") {
            val presenter = appUiPresenter(FakeServer(signedIn = false))
            present({ presenter.model(AppUiProps(authState = AuthState.Unauthed)) }) { models ->
                val welcome = models.awaitModel<AppUiModel>()
                welcome.navigate(Routes.Login)
                models.awaitModel<AppUiModel> { it.screen is LoginScreenModel }
                welcome.navigate(Routes.SignUp)
                models.awaitModel<AppUiModel> { it.screen is SignupScreenModel }.showTabs shouldBe false
                welcome.goBack()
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
                home.onSelectTab(Routes.Settings)
                models.awaitModel<AppUiModel> { it.selectedTab == Routes.Settings }.canGoBack shouldBe true
                home.goBack()
                models.awaitModel<AppUiModel> { it.selectedTab == Routes.Home }.canGoBack shouldBe false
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

        test("the settings belong to their tab and the player hides all tabs") {
            val presenter = appUiPresenter(FakeServer())
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                models.awaitModel<AppUiModel>().onSelectTab(Routes.Settings)
                val list = models.awaitModel<AppUiModel> { it.screen is SettingsListScreenModel }
                list.menu.isInSettings shouldBe true
                list.navigate(Routes.SettingsPage("account"))
                val account = models.awaitModel<AppUiModel> { (it.screen as? SettingsPageScreenModel)?.page == "account" }
                account.selectedTab shouldBe Routes.Settings
                account.menu.settingsPage shouldBe "account"
                account.showTabs shouldBe true
                account.goBack()
                models.awaitModel<AppUiModel> { it.screen is SettingsListScreenModel }

                list.navigate(Routes.History)
                val history = models.awaitModel<AppUiModel> { it.screen is HistoryScreenModel }
                history.selectedTab shouldBe Routes.Settings
                history.menu.isInSettings shouldBe false
                (history.screen as HistoryScreenModel).onStatsClicked()
                models.awaitModel<AppUiModel> { it.screen is StatsPageModel }.goBack()
                list.navigate(Routes.NewEpisodes)
                models.awaitModel<AppUiModel> { it.screen is CalendarScreenModel }.goBack()
                list.navigate(Routes.ProblemReports)
                models.awaitModel<AppUiModel> { it.screen is ProblemReportsScreenModel }.goBack()
                list.navigate(Routes.Saved)
                models.awaitModel<AppUiModel> { it.screen is SavedScreenModel }.goBack()

                list.navigate(Routes.Player(MediaLinkId("file")))
                models.awaitModel<AppUiModel> { it.screen is VideoPlayerModel }.showTabs shouldBe false
            }
        }

        test("the server and its downloads are only there for those who manage them") {
            val server = FakeServer()
            val presenter = appUiPresenter(server)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.menu.onServerClicked.shouldBeNull()
                home.menu.onDownloadsClicked.shouldBeNull()
                server.session.writePermissions(setOf(Permission.ViewCollection, Permission.ManageTorrents))
                val downloads = models.awaitModel<AppUiModel> { it.menu.onDownloadsClicked != null }
                downloads.menu.onServerClicked.shouldBeNull()
                listOf(Routes.Downloads, Routes.RequestsToReview).forEach { route ->
                    downloads.navigate(route)
                    models.awaitModel<AppUiModel> { it.screenKeys.size > 1 }.menu.selected shouldBe MenuEntry.DOWNLOADS
                    downloads.onSelectTab(Routes.Home)
                    models
                        .awaitModel<AppUiModel> { it.screenKeys.size == 1 }
                        .menu.selected
                        .shouldBeNull()
                }

                server.session.writePermissions(setOf(Permission.ViewCollection, Permission.ManageCollection))
                val manager = models.awaitModel<AppUiModel> { it.menu.onServerClicked != null }
                manager.menu.onDownloadsClicked.shouldBeNull()
                manager.menu.onServerClicked.shouldNotBeNull()()
                val overview = models.awaitModel<AppUiModel> { it.screen is OverviewModel }
                overview.selectedTab shouldBe Routes.Settings
                overview.menu.settingsPage shouldBe "overview"
                (overview.screen as OverviewModel).onPageClicked(OverviewPage.FILES)
                val files = models.awaitModel<AppUiModel> { it.screen is FilesModel }
                files.screenKeys shouldContainExactly
                    listOf("settings/settings", "settings/settings/overview", "settings/settings/overview/files")
                files.menu.settingsPage shouldBe "overview"
                files.goBack()
                models.awaitModel<AppUiModel> { it.screen is OverviewModel }
                manager.menu.onActivityClicked()
                models.awaitModel<AppUiModel> { it.screen is ActivityModel }
            }
        }

        test("beside its list the settings always show a page, and back closes one after the other") {
            val presenter = appUiPresenter(FakeServer(), things = mapOf(ThingKind.WEBHOOK to FakeThingsPresenter()))
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                home.menu.onListBeside(true)
                home.onSelectTab(Routes.Search)
                home.onSelectTab(Routes.Settings)
                val first = models.awaitModel<AppUiModel> { it.screen is SettingsPageScreenModel }
                first.menu.settingsPage shouldBe "account"
                first.menu.leaveTitle shouldBe "Search"
                first.screenKeys shouldContainExactly listOf("settings/settings/account")
                first.canGoBack shouldBe true

                first.navigate(Routes.SettingsThing("integrations", ThingKind.WEBHOOK, "lights"))
                val thing = models.awaitModel<AppUiModel> { it.screen is SettingsThingScreenModel }
                thing.menu.isBelowPage shouldBe true
                thing.menu.settingsPage shouldBe "integrations"
                thing.screenKeys.size shouldBe 2
                thing.goBack()
                val page = models.awaitModel<AppUiModel> { (it.screen as? SettingsPageScreenModel)?.page == "integrations" }
                page.menu.isBelowPage shouldBe false
                (page.screen as SettingsPageScreenModel).things.keys shouldBe setOf(ThingKind.WEBHOOK)
                page.goBack()
                val search = models.awaitModel<AppUiModel> { it.selectedTab == Routes.Search }
                search.menu.isInSettings shouldBe false
                // They are there again as the user left them.
                search.onSelectTab(Routes.Settings)
                models.awaitModel<AppUiModel> { it.menu.settingsPage == "integrations" }
            }
        }

        test("folding shows the list when no page was opened, and otherwise stays on what is open") {
            val presenter = appUiPresenter(FakeServer(), things = mapOf(ThingKind.WEBHOOK to FakeThingsPresenter()))
            val page = Routes.SettingsPage("integrations")
            val thing = Routes.SettingsThing("integrations", ThingKind.WEBHOOK, "lights")
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val home = models.awaitModel<AppUiModel>()
                val fold = home.menu.onListBeside
                fold(true)
                home.onSelectTab(Routes.Settings)
                models.awaitModel<AppUiModel> { it.screen is SettingsPageScreenModel }
                fold(false)
                models.awaitModel<AppUiModel> { it.screen is SettingsListScreenModel }
                fold(true)
                models.awaitModel<AppUiModel> { it.screen is SettingsPageScreenModel }

                home.navigate(page)
                val beside = models.awaitModel<AppUiModel> { it.screenKeys.last() == "settings/${page.path}" }
                beside.screenKeys.size shouldBe 1
                fold(false)
                models.awaitModel<AppUiModel> { it.screenKeys.size == 2 }.screenKeys.last() shouldBe "settings/${page.path}"

                home.navigate(thing)
                models.awaitModel<AppUiModel> { it.screen is SettingsThingScreenModel }.screenKeys.size shouldBe 3
                fold(true)
                val open = models.awaitModel<AppUiModel> { it.screenKeys.size == 2 }
                open.screenKeys.last() shouldBe "settings/${thing.path}"
                open.menu.onLeaveSettings()
                models.awaitModel<AppUiModel> { it.selectedTab == Routes.Home }
                fold(false)
                models.awaitModel<AppUiModel> { it.screen !is SettingsThingScreenModel }.selectedTab shouldBe Routes.Home
            }
        }

        test("something new is added on its page, also when the page was only shown beside the list") {
            val presenter = appUiPresenter(FakeServer(), things = mapOf(ThingKind.API_KEY to FakeThingsPresenter()))
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                fun AppUiModel.keys() = (screen as? SettingsPageScreenModel)?.things?.get(ThingKind.API_KEY)
                val home = models.awaitModel<AppUiModel>()
                home.menu.onListBeside(true)
                home.onSelectTab(Routes.Settings)
                val add = models.awaitModel<AppUiModel> { it.keys()?.add != null }.keys()?.add
                add.shouldNotBeNull().onRun()
                models.awaitModel<AppUiModel> { it.keys()?.steps != null }
                home.menu.onListBeside(false)
                val folded = models.awaitModel<AppUiModel> { it.screenKeys.size == 2 }
                folded.keys()?.steps.shouldNotBeNull()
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
                home.onSelectTab(Routes.Settings)
                home.navigate(Routes.Playlists)
                home.navigate(Routes.Playlist(UserListId("list")))
                models.awaitModel<AppUiModel> { it.screen is PlaylistScreenModel }.selectedTab shouldBe Routes.Settings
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

        test("a request to join isn't told above the page of the web client that shows it") {
            val server = FakeServer()
            val request = JoinRequest(1, UserPublic(UserId("drew"), "drew", "Drew"), createdAt = Instant.fromEpochSeconds(1))
            server.bodies["/api/household/requests"] = {
                json.encodeToString(JoinRequestsResponse(listOf(request), emptyList(), emptyList(), FindingUsers.FULL_USERNAME))
            }
            val presenter = appUiPresenter(server, server.client().also { server.session.writeUser(authed.user) })
            var covering by mutableStateOf<Routes?>(Routes.SettingsPage("account"))
            present({
                presenter.model(AppUiProps(authState = authed, externalRoute = Routes.Home, isVisible = false, coveringRoute = covering))
            }) { models ->
                models.awaitModel<AppUiModel> { it.message != null }
                covering = Routes.SettingsPage("profiles")
                models.awaitModel<AppUiModel> { it.message == null }.requestCounts.household shouldBe 1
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
            val presenter = appUiPresenter(server)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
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
                home.onSelectTab(Routes.Settings)
                models.awaitModel<AppUiModel> { it.screen is SettingsListScreenModel }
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

internal fun appPresenter(
    server: FakeServer,
    client: AnyStreamClient = server.client(),
    deepLinks: DeepLinks = DeepLinks(),
): AppPresenter =
    AppPresenter(
        appUiPresenter(server, client, deepLinks),
        client,
        StartScreenPresenter(client, ProfilesScreenPresenter(client), SignOut(client), deepLinks),
    )

internal fun appUiPresenter(
    server: FakeServer,
    client: AnyStreamClient = server.client(),
    deepLinks: DeepLinks = DeepLinks(),
    downloads: Downloads? = null,
    serverDiscovery: ServerDiscovery = ServerDiscovery { emptyFlow() },
    oidcLauncher: OidcLauncher = NoOidcLauncher,
    things: Map<ThingKind, ThingsPresenter> = emptyMap(),
): AppUiPresenter {
    val signOut = SignOut(client, downloads)
    val requestReleases = RequestReleasesPresenter(client, ReleaseListPresenter(client))
    return AppUiPresenter(
        client = client,
        deepLinks = deepLinks,
        calendarScreenPresenter = CalendarScreenPresenter(client, NewEpisodesScreenPresenter(client)),
        collectionScreenPresenter = CollectionScreenPresenter(client),
        collectionsScreenPresenter = CollectionsScreenPresenter(client),
        albumScreenPresenter = AlbumScreenPresenter(client),
        artistScreenPresenter = ArtistScreenPresenter(client),
        audiobookScreenPresenter = AudiobookScreenPresenter(client),
        audiobookLibraryScreenPresenter = AudiobookLibraryScreenPresenter(client),
        bookAuthorScreenPresenter = BookAuthorScreenPresenter(client),
        bookLibraryScreenPresenter = BookLibraryScreenPresenter(client),
        bookReaderScreenPresenter = BookReaderScreenPresenter(client),
        bookScreenPresenter = BookScreenPresenter(client),
        bookSeriesScreenPresenter = BookSeriesScreenPresenter(client),
        historyScreenPresenter = HistoryScreenPresenter(client),
        homeScreenPresenter = HomeScreenPresenter(client),
        librariesScreenPresenter = LibrariesScreenPresenter(client, downloads),
        libraryScreenPresenter = LibraryScreenPresenter(client),
        authScreenPresenter = AuthScreenPresenter(
            client = client,
            signupPresenter = SignupScreenPresenter(client),
            loginPresenter = LoginScreenPresenter(client, FakeNearbyPairing()),
            oidcLauncher = oidcLauncher,
            serverDiscovery = serverDiscovery,
        ),
        mediaScreenPresenter = MediaScreenPresenter(client),
        musicLibraryScreenPresenter = MusicLibraryScreenPresenter(client),
        musicPlaylistScreenPresenter = MusicPlaylistScreenPresenter(client),
        musicPlaylistsScreenPresenter = MusicPlaylistsScreenPresenter(client),
        pairingScannerScreenPresenter = PairingScannerScreenPresenter(client, FakeNearbyPairing()),
        personScreenPresenter = PersonScreenPresenter(client),
        playingDetailsPresenter = PlayingDetailsPresenter(client),
        playlistScreenPresenter = PlaylistScreenPresenter(client),
        playlistsScreenPresenter = PlaylistsScreenPresenter(client),
        podcastScreenPresenter = PodcastScreenPresenter(client),
        podcastsScreenPresenter = PodcastsScreenPresenter(client),
        problemReportsScreenPresenter = ProblemReportsScreenPresenter(client),
        profilesScreenPresenter = ProfilesScreenPresenter(client),
        searchScreenPresenter = SearchScreenPresenter(client),
        statsPresenter = StatsPresenter(client),
        watchlistScreenPresenter = WatchlistScreenPresenter(client),
        welcomeScreenPresenter = WelcomeScreenPresenter(),
        signOut = signOut,
        allSettingsPresenter = AllSettingsPresenter(client, SettingsPresenter(client), things, downloads),
        savedScreenPresenter = SavedScreenPresenter(downloads),
        newTitleScreenPresenter = NewTitleScreenPresenter(client, TitleStatusPresenter(client), requestReleases),
        playWhenReadyPresenter = PlayWhenReadyPresenter(client, TitleStatusPresenter(client)),
        requestsScreenPresenter = RequestsScreenPresenter(client),
        requestsToReviewPresenter = RequestsToReviewPresenter(client, RequestReviewPresenter(client), requestReleases),
        serverDownloadsPresenter = ServerDownloadsPresenter(client),
        overviewPresenter = OverviewPresenter(client),
        overviewPagePresenter = OverviewPagePresenter(client),
        things = things,
        downloads = downloads,
    )
}

private object NoOidcLauncher : OidcLauncher {
    override fun observeOidcResult(): Flow<OidcLaunchResult> = emptyFlow()

    override fun launchOidcLogin() = Unit

    override fun onAuthResult(urlString: String): Boolean = false

    override fun clearAuthResult(urlString: String): String = urlString
}
