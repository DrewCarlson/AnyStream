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

import anystream.client.json
import anystream.models.CollectionId
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.TagId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvPlayback
import anystream.presentation.settings.things.ThingKind
import anystream.routing.OverviewPage
import anystream.routing.PlaceRequest
import anystream.routing.Routes
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.elementNames
import kotlin.time.Duration.Companion.minutes

private val library = LibraryId("library")
private val show = Routes.Details(MetadataId("show"))
private val episode = Routes.Details(MetadataId("episode"))
private val player = Routes.Player(MediaLinkId("file"), UserListId("list"), startAt = 5.minutes)
private val user = UserId("user")

private val allRoutes: List<Routes> = listOf(
    Routes.Album(MetadataId("album")),
    Routes.Artist(MetadataId("artist")),
    Routes.Audiobook(MetadataId("book")),
    Routes.AudiobookGroup(library, "A/B", isSeries = true),
    Routes.Book(MetadataId("book")),
    Routes.BookAuthor("Ann Writer"),
    Routes.BookSeries(library, "Series"),
    Routes.Collection(CollectionId("collection")),
    Routes.Collections(library),
    show,
    Routes.History,
    Routes.Home,
    Routes.Libraries,
    Routes.Library(library),
    Routes.LiveTv,
    Routes.Login,
    Routes.MusicPlaylist(UserListId("list")),
    Routes.MusicPlaylists,
    Routes.NewEpisodes,
    Routes.NewTitle("wire:movie:77"),
    Routes.Overview(OverviewPage.FILES),
    Routes.PairingScanner(),
    Routes.Person(TagId("person")),
    Routes.PlayWhenReady("wire:movie:77", isStored = false),
    player,
    Routes.PlayingDetails(PlaybackSessionId("session")),
    Routes.Playlist(UserListId("list")),
    Routes.Playlists,
    Routes.Podcast(MetadataId("podcast")),
    Routes.Podcasts,
    Routes.ProblemReports,
    Routes.Profiles,
    Routes.ReadBook(MetadataId("book"), MediaLinkId("file")),
    Routes.Requests,
    Routes.RequestsToReview,
    Routes.Saved,
    Routes.Search,
    Routes.Downloads,
    Routes.Settings,
    Routes.SettingsPage("libraries"),
    Routes.SettingsThing("integrations", ThingKind.WEBHOOK, "lights"),
    Routes.SignUp,
    Routes.Stats,
    Routes.Watchlist,
    Routes.Welcome,
)

private fun router(vararg stack: Routes = arrayOf(Routes.Home)) = ComposeRouter(OpenScreens.of(stack.toList()))

private val tvPlayback = TvPlayback(
    channel = TvChannel("channel", "Cinema"),
    airing = TvAiring("airing", "channel", start = 0, end = 60_000, title = "Movie"),
    now = 0,
    position = 0,
    file = MediaLinkId("file"),
)

