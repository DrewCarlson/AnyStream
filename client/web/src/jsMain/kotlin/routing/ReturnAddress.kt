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

import kotlinx.browser.sessionStorage

private const val KEY = "RETURN_ADDRESS"
private val ONBOARDING = listOf("/login", "/signup")

/** Where the user wanted to go before signing in, for this tab. That can lead over the page of an identity provider. */
internal object ReturnAddress {
    val current: String? get() = sessionStorage.getItem(KEY)

    fun keep(address: String) {
        // Two slashes would lead to another server.
        if (!address.startsWith("//") && ONBOARDING.none(address::startsWith)) sessionStorage.setItem(KEY, address)
    }

    fun take(): String? = current.also { sessionStorage.removeItem(KEY) }
}
