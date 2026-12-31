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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicTrack
import anystream.models.api.Profile
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.LinkPrompt
import anystream.presentation.app.MainMenuModel
import anystream.presentation.app.SettingsPageScreenModel
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeSection
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.settings.pages.SettingPlace
import anystream.presentation.settings.pages.SettingResult
import anystream.routing.Routes
import anystream.ui.components.LinkPromptDialog
import anystream.ui.components.MenuPanes
import anystream.ui.components.SettingsNavigation
import anystream.ui.components.SideNavigation
import anystream.ui.components.settingsNavigationWidth
import anystream.ui.components.sideNavigationWidth
import anystream.ui.home.HomeScreen
import anystream.ui.media.MediaScreen
import anystream.ui.media.SectionRow
import anystream.ui.music.AlbumScreen
import anystream.ui.profile.ProfilesScreen
import anystream.ui.util.keepsFocus
import anystream.ui.util.pausesWithKey
import anystream.ui.video.CLOSE_PLAYER
import anystream.ui.video.PLAYBACK_OPTIONS
import anystream.ui.video.PlayerScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.coroutines.flow.emptyFlow
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private fun profile(name: String) = Profile(UserPublic(UserId(name), name, name), hasPin = true)

private const val THING = "integrations/lights"

private val settingPages = listOf(
    "account" to "Account",
    "playback" to "Playback",
    "subtitles" to "Subtitles",
    "home" to "Home screen",
    "integrations" to "Integrations",
)

/** The menu with the settings in its place, as the app has them. */
private class SettingsWindow(
    isTelevision: Boolean = true,
) : AutoCloseable {
    val opened = mutableListOf<String>()
    private var isOpen by mutableStateOf(false)
    private var page by mutableStateOf("account")
    private var hasThing by mutableStateOf(false)
    var switches = 0

    /** What the search in the settings has found. */
    var results by mutableStateOf<List<SettingResult>?>(null)
    private val back = DirectNavigationEventInput()
    private val backOwner = object : NavigationEventDispatcherOwner {
        override val navigationEventDispatcher = NavigationEventDispatcher().apply { addInput(back) }
    }

    private val menu
        get() = MainMenuModel(
            settingsPage = page.takeIf { isOpen },
            isBelowPage = hasThing,
            onLeaveSettings = { change { isOpen = false } },
        )

    private val model
        get() = AppUiModel(
            screen = SettingsPageScreenModel(page),
            showTabs = true,
            selectedTab = if (isOpen) Routes.Settings else Routes.Home,
            screenKeys = if (hasThing) listOf(page, THING) else listOf(page),
            openScreenKeys = emptySet(),
            onSelectTab = {},
            navigate = {},
            replace = {},
            goBack = { if (hasThing) change { hasThing = false } else change { isOpen = false } },
            canGoBack = isOpen,
            menu = menu,
        )

    val screen: ScreenFixture = ScreenFixture(
        isTelevision = isTelevision,
        width = 960,
        height = if (isTelevision) 540 else 800,
        navigation = { onTabClick ->
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides backOwner) {
                HandleBack(model, isOpen, onScrollToTop = {})
            }
            Box(Modifier.zIndex(1f).width(0.dp).wrapContentWidth(Alignment.Start, unbounded = true)) {
                MenuPanes(
                    isListOpen = isOpen,
                    menuWidth = sideNavigationWidth(isTelevision),
                    listWidth = settingsNavigationWidth(isTelevision),
                    menu = { isActive, settingsFocus ->
                        SideNavigation(
                            selectedTab = Routes.Home,
                            onTabClick = { tab ->
                                onTabClick(tab)
                                if (tab == Routes.Settings) change { isOpen = true }
                            },
                            isListBeside = true,
                            isActive = isActive,
                            settingsFocus = settingsFocus,
                        )
                    },
                    list = { isActive ->
                        SettingsNavigation(
                            settings = settingsModel(*settingPages.toTypedArray(), results = results),
                            activePage = page,
                            leaveTitle = "Home",
                            onOpen = { route ->
                                val next = (route as Routes.SettingsPage).page
                                opened += next
                                change {
                                    page = next
                                    hasThing = false
                                }
                            },
                            onLeave = menu.onLeaveSettings,
                            isActive = isActive,
                            user = UserPublic(UserId("anna"), "anna", "Anna"),
                            onSwitchProfile = { switches++ },
                        )
                    },
                )
            }
        },
        screens = mapOf<String, @Composable () -> Unit>("start" to { Content("Movie") }) +
            settingPages.associate { (id, title) -> id to @Composable { Content(title) } } +
            mapOf(THING to { Content("Lights") }),
    )

    private fun change(change: () -> Unit) {
        change()
        screen.current = when {
            !isOpen -> "start"
            hasThing -> THING
            else -> page
        }
    }

    fun openThing() {
        change {
            page = "integrations"
            hasThing = true
        }
        screen.advance(600.milliseconds)
    }

    fun back() {
        back.backCompleted()
        screen.advance(600.milliseconds)
    }

    /** As with a remote control. */
    fun openSettings() {
        screen.press(Key.DirectionLeft)
        screen.moveTo("Settings", Key.DirectionDown)
        screen.press(Key.DirectionCenter)
    }

    override fun close() = screen.close()
}