class ComposeRouterTest :
    FunSpec({
        test("another program only replaces the player of a channel that is still open") {
            val router = router()
            router.pushRoute(Routes.LiveTv)
            val first = Routes.Player(MediaLinkId("file"), airing = tvPlayback)
            val next = Routes.Player(MediaLinkId("next"), airing = tvPlayback)
            router.replaceAiring(first) shouldBe false
            router.screens.stack shouldContainExactly listOf(Routes.Home, Routes.LiveTv)
            router.pushRoute(first)
            router.replaceAiring(next) shouldBe true
            router.screens.stack shouldContainExactly listOf(Routes.Home, Routes.LiveTv, next)
            router.replaceTop(player)
            router.replaceAiring(first) shouldBe false
            router.screens.stack.last() shouldBe player
        }

        test("every tab keeps its pages, and is closed by selecting it again") {
            val router = router()
            router.pushRoute(show)
            router.selectTab(Routes.Search)
            router.pushRoute(show)
            router.pushRoute(episode)
            router.screens.keys() shouldBe
                setOf("home/home", "home/media/show", "search/search", "search/media/show", "search/media/episode")

            router.selectTab(Routes.Home)
            router.screens.stack shouldContainExactly listOf(Routes.Home, show)
            router.selectTab(Routes.Home)
            router.screens.stack shouldContainExactly listOf(Routes.Home)
            router.selectTab(Routes.Search)
            router.screens.stack shouldContainExactly listOf(Routes.Search, show, episode)
        }

        test("back closes the pages of a tab, then leads to home and then out of the app") {
            val router = router()
            router.selectTab(Routes.Libraries)
            router.pushRoute(show)
            router.popCurrentRoute() shouldBe true
            router.screens.stack shouldContainExactly listOf(Routes.Libraries)
            router.screens.canGoBack shouldBe true
            router.popCurrentRoute() shouldBe true
            router.screens.tab shouldBe Routes.Home
            router.screens.canGoBack shouldBe false
            router.popCurrentRoute() shouldBe false
        }

        test("a library can be a tab of its own, which is saved and leads back to home") {
            val router = router()
            val tab = Routes.Library(library)
            router.selectTab(tab)
            router.pushRoute(show)
            router.screens.library shouldBe tab
            val saved = SavedScreens.of(user, router.screens).shouldNotBeNull().encode()
            SavedScreens.decode(saved).shouldNotBeNull().toOpenScreens() shouldBe router.screens
            router.selectTab(Routes.Search)
            router.screens.library.shouldBeNull()
            router.selectTab(tab)
            router.screens.stack shouldContainExactly listOf(tab, show)
            repeat(2) { router.popCurrentRoute() shouldBe true }
            router.screens.tab shouldBe Routes.Home
        }

        test("a page is only open once in a tab, and links to a tab select it") {
            val router = router()
            listOf(show, episode, show).forEach(router::pushRoute)
            router.screens.stack shouldContainExactly listOf(Routes.Home, show)
            router.pushRoute(Routes.Libraries)
            router.screens.tab shouldBe Routes.Libraries
            router.screens.stacks[Routes.Home] shouldBe listOf(Routes.Home, show)
        }

        test("another library replaces the open one, but never the first page of the tab") {
            val router = router(Routes.Libraries)
            val other = Routes.Library(LibraryId("other"))
            router.replaceTop(Routes.Library(library))
            router.screens.stack shouldContainExactly listOf(Routes.Libraries, Routes.Library(library))
            router.replaceTop(other)
            router.screens.stack shouldContainExactly listOf(Routes.Libraries, other)
        }

        test("a player ends when a shortcut opens another tab") {
            val router = router()
            router.pushRoute(show)
            router.pushRoute(player)
            router.openTab(listOf(Routes.Libraries, Routes.Saved))
            router.screens.stack shouldContainExactly listOf(Routes.Libraries, Routes.Saved)
            router.screens.stacks[Routes.Home] shouldBe listOf(Routes.Home, show)
        }

        test("pages of the settings replace each other in their tab, with the pages between them") {
            val router = router(Routes.Settings)
            val webhook = Routes.SettingsThing("integrations", ThingKind.WEBHOOK, "lights")
            val stream = Routes.PlayingDetails(PlaybackSessionId("session"))
            listOf(
                Routes.SettingsPage("libraries") to listOf(Routes.SettingsPage("libraries")),
                webhook to listOf(Routes.SettingsPage("integrations"), webhook),
                Routes.Overview(OverviewPage.FILES) to listOf(Routes.SettingsPage("overview"), Routes.Overview(OverviewPage.FILES)),
                stream to listOf(Routes.SettingsPage("overview"), stream),
            ).forEach { (route, above) ->
                router.pushRoute(route)
                router.screens.stack shouldContainExactly listOf(Routes.Settings) + above
            }
            router.popCurrentRoute() shouldBe true
            router.screens.stack.last() shouldBe Routes.SettingsPage("overview")
            router.pushRoute(show)
            router.screens.stack.last() shouldBe show
            router.pushRoute(Routes.Settings)
            router.screens.stack shouldContainExactly listOf(Routes.Settings)
        }

        test("leaving the settings returns to where they were opened, however many pages are open") {
            val router = router()
            router.selectTab(Routes.Search)
            router.pushRoute(show)
            router.selectTab(Routes.Settings)
            router.pushRoute(Routes.SettingsThing("integrations", ThingKind.WEBHOOK, "lights"))
            router.screens.routeBeforeSettings shouldBe show
            router.leaveSettings()
            router.screens.tab shouldBe Routes.Search
            router.screens.stack shouldContainExactly listOf(Routes.Search, show)
            // They open again where the user left them.
            router.selectTab(Routes.Settings)
            router.screens.settingsPages
                .shouldNotBeNull()
                .last() shouldBe
                Routes.SettingsThing("integrations", ThingKind.WEBHOOK, "lights")
        }

        test("a page of the settings that another tab leads to is closed there") {
            val router = router()
            router.pushRoute(show)
            router.pushRoute(Routes.SettingsPage("home"))
            router.pushRoute(Routes.SettingsPage("playback"))
            router.screens.stack shouldContainExactly listOf(Routes.Home, show, Routes.SettingsPage("playback"))
            router.screens.settingsPages shouldBe listOf(Routes.SettingsPage("playback"))
            router.screens.routeBeforeSettings shouldBe show
            router.leaveSettings()
            router.screens.stack shouldContainExactly listOf(Routes.Home, show)
            router.screens.settingsPages.shouldBeNull()
        }

        test("the server opens in the settings, and back leads to where the user was") {
            val router = router(Routes.Libraries)
            router.openSettings(Routes.Overview(OverviewPage.ACTIVITY))
            router.screens.stack shouldContainExactly
                listOf(Routes.Settings, Routes.SettingsPage("overview"), Routes.Overview(OverviewPage.ACTIVITY))
            router.leaveSettings()
            router.screens.tab shouldBe Routes.Libraries
        }

        test("the page that is shown beside the list is the last one, and is only opened once it is used") {
            val router = router(Routes.Settings)
            router.screens.lastSettingsPage shouldBe Routes.SettingsPage("account")
            router.pushRoute(Routes.SettingsPage("playback", PlaceRequest("device.skip")))
            router.popCurrentRoute() shouldBe true
            router.screens.lastSettingsPage.place.id
                .shouldBeNull()
            router.keepShownPage(isListBeside = false)
            router.screens.stack shouldContainExactly listOf(Routes.Settings)
            router.keepShownPage(isListBeside = true)
            router.screens.stack shouldContainExactly listOf(Routes.Settings, Routes.SettingsPage("playback"))
        }

        test("a page of the settings is open once, also with another place") {
            listOf(Routes.Settings, Routes.Home).forEach { tab ->
                val router = router(tab)
                val places = listOf(PlaceRequest(null), PlaceRequest("a"), PlaceRequest("b"), PlaceRequest("b"))
                places.forEach { place ->
                    router.pushRoute(Routes.SettingsPage("libraries", place))
                    router.screens.stack shouldContainExactly listOf(tab, Routes.SettingsPage("libraries"))
                    (router.screens.stack.last() as Routes.SettingsPage).place shouldBeSameInstanceAs place
                }
            }
        }

        test("the place in the settings isn't saved, and the old downloads don't become those of the server") {
            val page = Routes.SettingsPage("libraries", PlaceRequest("secret-place"))
            val text = json.encodeToString<Routes>(page)
            text shouldNotContain "secret-place"
            (json.decodeFromString<Routes>(text) as Routes.SettingsPage).place.id.shouldBeNull()
            json.encodeToString<Routes>(Routes.Downloads) shouldBe """{"type":"server-downloads"}"""
            // What older versions have stored for the list of what is on the device.
            shouldThrow<SerializationException> { json.decodeFromString<Routes>("""{"type":"anystream.routing.Routes.Downloads"}""") }
        }

        test("a deleted page is closed in every tab") {
            val router = router()
            val playlist = Routes.Playlist(UserListId("list"))
            router.pushRoute(playlist)
            router.selectTab(Routes.Libraries)
            listOf(Routes.Playlists, playlist).forEach(router::pushRoute)
            router.closeDeleted(playlist, list = Routes.Playlists)
            router.screens.stack shouldContainExactly listOf(Routes.Libraries, Routes.Playlists)
            router.screens.stacks[Routes.Home] shouldBe listOf(Routes.Home)
        }

        test("signing out and in closes all tabs") {
            val router = router()
            router.selectTab(Routes.Search)
            router.replaceStack(Routes.LOGIN_STACK)
            router.screens.keys() shouldBe setOf("welcome/welcome", "welcome/login")
            router.popCurrentRoute() shouldBe true
            router.screens.canGoBack shouldBe false
            router.selectTab(Routes.Home)
            router.screens shouldBe OpenScreens.of(listOf(Routes.Home))
        }

        test("all tabs are saved, without what would start by itself") {
            val router = router()
            router.pushRoute(show)
            router.selectTab(Routes.Libraries)
            router.pushRoute(episode)
            router.pushRoute(player)
            val saved = SavedScreens.of(user, router.screens).shouldNotBeNull().encode()
            SavedScreens.decode(saved).shouldNotBeNull().toOpenScreens() shouldBe OpenScreens(
                tab = Routes.Libraries,
                stacks = mapOf(Routes.Libraries to listOf(Routes.Libraries, episode), Routes.Home to listOf(Routes.Home, show)),
            )
            SavedScreens.of(null, router.screens).shouldBeNull()
            SavedScreens.of(user, OpenScreens.of(Routes.LOGIN_STACK)).shouldBeNull()
        }

        test("what another version of the app has saved is ignored") {
            val home = json.encodeToString<Routes>(Routes.Home)
            listOf(
                "",
                "[]",
                """{"userId":"user","routes":[$home]}""",
                """{"userId":"user","stacks":[]}""",
                """{"userId":"user","stacks":[[]]}""",
                """{"userId":"user","stacks":[[${json.encodeToString<Routes>(show)}]]}""",
                """{"userId":"user","stacks":[[{"type":"anystream.routing.Routes.Gone"}]]}""",
                // It was a tab before the settings.
                """{"userId":"user","stacks":[[{"type":"anystream.routing.Routes.Profile"}],[$home]]}""",
            ).forEach { SavedScreens.decode(it).shouldBeNull() }
        }

        test("every route can be saved") {
            val names = Routes
                .serializer()
                .descriptor
                .getElementDescriptor(1)
                .elementNames
                .map { if (it == "server-downloads") "Downloads" else it.substringAfterLast('.') }
            allRoutes.map { it::class.simpleName } shouldContainExactlyInAnyOrder names
            allRoutes.forEach { route ->
                json.decodeFromString<Routes>(json.encodeToString(route)) shouldBe route
            }
        }
    })
