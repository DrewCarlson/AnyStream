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
package anystream.util

import anystream.db.SettingsDao
import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.server.application.ApplicationCall

/** Tells who is at home, everyone else uses the upload of the internet connection. */
@SingleIn(ServerScope::class)
@Inject
class HomeNetwork(
    private val settings: SettingsDao,
    private val trustedProxies: TrustedProxies,
) {
    suspend fun isAtHome(call: ApplicationCall): Boolean = isAtHome(trustedProxies.clientAddress(call))

    /** Who can't be identified isn't at home. */
    internal suspend fun isAtHome(client: ClientAddress): Boolean {
        val address = parseAddress(client.address)
        if (client.isProxy || address == null) return false
        val networks = splitNetworks(settings.getPlainText("streaming.local_networks", default = ""))
        return networks.any { text -> parseNetwork(text)?.contains(address) == true }
    }
}

/** The parts of a text like `10.0.0.0/8, ::1`. */
internal fun splitNetworks(text: String): List<String> =
    text
        .trim('"')
        .split(',')
        .map(String::trim)
        .filter(String::isNotEmpty)
