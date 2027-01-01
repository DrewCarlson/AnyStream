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

interface CommonRouter {
    fun replaceTop(route: Routes)

    /**
     * Shows another program in the player of a channel.
     *
     * @return false when the user has left that player.
     */
    fun replaceAiring(route: Routes.Player): Boolean = false

    fun pushRoute(route: Routes)

    fun replaceStack(routes: List<Routes>)

    fun popCurrentRoute(): Boolean

    /**
     * Leaves [route], whose content is gone.
     *
     * @param list where the others are, null to go back.
     */
    fun closeDeleted(
        route: Routes,
        list: Routes? = null,
    ) {
        if (list == null) popCurrentRoute() else replaceStack(listOf(list))
    }
}
