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
package anystream.client.pairing

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Tells a device in the same network which server to use, without typing its address.
 *
 * A phone only sends the address. The device then gets a pairing code from that server like any other, which the phone approves
 * there, so nothing that signs in ever goes from one to the other.
 */
interface NearbyPairing {
    /**
     * Waits for phones while it is collected, and gives the codes to show. Null while there is no network.
     *
     * @param onServer gets the address of the server. Only one is handled at a time.
     */
    fun codes(onServer: suspend (serverUrl: String) -> NearbyPairingAnswer): Flow<String?>

    /** Null when the device can't be reached. */
    suspend fun send(
        code: NearbyPairingCode,
        serverUrl: String,
    ): NearbyPairingAnswer?
}

@Serializable
sealed class NearbyPairingAnswer {
    /** The device has reached the server, and waits until this code is approved there. */
    @Serializable
    @SerialName("waiting")
    data class Waiting(
        val pairingCode: String,
    ) : NearbyPairingAnswer()

    @Serializable
    @SerialName("server_unreachable")
    data object ServerUnreachable : NearbyPairingAnswer()

    /** It is signing in already. */
    @Serializable
    @SerialName("busy")
    data object Busy : NearbyPairingAnswer()
}
