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
package anystream.service.user

import anystream.data.UserLogin
import anystream.models.SessionId
import anystream.models.api.PairingMessage
import anystream.util.secureRandom
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val PAIRING_SECRET_BYTES = 28
private val PAIRING_TIMEOUT = 60.seconds

/** @param sessionId of the device that approved the [login], it must not have been signed out until it is used. */
class PairingApproval(
    val login: UserLogin,
    val sessionId: SessionId,
)

/** The codes of devices waiting to be paired, and of paired devices that didn't create their session yet. */
class PairingCodes(
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    private class Entry(
        val message: PairingMessage,
        val approval: PairingApproval? = null,
    )

    private val codes = ExpiringMap<Entry>(PAIRING_TIMEOUT, timeSource)

    fun start(): String {
        val code = UUID.randomUUID().toString().lowercase()
        codes.put(code, Entry(PairingMessage.Idle))
        return code
    }

    operator fun get(code: String): PairingMessage? = codes[code]?.message

    fun authorize(
        code: String,
        approval: PairingApproval,
    ) {
        val message = PairingMessage.Authorized(
            pairingCode = code,
            secret = secureRandom.nextBytes(PAIRING_SECRET_BYTES).toHexString(),
            userId = approval.login.user.id.value,
        )
        codes.put(code, Entry(message, approval))
    }

    fun fail(code: String) = codes.put(code, Entry(PairingMessage.Failed))

    /** A code can only be used once, also with a wrong [secret]. */
    fun redeem(
        code: String,
        secret: String,
    ): PairingApproval? {
        val entry = codes.remove(code) ?: return null
        return entry.approval?.takeIf { (entry.message as? PairingMessage.Authorized)?.secret == secret }
    }

    fun remove(code: String) {
        codes.remove(code)
    }
}
