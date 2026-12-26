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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadRecord
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadTitle
import anystream.models.BonusFile
import anystream.models.ExtraType
import anystream.models.Genre
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.ProblemType
import anystream.models.ServerValidation
import anystream.models.TagId
import anystream.models.UserListId
import anystream.models.UserMediaState
import anystream.models.api.CreateSessionResponse
import anystream.models.api.DownloadInfo
import anystream.models.api.HistoryEntry
import anystream.models.api.HomeRow
import anystream.models.api.NewEpisode
import anystream.models.api.PersonalStats
import anystream.models.api.Playlist
import anystream.models.api.ProblemReport
import anystream.models.api.SearchResponse
import anystream.models.api.TitleStats
import anystream.models.api.UpcomingEpisode
import anystream.models.api.UserDevice
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.PasswordResult
import anystream.presentation.account.TwoStepModel
import anystream.presentation.account.TwoStepState
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.login.message
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.downloads.DownloadActionModel
import anystream.presentation.downloads.DownloadsScreenModel
import anystream.presentation.downloads.KeepEpisodesModel
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.library.label
import anystream.presentation.media.FileModel
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.PlaylistEdit
import anystream.presentation.model.MenuOptionIcon
import anystream.presentation.model.MenuOptionModel
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.playlist.PlaylistPickerModel
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.problem.ProblemFormModel
import anystream.presentation.problem.ProblemReportsScreenModel
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.search.BrowsedLibrary
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.presentation.stats.StatsScreenModel
import anystream.routing.Routes
import anystream.ui.components.RoundIconButton
import anystream.ui.home.HomeScreen
import anystream.ui.login.LoginScreen
import anystream.ui.login.SignupScreen
import anystream.ui.media.LibraryScreen
import anystream.ui.media.MediaScreen
import anystream.ui.playlist.PlaylistScreen
import anystream.ui.playlist.PlaylistsScreen
import anystream.ui.profile.AccountScreen
import anystream.ui.profile.DownloadsScreen
import anystream.ui.profile.HistoryScreen
import anystream.ui.profile.NewEpisodesScreen
import anystream.ui.profile.ProblemReportsScreen
import anystream.ui.profile.ProfilesScreen
import anystream.ui.profile.StatsScreen
import anystream.ui.search.SearchScreen
import anystream.ui.settings.HomeSettingsScreen
import anystream.ui.util.scrollsVertically
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val loginModel = LoginScreenModel(
    serverUrl = "https://test.local",
    supportsPairing = true,
    serverValidation = ServerValidation.VALID,
    hasInternalAuth = true,
)

private val loginError = CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INVALID)

