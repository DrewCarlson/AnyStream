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
package anystream.metadata.providers.wire

import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpHeaders
import io.ktor.http.fromHttpToGmtDate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import wire.client.WireNotReadyException
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.channels.UnresolvedAddressException
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val FIRST_DELAY = 5.seconds
private val MAX_DELAY = 5.minutes

/** Nobody asks for more, it would only be a mistake. */
private val MAX_ASKED_DELAY = 1.days
private val LOOKUP_AGAIN_AFTER = 1.hours

/** So many errors for different questions mean that Wire itself doesn't work. */
private const val MAX_FAILURES = 5
private const val MAX_WAITS = 1000

/** Wire is still loading the answer or can't be reached, and shouldn't be asked before [retryAt]. */
internal class WireWaitingException(
    val retryAt: Instant,
    val isLoading: Boolean,
    cause: Throwable? = null,
) : Exception(if (isLoading) "The details are still being loaded" else "The metadata service isn't available right now", cause)

/**
 * Remembers what Wire wasn't ready for, so that all files of a show wait together and only one of them asks again. While
 * Wire can't be reached, nobody asks for anything.
 */
internal class WireWaits(
    private val random: Random = Random,
    private val now: () -> Instant = Clock.System::now,
) {
    private class Wait {
        val lock = Mutex()
        var attempts = 0
        var until = Instant.DISTANT_PAST
        var isLoading = false
    }

    private val service = Wait()
    private val waits = LinkedHashMap<String, Wait>()
    private var failures = 0

    /**
     * Asks the [question], or waits for somebody else who does.
     *
     * @param ignoresPause for users who search, as they don't come back later.
     * @param isOptional for what titles can do without, so that its errors never stop the others.
     * @throws WireWaitingException when there is no answer yet. Real errors are thrown as they are.
     */
    suspend fun <T> ask(
        key: String,
        ignoresPause: Boolean = false,
        isOptional: Boolean = false,
        question: suspend () -> T,
    ): T {
        val wait = synchronized(waits) {
            val known = waits.remove(key) ?: Wait()
            waits[key] = known
            if (waits.size > MAX_WAITS) waits.remove(waits.keys.first())
            known
        }
        return wait.lock.withLock {
            check(wait)
            if (!ignoresPause) check(service)
            try {
                question().also { answered(key) }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (!e.isTemporary()) {
                    answered(key)
                    throw e
                }
                throw postpone(wait, e, isOptional)
            }
        }
    }

    private fun check(wait: Wait) =
        synchronized(waits) {
            if (now() < wait.until) throw WireWaitingException(wait.until, wait.isLoading)
        }

    private fun answered(key: String) =
        synchronized(waits) {
            waits.remove(key)
            failures = 0
            service.attempts = 0
            service.until = Instant.DISTANT_PAST
        }

    private fun postpone(
        wait: Wait,
        e: Exception,
        isOptional: Boolean,
    ): WireWaitingException =
        synchronized(waits) {
            val isLoading = e is WireNotReadyException
            val asked = e.askedDelay(now())
            if (isLoading) {
                failures = 0
            } else if (!isOptional) {
                failures++
            }
            delay(wait, asked, isLoading)
            if (!isOptional && (e.isAboutService() || failures >= MAX_FAILURES)) delay(service, asked, isLoading = false)
            WireWaitingException(maxOf(wait.until, service.until), isLoading, e)
        }

    private fun delay(
        wait: Wait,
        asked: Duration,
        isLoading: Boolean,
    ) {
        val time = now()
        // Requests that were sent together fail together.
        if (time >= wait.until) wait.attempts++
        val growing = minOf(FIRST_DELAY * (1 shl (wait.attempts - 1).coerceIn(0, 10)), MAX_DELAY)
        // Never earlier than asked, and not at the same time as all others.
        val duration = maxOf(asked, growing) * (1 + random.nextDouble() / 5)
        wait.until = maxOf(wait.until, time + duration)
        wait.isLoading = isLoading
    }
}

/** Whether the same question can have an answer later. */
internal fun Throwable.isTemporary(): Boolean =
    when (this) {
        is WireNotReadyException, is IOException, is UnresolvedAddressException -> true
        is ResponseException -> response.status.value.let { it in setOf(408, 425, 429) || it >= 500 }
        else -> false
    }

/** When a book or an album can be looked up again, null for errors that stay. Nobody waits for them. */
internal fun Throwable.lookUpAgainAfter(): Duration? =
    when {
        this is WireNotReadyException -> retryAfter
        isTemporary() -> LOOKUP_AGAIN_AFTER
        else -> null
    }

/** Other titles would have the same error, while a single one can take too long. */
private fun Throwable.isAboutService(): Boolean =
    when (this) {
        is ResponseException -> response.status.value.let { it == 429 || it == 503 }
        is WireNotReadyException, is HttpRequestTimeoutException, is SocketTimeoutException -> false
        else -> true
    }

private fun Throwable.askedDelay(now: Instant): Duration {
    val asked = when (this) {
        is WireNotReadyException -> retryAfter
        is ResponseException -> response.headers[HttpHeaders.RetryAfter]?.let { parseRetryAfter(it, now) }
        else -> null
    }
    return (asked ?: Duration.ZERO).coerceIn(Duration.ZERO, MAX_ASKED_DELAY)
}

/** In seconds, or a date. */
private fun parseRetryAfter(
    value: String,
    now: Instant,
): Duration? =
    value.trim().toLongOrNull()?.seconds
        ?: runCatching { Instant.fromEpochMilliseconds(value.fromHttpToGmtDate().timestamp) - now }.getOrNull()
