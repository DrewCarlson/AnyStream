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
package anystream.routing

import anystream.FakeRouter
import anystream.models.MetadataId
import anystream.models.api.WatchGroupId
import anystream.settle
import anystream.util.findAppLink
import app.softwork.routingcompose.BrowserRouter
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.browser.sessionStorage
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ReturnAddressTest {
    @AfterTest
    fun cleanUp() = sessionStorage.clear()

    /** Loading a page of an identity provider in between keeps nothing but the storage. */
    private fun addressAfterLogin(vararg pages: String): String {
        pages.forEach { page ->
            val router = FakeRouter(page)
            WebRouter(router).replaceStack(Routes.LOGIN_STACK)
            assertEquals(listOf("/login"), router.opened)
        }
        val router = FakeRouter("/login")
        WebRouter(router).replaceStack(listOf(Routes.Home))
        return router.opened.single()
    }

    @Test
    fun signingInLeadsToThePageThatWasOpened() {
        assertEquals("/library/movies?sort=title", addressAfterLogin("/library/movies?sort=title"))
        // It is only used once.
        assertEquals("/home", addressAfterLogin())
    }

    @Test
    fun theLoginItselfIsNoPageToReturnTo() {
        assertEquals("/media/movie", addressAfterLogin("/media/movie", "/login", "/signup?inviteCode=a"))
        assertEquals("/home", addressAfterLogin("/login"))
    }

    @Test
    fun anotherServerIsNoPageToReturnTo() {
        assertEquals("/home", addressAfterLogin("//evil.example/x"))
    }

    @Test
    fun onlySigningInReturns() {
        assertEquals("/home", addressAfterLogin())
        WebRouter(FakeRouter("/playlists/list")).replaceStack(Routes.LOGIN_STACK)
        // After deleting a playlist.
        val router = FakeRouter("/playlists/other")
        WebRouter(router).replaceStack(listOf(Routes.Home, Routes.Settings, Routes.Playlists))
        assertEquals(listOf("/playlists"), router.opened)
        assertEquals("/playlists/list", addressAfterLogin())
    }

    @Test
    fun theAddressOfTheBrowserReturnsWithoutTheLoginInItsHistory() =
        runTest {
            val original = window.location.pathname + window.location.search
            window.history.replaceState(null, "", "/library/movies?sort=title")
            val root = document.createElement("div")
            lateinit var router: Router
            val composition = renderComposable(root) { BrowserRouter("/") { noMatch { router = Router.current } } }
            settle()
            val pages = window.history.length
            WebRouter(router).replaceStack(Routes.LOGIN_STACK)
            assertEquals("/login", window.location.pathname)
            WebRouter(router).replaceStack(listOf(Routes.Home))
            assertEquals("/library/movies?sort=title", window.location.pathname + window.location.search)
            assertEquals(pages, window.history.length)
            composition.dispose()
            window.history.replaceState(null, "", original)
        }

    @Test
    fun onlyTitlesOpenInTheApp() {
        val link = findAppLink("/media/movie?a=b")!!
        assertEquals(DeepLink(MetadataId("movie"), window.location.origin), parseDeepLink(link))
        val invitation = findAppLink("/media/movie?a=b&group=0a1b2c3d4e")!!
        assertEquals(DeepLink(MetadataId("movie"), window.location.origin, groupId = WatchGroupId("0a1b2c3d4e")), parseDeepLink(invitation))
        listOf(null, "/home", "/media/", "/media/a/b", "/media/a#b", "/library/movies").forEach { assertEquals(null, findAppLink(it), it) }
    }
}