class TelevisionTest :
    FunSpec({
        test("home starts at the titles to continue and moves through its rows") {
            home().use { screen ->
                screen.focused shouldStartWith "Watching 1"
                screen.press(Key.DirectionRight, times = 2)
                screen.focused shouldStartWith "Watching 3"
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Film"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionUp)
                // Where the row was left.
                screen.focused shouldStartWith "Watching 3"
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Refresh"
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Refresh"
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Watching"
            }
        }

        test("right stays at the end of a row") {
            ScreenFixture { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.press(Key.DirectionRight, times = 30)
                val last = screen.focused
                last shouldNotBe "Refresh"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe last
            }
        }

        test("home starts at the first row that exists") {
            home(homeModel.copy(sections = homeModel.sections.drop(1))).use { it.focused shouldStartWith "Film 1" }
        }

        test("a home screen without rows leads to its settings") {
            var opens = 0
            ScreenFixture { HomeScreen(homeModel.copy(sections = emptyList()), {}, {}, {}, emptyFlow(), onSettingsClick = { opens++ }) }
                .use { screen ->
                    screen.focused shouldBe "Choose rows"
                    screen.press(Key.DirectionCenter)
                    opens shouldBe 1
                }
        }

        test("the top of home follows the focus and stays while the rows move") {
            home(featuredHomeModel).use { screen ->
                screen.focused shouldStartWith "Watching 1"
                screen.names shouldContain "Selected: Watching 1"
                val top = screen.boundsOf("Selected: Watching 1").top
                screen.press(Key.DirectionRight)
                screen.names shouldContain "Selected: Watching 2"
                screen.press(Key.DirectionDown, times = 2)
                val title = "Selected: ${screen.focused}"
                title shouldStartWith "Selected: Show"
                screen.boundsOf(title).top shouldBe top
                // The caption below the card is in sight too.
                val card = screen.focusedNode!!.boundsInRoot
                (card.top > screen.boundsOf(title).bottom && card.bottom + 20 <= 540).shouldBeTrue()
            }
        }

        test("the featured title comes first for a keyboard") {
            val played = mutableListOf<MediaLinkId>()
            val opened = mutableListOf<MetadataId>()
            ScreenFixture(isTelevision = false) {
                HomeScreen(featuredHomeModel, { opened += it }, { played += it }, {}, emptyFlow())
            }.use { screen ->
                screen.names shouldContain "Featured"
                screen.names shouldContain "S1 E2 · Pilot · 24 min left"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Play"
                screen.press(Key.Enter)
                played shouldBe listOf(MediaLinkId("Featured"))
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Details"
                screen.press(Key.Enter)
                // An episode belongs to the page of its show.
                opened shouldBe listOf(MetadataId("show"))
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Watching"
            }
        }

        test("the rows of home are hidden, moved and reset with the remote") {
            val usualRows = listOf("A", "B", "C").map { HomeRow(it, "Row $it") }
            var rows by mutableStateOf(usualRows)
            ScreenFixture {
                HomeSettingsScreen(
                    HomeSettingsScreenModel.Loaded(
                        rows = rows,
                        onRowsChange = { rows = it },
                        onReset = { rows = usualRows }.takeIf { rows != usualRows },
                    ),
                    onBackClick = {},
                )
            }.use { screen ->
                screen.focused shouldBe "Row A"
                screen.press(Key.DirectionCenter)
                rows.map { it.isHidden } shouldBe listOf(true, false, false)

                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Row B"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Move Row B up"
                // The second time it is the first one already.
                repeat(2) {
                    screen.press(Key.DirectionCenter)
                    rows.map { it.id } shouldBe listOf("B", "A", "C")
                    screen.focused shouldBe "Move Row B up"
                }

                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Restore defaults"
                // It keeps the focus when there is nothing left to reset.
                repeat(2) {
                    screen.press(Key.DirectionCenter)
                    rows shouldBe usualRows
                    screen.focused shouldBe "Restore defaults"
                }
            }
        }

        test("only rows that were added can be removed") {
            var rows by mutableStateOf(listOf(HomeRow("popular", "Popular"), HomeRow("playlist:1", "Rainy days")))
            ScreenFixture(isTelevision = false) {
                HomeSettingsScreen(HomeSettingsScreenModel.Loaded(rows, onRowsChange = { rows = it }), onBackClick = {})
            }.use { screen ->
                screen.names shouldNotContain "Remove Popular"
                screen.click("Remove Rainy days")
                rows.map { it.title } shouldBe listOf("Popular")
            }
        }

        test("a row that moves out of sight is followed") {
            var rows by mutableStateOf((1..12).map { HomeRow("$it", "Row $it") })
            ScreenFixture {
                HomeSettingsScreen(HomeSettingsScreenModel.Loaded(rows, onRowsChange = { rows = it }), onBackClick = {})
            }.use { screen ->
                screen.press(Key.DirectionRight, times = 2)
                screen.focused shouldBe "Move Row 1 down"
                screen.press(Key.DirectionCenter, times = 11)
                rows.last().id shouldBe "1"
                screen.focused shouldBe "Move Row 1 down"
                screen.boundsOf("Move Row 1 down").run { (height > 0 && bottom <= 540).shouldBeTrue() }
            }
        }

        test("the tabs are next to the screen") {
            val libraries = homeModel.sections.mapNotNull { it.library }
            ScreenFixture(libraries = libraries) { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.press(Key.DirectionRight, times = 2)
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionLeft, times = 4)
                screen.focused shouldBe "Home"
                listOf("Search", "Movies", "Shows", "Library", "Profile").forEach {
                    screen.press(Key.DirectionDown)
                    screen.focused shouldBe it
                }
                screen.press(Key.DirectionUp, times = 2)
                screen.press(Key.DirectionCenter)
                screen.tabs shouldBe listOf(Routes.Library(libraries.last().id))
                screen.focused shouldStartWith "Film 1"
                screen.press(Key.DirectionDown, times = 5)
                screen.focused shouldStartWith "Show"
            }
        }

        test("returning to a screen continues where it was left") {
            ScreenFixture(
                screens = mapOf(
                    "home" to { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) },
                    "movie" to { MediaScreen(movieModel, {}, {}, {}, {}) },
                ),
            ).use { screen ->
                screen.press(Key.DirectionDown, times = 2)
                screen.press(Key.DirectionRight, times = 6)
                screen.focused shouldStartWith "Show 7"
                screen.open("movie")
                screen.focused shouldBe "Resume"
                screen.press(Key.DirectionDown, times = 2)
                screen.open("home")
                screen.focused shouldStartWith "Show 7"
            }
        }

        test("a title that was just watched is in sight at the start of its row") {
            val watching = homeModel.sections.first()
            val card = watching.cards.first()
            val cards = List(8) { card.copy(metadataId = MetadataId("row$it"), title = "Row $it") }
            var model by mutableStateOf(homeModel.copy(sections = listOf(watching.copy(cards = cards))))
            ScreenFixture(isTelevision = false) { HomeScreen(model, {}, {}, {}, emptyFlow()) }.use { screen ->
                val start = screen.boundsOf(screen.names.first { it.startsWith("Row 0") }).left
                model = homeModel.copy(sections = listOf(watching.copy(cards = listOf(cards[1], cards[0]) + cards.drop(2))))
                screen.advance(1.seconds)
                screen.boundsOf(screen.names.first { it.startsWith("Row 1") }).left shouldBe start
            }
        }

        test("a removed title leaves the focus on the screen") {
            var model by mutableStateOf(homeModel)
            ScreenFixture { HomeScreen(model, {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.press(Key.DirectionRight)
                val watching = homeModel.sections.first()
                model =
                    homeModel.copy(
                        sections = listOf(watching.copy(cards = watching.cards - watching.cards[1])) + homeModel.sections.drop(1),
                    )
                screen.advance(1.seconds)
                screen.focused shouldStartWith "Watching"

                model = homeModel.copy(sections = homeModel.sections.drop(1))
                screen.advance(1.seconds)
                screen.focused shouldStartWith "Film"
            }
        }

        test("details starts at the play button and reaches everything below") {
            var played: MediaLinkId? = null
            ScreenFixture { MediaScreen(movieModel, { played = it }, {}, {}, {}) }.use { screen ->
                screen.focused shouldBe "Resume"
                val play = screen.boundsOf("Resume")
                (play.top >= 27 && play.bottom <= 513).shouldBeTrue()
                screen.press(Key.DirectionCenter)
                played shouldBe MediaLinkId("file")

                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Mark as watched"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "More"
                screen.press(Key.DirectionLeft, times = 2)
                screen.focused shouldBe "Resume"
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Actor"
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Related"
                screen.press(Key.DirectionDown, times = 2)
                screen.boundsOf("Details").top.toInt() shouldBeGreaterThan 0
                (screen.boundsOf("Details").bottom < 540).shouldBeTrue()
                repeat(4) { if (screen.focused != "Resume") screen.press(Key.DirectionUp) }
                screen.focused shouldBe "Resume"
            }
        }

        test("a page moves back to its very top together with the focus") {
            val overview = "It is about something. ".repeat(12)
            val model = movieModel.copy(details = movieModel.details.copy(overview = overview))
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                val top = screen.boundsOf("Resume").top
                screen.press(Key.DirectionDown, times = 5)
                repeat(6) { if (screen.focused != "Resume") screen.press(Key.DirectionUp) }
                screen.focused shouldBe "Resume"
                screen.boundsOf("Resume").top shouldBe top
            }
        }

        test("text without anything to press is read with the arrows") {
            ScreenFixture {
                Column(Modifier.fillMaxSize().scrollsVertically()) {
                    Text("Start")
                    Spacer(Modifier.height(700.dp))
                    RoundIconButton(Icons.Rounded.Refresh, "Button", {}, isFirst = true)
                    Spacer(Modifier.height(900.dp))
                    Text("End")
                }
            }.use { screen ->
                screen.press(Key.DirectionDown, times = 5)
                screen.focused shouldBe "Button"
                (screen.boundsOf("End").run { height > 0 && bottom <= 540 }).shouldBeTrue()
                screen.press(Key.DirectionUp, times = 7)
                (screen.boundsOf("Start").run { height > 0 && top >= 0 }).shouldBeTrue()
            }
        }

        test("a library stands still when coming back to it") {
            ScreenFixture(
                screens = mapOf(
                    "library" to { LibraryScreen(libraryModel, {}, {}, {}) },
                    "movie" to { MediaScreen(movieModel, {}, {}, {}, {}) },
                ),
            ).use { screen ->
                screen.press(Key.DirectionDown, times = 3)
                screen.press(Key.DirectionRight)
                val name = screen.focused.shouldNotBeNull()
                val place = screen.boundsOf(name)
                screen.open("movie")
                screen.current = "library"
                screen.advance(200.milliseconds)
                val top = screen.boundsOf(name).top
                screen.advance(500.milliseconds)
                screen.focused shouldBe name
                screen.boundsOf(name) shouldBe place
                // Only as much as the focused card grows.
                (top - place.top in -6f..6f).shouldBeTrue()
            }
        }

        test("a library is refreshed with a button instead of moving the focus up") {
            var refreshes = 0
            ScreenFixture { LibraryScreen(libraryModel.copy(onRefresh = { refreshes++ }), {}, {}, {}) }.use { screen ->
                screen.press(Key.DirectionUp, times = 4)
                refreshes shouldBe 0
                screen.click("Refresh")
                refreshes shouldBe 1
            }
        }

        test("what isn't needed often is in the menu, which returns to its button") {
            var restarts = 0
            val kept = mutableListOf<Int>()
            val prepared = mutableListOf<String>()
            val model = movieModel.copy(
                onStartOver = { restarts++ },
                keepEpisodes = KeepEpisodesModel(count = 0, onSelect = { kept += it }),
                download = DownloadActionModel("Download", isStarted = false, isComplete = false, onClick = {}),
                menuOptions = listOf(MenuOptionModel("Create optimized versions", MenuOptionIcon.VERSIONS) { prepared += "versions" }),
            )
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                screen.names shouldNotContain "Start over"
                screen.names shouldNotContain "Download"
                screen.moveTo("More", Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Start over"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Download"
                screen.press(Key.DirectionUp)
                screen.press(Key.DirectionCenter)
                restarts shouldBe 1
                screen.focused shouldBe "More"

                screen.press(Key.DirectionCenter)
                screen.moveTo("Create optimized versions", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                prepared shouldBe listOf("versions")

                screen.press(Key.DirectionCenter)
                screen.moveTo("Keep episodes on this device", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Off"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                kept shouldBe listOf(1)
                screen.focused shouldBe "More"
            }
        }

        test("a download that was started is told below the play button") {
            var opened = 0
            val download = DownloadActionModel("Downloading 34%", isStarted = true, isComplete = false, onClick = { opened++ })
            ScreenFixture { MediaScreen(movieModel.copy(download = download), {}, {}, {}, {}) }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Downloading 34%"
                screen.press(Key.DirectionCenter)
                opened shouldBe 1
            }
        }

        test("versions are chosen below the play button, and extras are played from their row") {
            fun file(
                id: String,
                edition: String?,
            ) = FileModel(MediaLinkId(id), "$id.mkv", "4K $id", emptyList(), emptyList(), emptyList(), edition)
            var played: MediaLinkId? = null
            var selected: MediaLinkId? = null
            val model = movieModel.copy(
                details = movieModel.details.copy(
                    files = listOf(file("file", null), file("small", null), file("long", "Extended Cut")),
                    bonusFiles = listOf(
                        BonusFile(MediaLinkId("trailer"), "Trailer", ExtraType.TRAILER, 2.minutes),
                        BonusFile(MediaLinkId("talk"), "The cast", ExtraType.INTERVIEW),
                    ),
                ),
                onSelectFile = { selected = it },
            )
            ScreenFixture { MediaScreen(model, { played = it }, {}, {}, {}) }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "4K file"
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "Standard"
                screen.names shouldContain "Extended Cut"
                // The menu starts at the one that is selected.
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                selected shouldBe MediaLinkId("small")
                screen.focused shouldStartWith "4K file"

                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Actor"
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Trailer"
                screen.press(Key.DirectionRight)
                screen.focused shouldStartWith "The cast"
                screen.press(Key.DirectionRight)
                screen.focused shouldStartWith "The cast"
                screen.press(Key.DirectionCenter)
                played shouldBe MediaLinkId("talk")
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Related"
                screen.press(Key.DirectionUp)
                screen.focused shouldStartWith "The cast"
            }
        }

        test("details of a title without a file start at another button") {
            ScreenFixture { MediaScreen(movieModel.copy(play = null, onStartOver = null), {}, {}, {}, {}) }.use {
                it.focused shouldBe "Mark as watched"
            }
            val changes = mutableListOf<Boolean>()
            val unavailable = movieModel.copy(
                play = null,
                onStartOver = null,
                onSetWatched = null,
                isWatched = null,
                isInWatchlist = false,
                onSetInWatchlist = { changes += it },
            )
            ScreenFixture { MediaScreen(unavailable, {}, {}, {}, {}) }.use { screen ->
                screen.focused shouldBe "Add to watchlist"
                screen.press(Key.DirectionCenter)
                changes shouldBe listOf(true)
            }
        }

        test("the episodes of a season are next to each other, OK plays them") {
            val played = mutableListOf<MediaLinkId>()
            val opened = mutableListOf<MetadataId>()
            ScreenFixture { MediaScreen(seasonModel, { played += it }, { opened += it }, {}, {}) }.use { screen ->
                screen.focused shouldBe "Play"
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "1. Episode name 1, 45"
                screen.press(Key.DirectionCenter)
                played shouldBe listOf(MediaLinkId("e1"))
                screen.press(Key.DirectionRight)
                screen.focused shouldStartWith "2. Episode name 2, 45"

                screen.press(Key.DirectionCenter, holdFor = 1.seconds)
                screen.focused shouldBe "Play"
                screen.moveTo("Open details", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(MetadataId("e2"))
                screen.focused shouldStartWith "2. Episode name 2, 45"
                played.size shouldBe 1
            }
        }

        test("holding OK opens the menu of a title and closing it returns there") {
            var opened: MetadataId? = null
            ScreenFixture { LibraryScreen(libraryModel, { opened = it }, {}, {}) }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Film 9"
                screen.press(Key.DirectionCenter, holdFor = 1.seconds)
                screen.focused shouldBe "Play"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Mark as watched"
                screen.press(Key.DirectionCenter)
                screen.focused shouldStartWith "Film 9"
                opened shouldBe null
                screen.press(Key.DirectionCenter)
                opened shouldBe MetadataId("Film 9")
            }
        }

        test("a menu ignores the held OK when Android cancels it for the screen behind") {
            var played: MediaLinkId? = null
            ScreenFixture { LibraryScreen(libraryModel, {}, { played = it }, {}) }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.hold(Key.DirectionCenter, 1.seconds)
                screen.focused shouldBe "Play"
                screen.keyFocus.onOk(KeyEventType.KeyUp, isCanceled = true)
                screen.press(Key.DirectionCenter, holdFor = 200.milliseconds)
                played shouldBe null
                screen.focused shouldBe "Play"
                screen.press(Key.DirectionCenter)
                played shouldBe MediaLinkId("Film 9")
            }
        }

        test("back is left to the app") {
            val screens = mapOf<String, @Composable () -> Unit>(
                "home" to { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) },
                "movie" to { MediaScreen(movieModel, {}, {}, {}, {}) },
                "library" to { LibraryScreen(libraryModel, {}, {}, {}) },
                "search" to { SearchScreen(SearchScreenModel(), {}, {}, {}, emptyFlow()) },
                "login" to { LoginScreen(loginModel, {}) },
                "signup" to { SignupScreen(SignupScreenModel(), {}) },
                "account" to { AccountScreen(AccountScreenModel(), {}) },
                "profiles" to { ProfilesScreen(ProfilesScreenModel.Loaded(emptyList(), null), {}) },
                "downloads" to { DownloadsScreen(DownloadsScreenModel(emptyList()), {}) },
                "history" to { HistoryScreen(HistoryScreenModel(emptyList()), {}, {}) },
                "playlists" to { PlaylistsScreen(PlaylistsScreenModel.Loaded(emptyList(), {}), {}, {}) },
                "playlist" to { PlaylistScreen(PlaylistScreenModel.NotFound, { _, _ -> }, {}, {}) },
            )
            listOf(true, false).forEach { isTelevision ->
                ScreenFixture(isTelevision = isTelevision, screens = screens).use { screen ->
                    screens.keys.forEach { name ->
                        screen.open(name)
                        screen.press(Key.DirectionDown)
                        val focused = screen.focused
                        withClue("$name, $focused, $isTelevision") {
                            repeat(3) { screen.isUsed(Key.Back) shouldBe false }
                            screen.focused shouldBe focused
                        }
                    }
                }
            }
        }

        test("the arrows choose how a library is sorted and filtered") {
            var query by mutableStateOf(LibraryQuery())
            ScreenFixture(isTelevision = false) {
                LibraryScreen(libraryModel.copy(query = query, onQueryChange = { query = it }), {}, {}, {})
            }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionUp)
                screen.moveTo("Sort and filter", Key.DirectionRight)
                screen.press(Key.Enter)
                screen.names shouldContain "Order"
                screen.focused shouldBe LibrarySort.TITLE.label
                screen.press(Key.DirectionDown)
                screen.moveTo("Z to A", Key.DirectionRight)
                screen.press(Key.Enter)
                query shouldBe LibraryQuery(descending = true)
                screen.focused shouldBe "Z to A"
                screen.press(Key.DirectionDown)
                screen.moveTo("Unwatched", Key.DirectionLeft)
                screen.press(Key.Enter)
                query.watched shouldBe false
                screen.focused shouldBe "Unwatched"
                screen.moveTo("Clear filters", Key.DirectionDown)
                screen.press(Key.Enter)
                query shouldBe LibraryQuery(descending = true)
                screen.focused shouldBe "Done"
                screen.press(Key.Enter)
                screen.focused shouldBe "Sort and filter"
            }
        }

        test("a playlist starts at the play button and moves titles with their menu") {
            val played = mutableListOf<String>()
            val states = List(4) { UserMediaState() }

            fun cards(names: List<String>) =
                names.mapIndexed { index, name ->
                    MediaCardModel(
                        metadataId = MetadataId(name),
                        title = name,
                        mediaLinkId = MediaLinkId(name).takeIf { name != "Missing" },
                        state = states[index],
                        actions = listOf(MediaCardAction.EditPlaylist(MetadataId(name), PlaylistEdit.MOVE_UP)),
                    )
                }
            var model by mutableStateOf(
                PlaylistScreenModel.Loaded(
                    id = UserListId("list"),
                    name = "Weekend",
                    cards = cards(listOf("First", "Second", "Missing")),
                    play = PlayModel(MediaLinkId("First"), "Resume", progress = 0.4f, remaining = null),
                ),
            )
            model = model.copy(onEdit = { model = model.copy(cards = cards(listOf("Second", "First", "Missing"))) })
            var opened: MetadataId? = null
            ScreenFixture { PlaylistScreen(model, { file, list -> played += "$file in $list" }, { opened = it }, {}) }.use { screen ->
                screen.focused shouldBe "Resume"
                screen.press(Key.DirectionDown, times = 2)
                screen.focused shouldBe "Second"
                screen.press(Key.DirectionCenter)
                played shouldBe listOf("Second in list")
                screen.press(Key.DirectionCenter, holdFor = 800.milliseconds)
                screen.focused shouldBe "Move up"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Second"
                played.size shouldBe 1
                (screen.boundsOf("Second").top < screen.boundsOf("First").top).shouldBeTrue()
                screen.press(Key.DirectionDown, times = 2)
                screen.focused shouldBe "Missing"
                screen.press(Key.DirectionCenter)
                opened shouldBe MetadataId("Missing")
                played.size shouldBe 1
            }
        }

        test("a title is added to a playlist with the remote") {
            val chosen = mutableListOf<String>()
            val picker = PlaylistPickerModel(
                playlists = listOf(Playlist(UserListId("a"), "Weekend", 1), Playlist(UserListId("b"), "Later", 2)),
                onSelect = { chosen += it.name },
                onCreate = { chosen += "new $it" },
            )
            var model by mutableStateOf(movieModel)
            model = model.copy(onAddToPlaylist = { model = model.copy(playlistPicker = picker) })
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                screen.moveTo("More", Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.moveTo("Add to playlist", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Weekend"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                chosen shouldBe listOf("Later")
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "New playlist"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Name"
                screen.press(Key.DirectionCenter)
                screen.focusedNode!!.config[SemanticsActions.SetText].action!!(AnnotatedString(" Mine "))
                screen.advance(100.milliseconds)
                screen.press(Key.DirectionDown)
                if (screen.focused == "Cancel") screen.press(Key.DirectionRight)
                screen.focused shouldBe "Add"
                screen.press(Key.DirectionCenter)
                chosen shouldBe listOf("Later", "new Mine")
            }
        }

        test("the first playlist is created from an empty screen") {
            val names = mutableListOf<String>()
            ScreenFixture { PlaylistsScreen(PlaylistsScreenModel.Loaded(emptyList(), { names += it }), {}, {}) }.use { screen ->
                screen.focused shouldBe "New playlist"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Name"
            }
            val model = PlaylistsScreenModel.Loaded(listOf(Playlist(UserListId("a"), "Weekend", 1)), {})
            var opened: UserListId? = null
            ScreenFixture { PlaylistsScreen(model, { opened = it }, {}) }.use { screen ->
                screen.focused shouldBe "Weekend, 1 title"
                screen.press(Key.DirectionCenter)
                opened shouldBe UserListId("a")
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "New playlist"
            }
        }

        test("search waits for OK before it takes text") {
            var model by mutableStateOf(SearchScreenModel())
            ScreenFixture { SearchScreen(model, {}, {}, {}, emptyFlow()) }.use { screen ->
                fun isWritable() = screen.focusedNode?.config?.getOrNull(SemanticsActions.SetText) != null

                screen.focused shouldBe "Search your library"
                isWritable() shouldBe false
                screen.press(Key.DirectionCenter)
                isWritable() shouldBe true

                val movies = (1..4).map { movie("$it") }
                val states = movies.associate { it.id to UserMediaState() }
                model = SearchScreenModel("movie", SearchScreenModel.State.Loaded(SearchResponse(movies, userStates = states)))
                screen.advance(1.seconds)
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Movie 1"
                screen.press(Key.DirectionCenter, holdFor = 1.seconds)
                screen.focused shouldBe "Mark as watched"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Movie 1"

                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Search your library"
                isWritable() shouldBe false
            }
        }

        test("search starts with former searches and genres") {
            val library = libraryModel.library
            val genre = Genre(TagId("drama"), "Drama", null)
            val events = mutableListOf<String>()
            var model by mutableStateOf(SearchScreenModel())
            model = SearchScreenModel(
                onQueryChanged = {
                    events += "query $it"
                    model = model.copy(query = it)
                },
                recentSearches = listOf("alien", "blade"),
                libraries = listOf(BrowsedLibrary(library, listOf(genre))),
                onGenreClicked = { _, tag -> events += "genre ${tag.value}" },
            )
            ScreenFixture {
                SearchScreen(model, {}, {}, {}, emptyFlow())
            }.use { screen ->
                screen.focused shouldBe "Search your library"
                screen.names shouldContain "Clear recent searches"
                screen.moveTo("Drama", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.click("blade")
                events shouldBe listOf("genre drama", "query blade")
            }
        }

        test("login asks for the address first and then shows the code beside the form") {
            var model by mutableStateOf(LoginScreenModel(supportsPairing = true))
            login { model }.use { screen ->
                screen.focused shouldBe "Server address"
                screen.names shouldContain "Enter your server address to get a code."

                model = loginModel.copy(pairingCode = "code")
                // It is created in the background.
                eventually(1.minutes) {
                    screen.advance(20.milliseconds)
                    screen.names shouldContain "QR code to sign in with another device"
                }
                screen.names shouldContain "Scan to sign in"
                val address = screen.boundsOf("Server address")
                (screen.boundsOf("Scan to sign in").right < address.left).shouldBeTrue()
                listOf("Username", "Password", "Sign in", "Create an account").forEach { name ->
                    (screen.boundsOf(name).bottom <= 540 - 24).shouldBeTrue()
                }
            }
        }

        test("login shows a code for phones in the same network before a server is entered") {
            var model by mutableStateOf(LoginScreenModel(supportsPairing = true, nearbyCode = "code"))
            login { model }.use { screen ->
                eventually(1.minutes) {
                    screen.advance(20.milliseconds)
                    screen.names shouldContain "QR code to sign in with another device"
                }
                screen.focused shouldBe "Server address"

                var cancellations = 0
                model = model.copy(
                    state = LoginScreenModel.State.AUTHENTICATING,
                    joiningServer = "https://test.local",
                    onCancelJoining = { cancellations++ },
                )
                screen.advance(1.seconds)
                screen.names shouldContain "Connecting to https://test.local"
                screen.names shouldNotContain "QR code to sign in with another device"
                screen.moveTo("Cancel", Key.DirectionLeft)
                screen.press(Key.DirectionCenter)
                cancellations shouldBe 1
            }
        }

        test("an expired code can be replaced with the remote") {
            var restarts = 0
            login { loginModel.copy(pairingExpired = true, onRestartPairing = { restarts++ }) }.use { screen ->
                screen.names shouldContain "This code has expired"
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "New code"
                screen.press(Key.DirectionCenter)
                restarts shouldBe 1
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionDown, times = 5)
                screen.focused shouldBe "Create an account"
            }
        }

        test("the focus stays on the button while the login is checked") {
            var model by mutableStateOf(loginModel)
            var logins = 0
            login { model.copy(onSubmitLogin = { logins++ }) }.use { screen ->
                screen.press(Key.DirectionDown, times = 3)
                screen.focused shouldBe "Sign in"
                screen.press(Key.DirectionCenter)
                model = loginModel.copy(state = LoginScreenModel.State.AUTHENTICATING)
                screen.advance(1.seconds)
                screen.focusedNode!!.config.contains(SemanticsProperties.Disabled) shouldBe true
                screen.press(Key.DirectionCenter)
                logins shouldBe 1
                model = loginModel.copy(loginError = loginError)
                screen.advance(1.seconds)
                screen.focused shouldBe "Sign in"
                screen.focusedNode!!.config.contains(SemanticsProperties.Disabled) shouldBe false
            }
        }

        test("the code of a two-step login is entered with the remote") {
            var model by mutableStateOf(loginModel)
            var logins = 0
            var code = ""
            login { model.copy(onSubmitLogin = { logins++ }, onCodeChanged = { code = it }) }.use { screen ->
                screen.press(Key.DirectionDown, times = 3)
                model = loginModel.copy(needsCode = true)
                screen.advance(1.seconds)
                screen.focused shouldBe "Code"
                screen.names shouldNotContain "Username"
                screen.names shouldNotContain "Create an account"

                screen.press(Key.DirectionCenter)
                screen.focusedNode!!.config[SemanticsActions.SetText].action!!(AnnotatedString("123456"))
                screen.advance(100.milliseconds)
                code shouldBe "123456"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Sign in"
                screen.press(Key.DirectionCenter)
                logins shouldBe 1
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Back"
            }
        }

        listOf(
            "Try again" to loginModel.copy(pairingFailed = true),
            "New code" to loginModel.copy(pairingExpired = true),
        ).forEach { (button, stopped) ->
            test("the focus stays on \"$button\" while a code is loaded, also when that fails") {
                var model by mutableStateOf(stopped)
                var restarts = 0
                login { model.copy(onRestartPairing = { restarts++ }) }.use { screen ->
                    screen.press(Key.DirectionLeft)
                    screen.focused shouldBe button
                    repeat(2) { attempt ->
                        screen.press(Key.DirectionCenter)
                        model = loginModel
                        screen.advance(1.seconds)
                        screen.focusedNode!!.config.contains(SemanticsProperties.Disabled) shouldBe true
                        screen.press(Key.DirectionCenter)
                        restarts shouldBe attempt + 1
                        model = loginModel.copy(pairingFailed = true)
                        screen.advance(1.seconds)
                        screen.focused shouldBe "Try again"
                    }

                    screen.press(Key.DirectionCenter)
                    model = loginModel.copy(pairingCode = "code")
                    screen.advance(1.seconds)
                    screen.names shouldNotContain "Try again"
                    model = loginModel
                    screen.advance(1.seconds)
                    screen.names shouldNotContain "Try again"
                }
            }
        }

        test("login tells when no code could be loaded") {
            var restarts = 0
            login { loginModel.copy(pairingFailed = true, onRestartPairing = { restarts++ }) }.use { screen ->
                screen.names shouldContain "Couldn't get a code"
                screen.names shouldNotContain "This code has expired"
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Try again"
                screen.press(Key.DirectionCenter)
                restarts shouldBe 1
            }
        }

        test("a refused code is explained once, with and without a password form") {
            listOf(true, false).forEach { hasInternalAuth ->
                login { loginModel.copy(pairingExpired = true, loginError = loginError, hasInternalAuth = hasInternalAuth) }.use { screen ->
                    screen.names.count { it == loginError.message } shouldBe 1
                }
            }
        }

        test("the account screen starts at the password, shows why it is refused and leads to the devices") {
            val devices = (1..3).map { number ->
                UserDevice(id = "$number", name = "Device $number", signedInAt = Instant.fromEpochSeconds(0), isCurrent = number == 1)
            }
            var signedOut: UserDevice? = null
            var model by mutableStateOf(AccountScreenModel())
            ScreenFixture { AccountScreen(model, {}) }.use { screen ->
                model = AccountScreenModel(
                    devices = devices,
                    onSignOutDevice = { signedOut = it },
                    onChangePassword = { _, _ -> model = model.copy(isChangingPassword = true) },
                )
                screen.advance(1.seconds)
                screen.focused shouldBe "Change password"
                screen.names shouldNotContain "Current password"
                screen.press(Key.DirectionCenter)

                listOf("Current password", "New password").forEach { field ->
                    screen.press(Key.DirectionDown)
                    screen.focused shouldBe field
                    screen.press(Key.DirectionCenter)
                    screen.focusedNode!!.config[SemanticsActions.SetText].action!!(AnnotatedString("password"))
                    screen.advance(100.milliseconds)
                }
                screen.press(Key.DirectionDown, times = 2)
                screen.focused shouldBe "Save password"
                screen.press(Key.DirectionCenter)
                model.isChangingPassword shouldBe true
                model = model.copy(isChangingPassword = false, passwordResult = PasswordResult("It is wrong."))
                screen.advance(1.seconds)
                screen.focused shouldBe "Show passwords"
                screen.boundsOf("It is wrong.").run { (height > 0 && bottom <= 540).shouldBeTrue() }

                screen.press(Key.DirectionDown, times = 2)
                screen.focused shouldBe "Device 1"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Device 2"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Sign out Device 2"
                screen.press(Key.DirectionCenter)
                signedOut shouldBe devices[1]
                screen.press(Key.DirectionLeft)
                screen.press(Key.DirectionDown, times = 2)
                screen.focused shouldBe "Sign out all other devices"
            }
        }

        test("a changed password closes its form and leaves the focus above it") {
            var model by mutableStateOf(AccountScreenModel(devices = emptyList()))
            ScreenFixture { AccountScreen(model, {}) }.use { screen ->
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Current password"
                model = model.copy(passwordResult = PasswordResult("Your password was changed.", isChanged = true))
                screen.advance(1.seconds)
                screen.focused shouldBe "Change password"
                screen.names shouldNotContain "Current password"
                screen.names shouldContain "Your password was changed."
            }
        }

        test("two-step login is set up with the remote") {
            var password: String? = null
            var isSaved = false
            var twoStep by mutableStateOf(TwoStepModel(TwoStepState.Off, onStartSetup = { password = it }, onClose = { isSaved = true }))
            val device = UserDevice(id = "1", name = "TV", signedInAt = Instant.fromEpochSeconds(0), isCurrent = true)
            ScreenFixture { AccountScreen(AccountScreenModel(listOf(device), hasPassword = false, twoStep = twoStep), {}) }
                .use { screen ->
                    screen.focused shouldBe "TV"
                    screen.press(Key.DirectionUp)
                    screen.focused shouldBe "Two-step login"
                    screen.press(Key.DirectionCenter)
                    screen.press(Key.DirectionDown)
                    screen.focused shouldBe "Your password"
                    screen.press(Key.DirectionCenter)
                    screen.focusedNode!!.config[SemanticsActions.SetText].action!!(AnnotatedString("password"))
                    screen.advance(100.milliseconds)
                    screen.press(Key.DirectionDown)
                    screen.focused shouldBe "Set up"
                    screen.press(Key.DirectionCenter)
                    password shouldBe "password"

                    twoStep = twoStep.copy(state = TwoStepState.Confirming("ABCDEFGH", "otpauth://totp"))
                    screen.advance(1.seconds)
                    screen.names shouldContain "QR code for your authenticator app"
                    screen.names shouldContain "ABCD EFGH"
                    screen.press(Key.DirectionDown)
                    screen.focused shouldBe "Code from the app"

                    twoStep = twoStep.copy(state = TwoStepState.RecoveryCodes(listOf("AAAA-BBBB", "CCCC-DDDD")))
                    screen.advance(1.seconds)
                    screen.names shouldContain "AAAA-BBBB\nCCCC-DDDD"
                    screen.press(Key.DirectionDown)
                    screen.focused shouldBe "I've saved them"
                    screen.press(Key.DirectionCenter)
                    isSaved shouldBe true
                }
        }

        test("statistics are read with the arrow keys and lead to their titles") {
            val movies = (1..5).map { TitleStats("Movie $it", MetadataId("$it"), 5.minutes) }
            val opened = mutableListOf<MetadataId>()
            val model = StatsScreenModel(stats = PersonalStats(watched = 25.minutes, topMovies = movies))
            ScreenFixture { StatsScreen(model, { opened += it }, {}) }.use { screen ->
                screen.focused shouldStartWith "Period"
                // The time and four numbers are in between.
                screen.press(Key.DirectionDown, times = 6)
                screen.focused shouldStartWith "Movie 1"
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(MetadataId("1"))
            }
        }

        test("history entries are removed one after the other, and all of them only after a question") {
            val entries = (1..20).map { number ->
                HistoryEntry(
                    id = number,
                    title = "Movie $number",
                    metadataId = MetadataId("$number").takeIf { number != 2 },
                    startedAt = Instant.fromEpochSeconds(0),
                    watched = 5.minutes,
                )
            }
            val opened = mutableListOf<MetadataId>()
            var isCleared = false
            var loads = 0
            var model by mutableStateOf(HistoryScreenModel())
            model = HistoryScreenModel(
                entries = entries,
                hasMore = true,
                onLoadMore = {
                    loads++
                    model = model.copy(hasMore = false)
                },
                onDelete = { entry -> model = model.copy(entries = model.entries.orEmpty() - entry) },
                onDeleteAll = { isCleared = true },
            )
            ScreenFixture { HistoryScreen(model, { opened += it }, {}) }.use { screen ->
                screen.focused shouldStartWith "Movie 1"
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(MetadataId("1"))
                // Its title is gone.
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Movie 2"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Remove Movie 2 from your history"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Remove Movie 3 from your history"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Remove Movie 4 from your history"
                model.entries?.map { it.id } shouldBe listOf(1) + (4..20)

                loads shouldBe 0
                screen.press(Key.DirectionDown, times = 20)
                loads shouldBe 1
                screen.focused shouldBe "Remove Movie 20 from your history"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Remove Movie 19 from your history"

                screen.press(Key.DirectionUp, times = 18)
                screen.focused shouldBe "Clear history"
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionCenter)
                isCleared shouldBe false
                screen.names shouldContain "Clear history"
            }
        }

        test("downloads are played and removed with the arrows") {
            fun item(
                number: Int,
                status: DownloadStatus = DownloadStatus.Complete,
            ): DownloadItem {
                val source = PlaybackSource("/file", "video/mp4", PlaybackMethod.DIRECT)
                val record = DownloadRecord(
                    mediaLinkId = MediaLinkId("$number"),
                    title = DownloadTitle(MetadataId("$number"), "Movie $number"),
                    info = DownloadInfo("1", 1_000_000_000, 100.minutes, source),
                    createdAt = Instant.fromEpochSeconds(0),
                )
                return DownloadItem(record, status, progress = .5f, position = null)
            }
            var played: MediaLinkId? = null
            var retried: DownloadItem? = null
            var model by mutableStateOf(DownloadsScreenModel())
            model = DownloadsScreenModel(
                items = listOf(item(1), item(2, DownloadStatus.Failed(DownloadStatus.Failed.Reason.OTHER)), item(3), item(4)),
                onPlay = { played = it },
                onRetry = { retried = it },
                onRemove = { item -> model = model.copy(items = model.items.orEmpty() - item) },
            )
            ScreenFixture(isTelevision = false) { DownloadsScreen(model, {}) }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Movie 1"
                screen.press(Key.Enter)
                played shouldBe MediaLinkId("1")
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Delete download of Movie 2"
                screen.press(Key.DirectionLeft)
                screen.focused shouldStartWith "Movie 2"
                screen.press(Key.Enter)
                retried?.mediaLinkId shouldBe MediaLinkId("2")

                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Delete download of Movie 3"
                screen.press(Key.Enter)
                screen.focused shouldBe "Cancel"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Delete"
                screen.press(Key.Enter)
                model.items?.map { it.mediaLinkId.value } shouldBe listOf("1", "2", "4")
                screen.focused shouldBe "Delete download of Movie 4"
            }
        }

        test("a problem is reported with the remote") {
            var isSent = false
            var model by mutableStateOf(movieModel)
            model = model.copy(
                onReportProblem = {
                    val form = ProblemFormModel(onSend = { isSent = true })
                    model = model.copy(problemForm = form.copy(onTypeChanged = { model = model.copy(problemForm = form.copy(type = it)) }))
                },
            )
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                screen.moveTo("More", Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.moveTo("Report a problem", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.focusedNode?.config?.getOrNull(SemanticsProperties.Role) shouldBe Role.RadioButton
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                model.problemForm?.type shouldBe ProblemType.SOUND
                screen.press(Key.DirectionDown, times = ProblemType.entries.size - 1)
                screen.focused shouldBe "What's wrong?"
                screen.press(Key.DirectionDown)
                if (screen.focused == "Cancel") screen.press(Key.DirectionRight)
                screen.focused shouldBe "Send"
                screen.press(Key.DirectionCenter)
                isSent shouldBe true
            }
        }

        test("new episodes and own reports lead to their title") {
            val opened = mutableListOf<MetadataId>()
            val episodes = (1..3).map { number ->
                NewEpisode(
                    metadataId = MetadataId("e$number"),
                    title = "Pilot",
                    showId = MetadataId("s$number"),
                    showTitle = "Show $number",
                    arrivedAt = Instant.fromEpochSeconds(0),
                )
            }
            val upcoming = UpcomingEpisode(MetadataId("u1"), "Next", MetadataId("s1"), "Show next", airDate = LocalDate(2026, 1, 1))
            val reports = (1..3).map { number ->
                ProblemReport(
                    id = number,
                    title = "Movie $number",
                    // The first one is gone.
                    metadataId = MetadataId("m$number").takeIf { number > 1 },
                    createdAt = Instant.fromEpochSeconds(0),
                )
            }
            ScreenFixture(
                screens = mapOf(
                    "episodes" to { NewEpisodesScreen(NewEpisodesScreenModel(episodes, listOf(upcoming)), { opened += it }, {}) },
                    "reports" to { ProblemReportsScreen(ProblemReportsScreenModel(reports), { opened += it }, {}) },
                ),
            ).use { screen ->
                screen.focused shouldStartWith "Show 1"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionDown, times = 2)
                screen.focused shouldStartWith "Show next"
                screen.press(Key.DirectionCenter)
                screen.open("reports")
                screen.focused shouldStartWith "Movie 1"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                opened shouldBe listOf(MetadataId("e2"), MetadataId("u1"), MetadataId("m2"))
            }
        }

        test("a keyboard starts at the same place, a mouse has no focus") {
            home(isTelevision = false).use { screen ->
                screen.focused shouldBe null
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Watching 1"
                screen.press(Key.DirectionRight)
                screen.focused shouldStartWith "Watching 2"
            }
        }

        test("a keyboard reaches the back button and returns from it") {
            ScreenFixture(isTelevision = false, hasTabs = false) { SignupScreen(SignupScreenModel(), {}) }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Server address"
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Return to previous screen"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Server address"
            }
        }
    })

private fun home(
    model: HomeScreenModel.Loaded = homeModel,
    isTelevision: Boolean = true,
) = ScreenFixture(isTelevision) { HomeScreen(model, {}, {}, {}, emptyFlow()) }

private fun login(model: () -> LoginScreenModel) = ScreenFixture(hasTabs = false) { LoginScreen(model(), {}) }
