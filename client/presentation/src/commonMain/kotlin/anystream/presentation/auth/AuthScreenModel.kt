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
package anystream.presentation.auth

import anystream.presentation.core.ScreenModel
import anystream.routing.Routes

interface AuthScreenModel : ScreenModel

enum class AuthScreenType {
    LOGIN,
    SIGNUP,
    ;

    companion object {
        fun fromRoute(route: Routes): AuthScreenType {
            return when (route) {
                Routes.Login -> LOGIN
                Routes.SignUp -> SIGNUP
                else -> error("$route is not and auth route")
            }
        }
    }
}

/** Why no server was found at the [address]. */
internal fun serverUrlProblem(address: String): String =
    if (address.trim().run { startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true) }) {
        "Can't find an AnyStream server at this address."
    } else {
        "The address has to start with http:// or https://."
    }
