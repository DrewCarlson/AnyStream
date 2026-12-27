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
package anystream.service.acquisition

import anystream.acquisition.provider.HostCheck
import anystream.util.isPublic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.time.Duration.Companion.seconds

/** Most answers take some milliseconds, and a tracker without one doesn't work anyway. */
private val ANSWER_TIME = 5.seconds

/** Asks for the addresses of a name. */
internal class OwnNetworkCheck(
    private val findAddresses: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : HostCheck {
    override suspend fun isInOwnNetwork(host: String): Boolean {
        val addresses = withTimeoutOrNull(ANSWER_TIME) {
            runInterruptible(Dispatchers.IO) {
                try {
                    findAddresses(host)
                } catch (_: UnknownHostException) {
                    emptyList()
                }
            }
        }
        return addresses.orEmpty().any { !it.isPublic() }
    }
}
