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
package anystream.presentation

import anystream.client.pairing.NearbyPairing
import anystream.client.pairing.NearbyPairingAnswer
import anystream.client.pairing.NearbyPairingCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

private const val SECRET = "0123456789abcdef012345"
private const val KEY_ID = "0123456789abcdef01234a"
internal const val NEARBY_CODE = "anystream-pair:1:$SECRET:$KEY_ID:4000:192.168.0.7"

/** @param answer of the device that a phone has scanned. */
internal class FakeNearbyPairing(
    var answer: NearbyPairingAnswer? = null,
) : NearbyPairing {
    /** The servers that were sent. */
    val sent = mutableListOf<String>()

    /** What happens when a phone tells this device a server. */
    val receiver = CompletableDeferred<suspend (serverUrl: String) -> NearbyPairingAnswer>()

    override fun codes(onServer: suspend (serverUrl: String) -> NearbyPairingAnswer): Flow<String?> =
        flow {
            receiver.complete(onServer)
            emit(NEARBY_CODE)
            awaitCancellation()
        }

    override suspend fun send(
        code: NearbyPairingCode,
        serverUrl: String,
    ): NearbyPairingAnswer? {
        sent += serverUrl
        return answer
    }
}