@Composable
private fun Content(name: String) {
    Column(Modifier.padding(start = 330.dp)) {
        repeat(3) { index -> Text("$name ${index + 1}", Modifier.keepsFocus(isFirst = index == 0).clickable {}) }
    }
}

/** What is only noticed from the sofa. */
class RemoteControlTest :
    FunSpec({
        fun ScreenFixture.leftOfFocus() = focusedNode.shouldNotBeNull().boundsInRoot.left

        test("a row moves below the focused card") {
            ScreenFixture { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.press(Key.DirectionRight, times = 4)
                val left = screen.leftOfFocus()
                repeat(3) {
                    screen.press(Key.DirectionRight)
                    (screen.leftOfFocus() - left) shouldBeLessThanOrEqual 1f
                    (left - screen.leftOfFocus()) shouldBeLessThanOrEqual 1f
                }
                screen.press(Key.DirectionLeft, times = 7)
                screen.focused shouldStartWith "Watching 1"
            }
        }

        test("coming back to a row that has moved, the same card has the focus again") {
            val cards = List(20) { "Card ${it + 1}" }
            ScreenFixture(
                screens = mapOf(
                    "row" to {
                        SectionRow("Cards", cards, key = { it }) { card ->
                            Text(card, Modifier.width(140.dp).keepsFocus(isFirst = card == cards.first()).clickable {})
                        }
                    },
                    "card" to { Content("Card page") },
                ),
            ).use { screen ->
                screen.press(Key.DirectionRight, times = 9)
                screen.focused shouldBe "Card 10"
                val left = screen.leftOfFocus()
                repeat(2) {
                    screen.open("card")
                    screen.focused shouldBe "Card page 1"
                    screen.open("row")
                    screen.focused shouldBe "Card 10"
                    screen.leftOfFocus() shouldBe left
                }
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Card 9"
            }
        }

        fun homeAndMovie(model: () -> List<HomeSection>) =
            ScreenFixture(
                screens = mapOf(
                    "home" to { HomeScreen(homeModel.copy(sections = model()), {}, {}, {}, emptyFlow()) },
                    "movie" to { MediaScreen(movieModel, {}, {}, {}, {}) },
                ),
            )

        test("the focus follows a title that moved to the start while it was watched") {
            var sections by mutableStateOf(homeModel.sections)
            homeAndMovie { sections }.use { screen ->
                screen.press(Key.DirectionRight, times = 7)
                screen.focused shouldStartWith "Watching 8"
                screen.open("movie")
                val watching = sections.first()
                val watched = watching.cards[7]
                sections = listOf(watching.copy(cards = listOf(watched) + (watching.cards - watched))) + sections.drop(1)
                screen.open("home")
                screen.focused shouldStartWith "Watching 8"
                screen.press(Key.DirectionRight)
                screen.focused shouldStartWith "Watching 1"
            }
        }

        test("the focus stays in the row of a title that is gone") {
            var sections by mutableStateOf(homeModel.sections)
            homeAndMovie { sections }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Film"
                val focused = screen.focused
                screen.open("movie")
                val films = sections[1]
                sections = listOf(sections[0], films.copy(cards = films.cards.filter { it.title != focused }), sections[2])
                screen.open("home")
                screen.focused shouldStartWith "Film"
            }
        }

        test("the play key plays a title without opening it") {
            val played = mutableListOf<MediaLinkId>()
            val opened = mutableListOf<String>()
            ScreenFixture { HomeScreen(homeModel, { opened += it.value }, { played += it }, {}, emptyFlow()) }.use { screen ->
                screen.press(Key.MediaPlayPause)
                played shouldBe listOf(MediaLinkId("Watching 1"))
                screen.press(Key.DirectionDown)
                val film = screen.focused.shouldNotBeNull()
                screen.press(Key.MediaPlay)
                played.last() shouldBe MediaLinkId(film)
                played.size shouldBe 2
                opened.shouldBeEmpty()
            }
            // The key of a keyboard belongs to what plays music.
            ScreenFixture(isTelevision = false) { HomeScreen(homeModel, {}, { played += it }, {}, emptyFlow()) }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Watching 1"
                screen.press(Key.MediaPlayPause)
                played.size shouldBe 2
            }
        }

        test("the play key plays a track, but pauses music that plays") {
            val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist", 2020)
            val tracks = (1..2).map {
                MusicTrack(
                    id = MetadataId("$it"),
                    title = "Track $it",
                    artist = "Artist",
                    albumId = album.id,
                    album = album.title,
                    number = it,
                    duration = 3.minutes,
                    mediaLinkId = MediaLinkId("$it"),
                )
            }
            val model = AlbumScreenModel(MusicState.Loaded(MusicAlbumResponse(album, tracks)))
            val played = mutableListOf<Int>()
            var pauses = 0
            var isPlaying by mutableStateOf(false)
            ScreenFixture {
                Box(Modifier.pausesWithKey({ pauses += 1 }.takeIf { isPlaying })) {
                    AlbumScreen(model, null, { _, index -> played += index }, {}, {}, {})
                }
            }.use { screen ->
                screen.focused shouldBe "Play"
                screen.press(Key.MediaPlayPause)
                screen.press(Key.DirectionDown, times = 2)
                screen.press(Key.MediaPlayPause)
                played shouldBe listOf(0, 1)
                isPlaying = true
                screen.advance(100.milliseconds)
                screen.press(Key.MediaPlayPause)
                pauses shouldBe 1
                screen.press(Key.MediaPlay)
                played shouldBe listOf(0, 1, 1)
            }
        }

        test("details without anything to play or mark start at the menu") {
            val model = movieModel.copy(play = null, onStartOver = null, onSetWatched = null, isInWatchlist = null)
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { it.focused shouldBe "More" }
        }

        test("profiles start at the first one when the current one isn't among them") {
            val selected = mutableListOf<String>()
            val model = ProfilesScreenModel.Loaded(
                listOf(profile("Lea"), profile("Tom")),
                UserId("other"),
                onSelect = { selected += it.user.displayName },
            )
            ScreenFixture { ProfilesScreen(model, {}) }.use { screen ->
                screen.press(Key.DirectionCenter)
                selected shouldBe listOf("Lea")
            }
        }

        test("a wrong PIN leads back to its digits") {
            val tom = profile("Tom")
            val entered = mutableListOf<String>()
            var model by mutableStateOf(
                ProfilesScreenModel.Loaded(listOf(tom), tom.user.id, pinPrompt = PinPrompt(tom, onConfirm = { entered += it })),
            )
            ScreenFixture { ProfilesScreen(model, {}) }.use { screen ->
                fun fail() {
                    listOf(Key.One, Key.Two, Key.Three, Key.Four).forEach(screen::press)
                    screen.moveTo("Switch", Key.DirectionDown)
                    screen.press(Key.DirectionCenter)
                    model = model.copy(isSwitching = true)
                    screen.advance(500.milliseconds)
                    model = model.copy(isSwitching = false, pinPrompt = model.pinPrompt?.copy(error = "Incorrect PIN."))
                    screen.advance(500.milliseconds)
                    screen.focused shouldBe "1"
                    screen.names shouldContain "PIN, 0 digits"
                }
                // The message is the same the second time.
                repeat(2) { fail() }
                entered shouldBe listOf("1234", "1234")
            }
        }

        test("moving through the list of the settings shows its pages, but not those that are passed") {
            SettingsWindow().use { window ->
                val screen = window.screen
                screen.focused shouldBe "Movie 1"
                window.openSettings()
                screen.focused shouldBe "Account"
                screen.names shouldContain "Account 1"
                screen.names shouldNotContain "Search"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Playback"
                window.opened shouldBe listOf("playback")
                screen.names shouldContain "Playback 1"

                window.opened.clear()
                screen.hold(Key.DirectionDown, 120.milliseconds)
                window.opened.shouldBeEmpty()
                screen.advance(600.milliseconds)
                window.opened.size shouldBe 1
                settingPages.toMap()[window.opened.single()] shouldBe screen.focused
            }
        }

        test("who uses the app is above the settings, two presses from the first page") {
            SettingsWindow().use { window ->
                val screen = window.screen
                window.openSettings()
                screen.names shouldContain "Anna"
                screen.press(Key.DirectionUp, times = 2)
                screen.focused shouldBe "Switch"
                screen.press(Key.DirectionCenter)
                window.switches shouldBe 1
            }
        }

        test("right leads into the page that is shown and left back to the list, without the focus of another page") {
            SettingsWindow().use { window ->
                val screen = window.screen
                window.openSettings()
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Account 1"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Account 2"
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Account"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Playback 1"
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Playback"
                // The page isn't there yet.
                screen.hold(Key.DirectionDown, 40.milliseconds)
                window.opened.last() shouldBe "playback"
                screen.press(Key.DirectionRight)
                window.opened.last() shouldBe "subtitles"
                screen.focused shouldBe "Subtitles 1"
            }
        }

        test("back leads from the page of a result to that result") {
            SettingsWindow().use { window ->
                val screen = window.screen
                window.results = listOf("Playback speed", "Text size").zip(listOf("playback", "subtitles")) { title, page ->
                    SettingResult(title, null, listOf("Settings"), SettingPlace(page, null, title))
                }
                window.openSettings()
                screen.moveTo("Text size", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Subtitles 1"
                window.back()
                screen.focused shouldBe "Text size"
            }
        }

        test("back leads from a thing to its page, the list, the menu and then out of it") {
            SettingsWindow().use { window ->
                val screen = window.screen
                window.openSettings()
                screen.press(Key.DirectionRight)
                window.openThing()
                screen.focused shouldBe "Lights 1"
                window.back()
                screen.names shouldContain "Integrations 1"
                screen.focused shouldBe "Integrations 1"
                window.back()
                screen.focused shouldBe "Integrations"
                window.back()
                screen.names shouldNotContain "Integrations"
                screen.focused shouldBe "Settings"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Movie 1"
                // The menu can be used again as before.
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Home"
            }
        }

        test("a finger or mouse doesn't need the way through the list") {
            SettingsWindow(isTelevision = false).use { window ->
                val screen = window.screen
                screen.click("Settings")
                screen.names shouldContain "Back to Home"
                screen.click("Playback")
                window.opened shouldBe listOf("playback")
                screen.names shouldContain "Playback 1"
                window.back()
                screen.names shouldContain "Movie 1"
                screen.names shouldNotContain "Back to Home"

                screen.click("Settings")
                screen.click("Back to Home")
                screen.names shouldContain "Movie 1"
            }
        }

        test("back on the home screen asks before the app is closed") {
            var closes = 0
            var backs = 0
            var canGoBack by mutableStateOf(true)
            var closeHint by mutableStateOf<String?>("Your music will keep playing.")
            ScreenFixture(
                navigation = { onTabClick ->
                    val model = AppUiModel(
                        screen = HomeScreenModel.Loading,
                        showTabs = true,
                        selectedTab = Routes.Home,
                        screenKeys = listOf("home"),
                        openScreenKeys = emptySet(),
                        onSelectTab = {},
                        navigate = {},
                        replace = {},
                        goBack = { backs++ },
                        canGoBack = canGoBack,
                    )
                    HandleBack(model, isListOpen = false, onScrollToTop = {}, onCloseApp = { closes++ }, closeHint = closeHint)
                    SideNavigation(Routes.Home, onTabClick = onTabClick)
                },
                screens = mapOf("home" to { Content("Movie") }),
            ).use { screen ->
                // To the menu first, as on every tab.
                screen.goBack()
                screen.focused shouldBe "Home"
                screen.goBack()
                backs shouldBe 1
                canGoBack = false
                screen.advance(100.milliseconds)
                screen.goBack()
                screen.names shouldContain "Close AnyStream?"
                screen.names shouldContain "Your music will keep playing."
                closeHint = null
                screen.advance(100.milliseconds)
                screen.names shouldNotContain "Your music will keep playing."
                screen.focused shouldBe "Cancel"
                screen.press(Key.DirectionCenter)
                screen.names shouldNotContain "Close AnyStream?"
                screen.focused shouldBe "Home"
                repeat(2) { screen.goBack() }
                screen.names shouldNotContain "Close AnyStream?"
                closes shouldBe 0
                screen.goBack()
                screen.moveTo("Close", Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                closes shouldBe 1
                backs shouldBe 1
            }
        }

        test("the question about a link has the focus again when signing out has failed") {
            var isSigningOut by mutableStateOf(false)
            ScreenFixture {
                LinkPromptDialog(
                    LinkPrompt(
                        server = "https://other.local",
                        currentServer = "https://test.local",
                        onSwitchServer = {},
                        onOpenHere = {},
                        onDismiss = {},
                        isSigningOut = isSigningOut,
                    ),
                )
            }.use { screen ->
                screen.focused shouldBe "Cancel"
                isSigningOut = true
                screen.advance(500.milliseconds)
                isSigningOut = false
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Cancel"
            }
        }

        test("text is large enough for the distance of a TV, and smaller elsewhere") {
            fun typography(isTelevision: Boolean): Typography {
                var typography: Typography? = null
                ScreenFixture(isTelevision = isTelevision) { typography = MaterialTheme.typography }.close()
                return typography.shouldNotBeNull()
            }

            fun Typography.small() = listOf(bodySmall, labelMedium, titleSmall, bodyMedium, titleMedium).map { it.fontSize }
            typography(isTelevision = true).small() shouldBe listOf(15.sp, 14.sp, 16.sp, 16.sp, 17.sp)
            typography(isTelevision = false).small() shouldBe listOf(13.sp, 12.sp, 14.sp, 14.sp, 15.sp)
        }

        test("the keys for captions and stop work in the player, whose controls keep away from the edges") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.press(Key.Captions)
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Normal"
                screen.press(Key.Back)
                screen.advance(1.seconds)
                screen.focused shouldBe "Pause"
                screen.boundsOf(CLOSE_PLAYER).left shouldBeGreaterThanOrEqual 48f
                screen.boundsOf(PLAYBACK_OPTIONS).right shouldBeLessThanOrEqual 912f
                screen.closes shouldBe 0
                screen.press(Key.MediaStop)
                screen.closes shouldBe 1
            }
        }

        test("options that a key opened over the picture lead back to the picture") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.advance(6.seconds)
                screen.press(Key.Captions)
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Normal"
                screen.press(Key.Back)
                screen.advance(500.milliseconds)
                screen.areControlsVisible shouldBe false
                // The controls appear, but the arrows still seek.
                screen.press(Key.MediaPause)
                screen.advance(500.milliseconds)
                screen.areControlsVisible shouldBe true
                screen.press(Key.DirectionRight)
                screen.advance(1.seconds)
                screen.player.seeks shouldBe listOf(10.minutes + 10.seconds)
            }
        }

        test("another title that is up next is played with the arrows and OK") {
            val others = listOf(card("Other 1"), card("Other 2"))
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540, continueWatching = others).use { screen ->
                screen.player.seekTo(37.minutes)
                screen.advance(1.seconds)
                screen.press(Key.DirectionDown)
                screen.advance(500.milliseconds)
                val other = screen.focused.shouldNotBeNull()
                other shouldStartWith "Other"
                screen.press(Key.DirectionCenter)
                screen.playedOthers shouldBe listOf(MediaLinkId(other))
            }
        }
    })
