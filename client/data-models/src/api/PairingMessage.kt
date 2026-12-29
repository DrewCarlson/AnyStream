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
package anystream.models.api

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

@Serializable
sealed class PairingMessage {
    @Serializable
    data object Idle : PairingMessage()

    @Poko
    @Serializable
    class Started(
        val pairingCode: String,
        /** Whether the server finds the code in a [PairingLink] of an app that sends all of it. */
        val acceptsLinks: Boolean = false,
    ) : PairingMessage()

    /** Somebody is being asked whether to sign in the device. Only sent to those who want to know the details. */
    @Serializable
    data object Scanned : PairingMessage()

    @Poko
    @Serializable
    class Authorized(
        val pairingCode: String,
        val secret: String,
        val userId: String,
    ) : PairingMessage()

    @Serializable
    data object Failed : PairingMessage()

    /** Somebody refused it. Others get [Failed]. */
    @Serializable
    data object Declined : PairingMessage()
}

/** A device that waits for somebody to approve its code. */
@Poko
@Serializable
class PairingDevice(
    /** What the device calls itself, so it can be anything. Null when it doesn't tell, like the [client]. */
    val name: String? = null,
    val client: String? = null,
    /** Whether it is certainly in another network than the one who asks. */
    val isElsewhere: Boolean = false,
)
