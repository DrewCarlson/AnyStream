/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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

import anystream.models.api.TvPlayback
import anystream.playFromPlaylist
import anystream.playTitle
import app.softwork.routingcompose.Router
import io.ktor.http.encodeURLPathPart
import kotlinx.browser.window

// TODO: BrowserRouter is not customizable and can only push routes,
//  a custom Router utilizing window.history.state data can emulate
//  a full BackStack.
class WebRouter(
    private val router: Router,
    private val onTune: (TvPlayback) -> Unit = {},
) : CommonRouter {
    override fun replaceTop(route: Routes) {
        router.navigate(route.address, replace = true)
    }

    override fun pushRoute(route: Routes) {
        // The player has no address, it is on top of every page.
        if (route is Routes.Player) {
            val playlistId = route.playlistId
            val airing = route.airing
            when {
                airing != null -> onTune(airing)
                playlistId != null -> playFromPlaylist(route.mediaLinkId, playlistId)
                else -> playTitle(route.mediaLinkId)
            }
            return
        }
        router.navigate(route.address)
    }

    override fun replaceStack(routes: List<Routes>) {
        // Links lead to their page once the user has signed in.
        val address = when (routes) {
            Routes.LOGIN_STACK -> null.also { ReturnAddress.keep(router.currentPath.toString()) }
            listOf(Routes.Home) -> ReturnAddress.take()
            else -> null
        }
        router.navigate(address ?: routes.last().address, replace = true)
    }

    override fun popCurrentRoute(): Boolean {
        window.history.back()
        return true
    }
}

/** The page of the route in the browser. */
internal val Routes.address: String
    get() = if (this is Routes.NewTitle) newTitleAddress(remoteId) else "/$path"

/** The page of a title that the server doesn't have yet. */
internal fun newTitleAddress(remoteId: String): String = "/title/${remoteId.encodeURLPathPart()}"
