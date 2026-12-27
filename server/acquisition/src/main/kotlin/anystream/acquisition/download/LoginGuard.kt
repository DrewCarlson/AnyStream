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
package anystream.acquisition.download

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/** The client doesn't talk to the server for a while, which isn't always the fault of the present password. */
internal class LoginBlockedException(
    message: String,
) : DownloadClientException(DownloadClientProblem.LOGIN_REFUSED, message)

/** Stops asking after a refused login, as clients block an address after a few wrong ones. */
internal class LoginGuard(
    private val blockedFor: Duration = 10.minutes,
    private val time: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    private class Refusal(
        val error: DownloadClientException,
        /** Null when only a check can end it. */
        val end: ComparableTimeMark?,
    )

    @Volatile
    private var refusal: Refusal? = null
    private val signingIn = Mutex()

    /** @param isCheck to try again although it was refused before. */
    suspend fun <T> ask(
        isCheck: Boolean = false,
        request: suspend () -> T,
    ): T {
        if (!isCheck) throwIfRefused()
        return try {
            request().also { refusal = null }
        } catch (e: DownloadClientException) {
            remember(e)
            throw e
        }
    }

    /**
     * Signs in with [request], one after the other. Those that had to wait for a login that was refused don't try it again.
     *
     * @param isNeeded false when the one before has signed in for all of them.
     */
    suspend fun signIn(
        isCheck: Boolean,
        isNeeded: () -> Boolean,
        request: suspend () -> Unit,
    ) = signingIn.withLock {
        if (!isNeeded()) return@withLock
        if (!isCheck) throwIfRefused()
        try {
            request()
        } catch (e: DownloadClientException) {
            // Before the next one gets its turn.
            remember(e)
            throw e
        }
    }

    private fun throwIfRefused() {
        val refused = refusal ?: return
        if (refused.end?.hasPassedNow() != true) throw DownloadClientException(refused.error.problem, refused.error.message.orEmpty())
    }

    private fun remember(error: DownloadClientException) {
        if (error.problem != DownloadClientProblem.LOGIN_REFUSED && error.problem != DownloadClientProblem.KEY_TOO_LIMITED) return
        refusal = Refusal(error, if (error is LoginBlockedException) time.markNow() + blockedFor else null)
    }
}
