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
package anystream.service.plugins

import anystream.models.api.PluginFailure
import anystream.plugin.api.UserMessageException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Of each plugin. Calls wait, and time out, when it blocks all of them. */
private const val THREADS = 8
private const val MAX_PROBLEM_LENGTH = 500
private val CALL_TIMEOUT = 30.seconds

/** After so many calls in a row without an answer, the server doesn't ask for a while. */
internal const val TIMEOUT_LIMIT = 3
private val PAUSE = 5.minutes

/**
 * What went wrong in a plugin.
 *
 * @param isForUsers whether the plugin wrote the [message] for users. Others can contain anything.
 */
internal class PluginException(
    override val message: String,
    val isForUsers: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Calls a plugin in its own threads. The caller always gets an answer or a [PluginException] in time, even when the
 * plugin blocks a thread forever or throws something that would end a coroutine of the server.
 */
internal class PluginRunner(
    id: String,
    private val name: String,
    classLoader: ClassLoader,
    private val timeout: Duration = CALL_TIMEOUT,
) : AutoCloseable {
    private val logger = LoggerFactory.getLogger("plugin.$id")

    private val executor =
        ThreadPoolExecutor(THREADS, THREADS, 1, TimeUnit.MINUTES, LinkedBlockingQueue()) { work ->
            Thread(work, "plugin-$id").apply {
                isDaemon = true
                contextClassLoader = classLoader
            }
        }.apply { allowCoreThreadTimeOut(true) }

    private val job = SupervisorJob()
    private val scope = CoroutineScope(
        job + executor.asCoroutineDispatcher() + CoroutineExceptionHandler { _, e -> fail("Its background work", e) },
    )

    /** For the plugin, which can cancel it without ending the calls of the server. */
    val pluginScope = CoroutineScope(scope.coroutineContext + SupervisorJob(job))

    private val timeouts = AtomicInteger()

    @Volatile
    private var pause: TimeMark? = null

    @Volatile
    var lastFailure: PluginFailure? = null
        private set

    /**
     * @param work names it for administrators, like "The search".
     * @throws PluginException when the plugin fails, doesn't answer in time, or didn't several times before.
     */
    suspend fun <T> call(
        work: String,
        block: suspend () -> T,
    ): T {
        if (pause?.hasNotPassedNow() == true) throw PluginException("The plugin $name isn't used for some minutes, as it didn't answer.")
        val result = callOnce(timeout, block)
        if (result == null) {
            if (timeouts.incrementAndGet() >= TIMEOUT_LIMIT) {
                timeouts.set(0)
                pause = TimeSource.Monotonic.markNow() + PAUSE
            }
            throw fail(work, timeout)
        }
        timeouts.set(0)
        return result.getOrElse { throw fail(work, it) }
    }

    /** Like [call], but always tries it. For what is allowed to take another time. */
    suspend fun <T> callAlways(
        work: String,
        timeout: Duration,
        block: suspend () -> T,
    ): T {
        val result = callOnce(timeout, block) ?: throw fail(work, timeout)
        return result.getOrElse { throw fail(work, it) }
    }

    /** Null when it takes too long. */
    private suspend fun <T> callOnce(
        timeout: Duration,
        block: suspend () -> T,
    ): Result<T>? {
        // Not the result of the coroutine itself, which has none as long as the plugin ignores that it was cancelled.
        val result = CompletableDeferred<Result<T>>(job)
        // Also catches what would mean outside that the server cancelled something.
        val call = scope.launch { result.complete(runCatching { block() }) }
        return try {
            withTimeoutOrNull(timeout) { result.await() }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw PluginException("The plugin $name was stopped.", cause = e)
        } finally {
            call.cancel()
            result.cancel()
        }
    }

    private fun fail(
        work: String,
        timeout: Duration,
    ): PluginException {
        logger.warn("{} of the plugin '{}' took longer than {}", work, name, timeout)
        return remember("$work took longer than $timeout.", null)
    }

    private fun fail(
        work: String,
        error: Throwable,
    ): PluginException {
        if (error is UserMessageException) {
            logger.info("{} of the plugin '{}' wasn't possible: {}", work, name, error.message)
            return PluginException(error.message, isForUsers = true, cause = error)
        }
        val cause = (error as? InvocationTargetException)?.targetException ?: error
        logger.warn("{} of the plugin '{}' failed", work, name, cause)
        return remember("$work failed: $cause".take(MAX_PROBLEM_LENGTH), cause)
    }

    private fun remember(
        problem: String,
        cause: Throwable?,
    ): PluginException {
        lastFailure = PluginFailure(Clock.System.now(), problem)
        return PluginException(problem, cause = cause)
    }

    /** Whatever still runs is cancelled and interrupted. */
    override fun close() {
        job.cancel()
        executor.shutdownNow()
    }
}
