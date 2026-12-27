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
import anystream.routing.Routes
import anystream.routing.ServerPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.descriptors.elementNames
import kotlin.time.Duration.Companion.minutes

private val library = LibraryId("library")
private val show = Routes.Details(MetadataId("show"))
private val episode = Routes.Details(MetadataId("episode"))
private val player = Routes.Player(MediaLinkId("file"), UserListId("list"), startAt = 5.minutes)
private val user = UserId("user")

private val allRoutes: List<Routes> = listOf(
    Routes.Account,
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
    Routes.Downloads,
    Routes.History,
    Routes.Home,
    Routes.HomeSettings,
    Routes.Libraries,
    Routes.Library(library),
    Routes.Login,
    Routes.MusicPlaylist(UserListId("list")),
    Routes.MusicPlaylists,
    Routes.NewEpisodes,
    Routes.PairingScanner,
    Routes.Person(TagId("person")),
    Routes.PlaybackSettings,
    player,
    Routes.PlayingDetails(PlaybackSessionId("session")),
    Routes.Playlist(UserListId("list")),
    Routes.Playlists,
    Routes.Podcast(MetadataId("podcast")),
    Routes.Podcasts,
    Routes.ProblemReports,
    Routes.Profile,
    Routes.Profiles,
    Routes.ReadBook(MetadataId("book"), MediaLinkId("file")),
    Routes.Search,
    Routes.Server(ServerPage.LIBRARIES),
    Routes.SignUp,
    Routes.Stats,
    Routes.SubtitleSettings,
    Routes.Watchlist,
    Routes.Welcome,
)

private fun router(vararg stack: Routes = arrayOf(Routes.Home)) = ComposeRouter(OpenScreens.of(stack.toList()))

class ComposeRouterTest :
    FunSpec({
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
            router.openTab(listOf(Routes.Libraries, Routes.Downloads))
            router.screens.stack shouldContainExactly listOf(Routes.Libraries, Routes.Downloads)
            router.screens.stacks[Routes.Home] shouldBe listOf(Routes.Home, show)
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
            ).forEach { SavedScreens.decode(it).shouldBeNull() }
        }

        test("every route can be saved") {
            val names = Routes
                .serializer()
                .descriptor
                .getElementDescriptor(1)
                .elementNames
                .map { it.substringAfterLast('.') }
            allRoutes.map { it::class.simpleName } shouldContainExactlyInAnyOrder names
            allRoutes.forEach { route ->
                json.decodeFromString<Routes>(json.encodeToString(route)) shouldBe route
            }
        }
    })
