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
package anystream.service.logs

import anystream.di.ServerScope
import anystream.models.api.ServerLogEntry
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.Appender
import ch.qos.logback.core.AppenderBase
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.slf4j.LoggerFactory
import kotlin.time.Instant

private const val MAX_ENTRIES = 1_500

/** Kept apart, as a scan of a library would push them out. */
private const val MAX_PROBLEMS = 500
private const val MAX_MESSAGE_LENGTH = 4_000
private const val MAX_STACK_TRACE_LENGTH = 12_000

/** Remembers the newest messages in memory, without secrets. */
@SingleIn(ServerScope::class)
@Inject
class ServerLogs(
    redactor: LogRedactor,
    scope: CoroutineScope,
) {
    private val appender = LogMemory(redactor)

    init {
        attachAppender(scope, "memory", appender)
    }

    /** The oldest first, see [LogMemory.find]. */
    fun find(
        after: Long,
        onlyProblems: Boolean,
    ): List<ServerLogEntry> = appender.find(after, onlyProblems)
}

/** Adds the [appender] to all loggers until the [scope] ends. */
internal fun attachAppender(
    scope: CoroutineScope,
    name: String,
    appender: Appender<ILoggingEvent>,
) {
    val context = LoggerFactory.getILoggerFactory() as LoggerContext
    val root = context.getLogger(Logger.ROOT_LOGGER_NAME)
    appender.context = context
    appender.name = name
    appender.start()
    root.addAppender(appender)
    scope.coroutineContext[Job]?.invokeOnCompletion {
        root.detachAppender(appender)
        appender.stop()
    }
}

internal class LogMemory(
    private val redactor: LogRedactor,
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxProblems: Int = MAX_PROBLEMS,
) : AppenderBase<ILoggingEvent>() {
    private val entries = ArrayDeque<ServerLogEntry>()
    private val problems = ArrayDeque<ServerLogEntry>()

    /** Starts with the time, so that clients notice the entries of a server that started again. */
    private var nextId = System.currentTimeMillis()

    override fun append(event: ILoggingEvent) {
        val isProblem = event.level.isGreaterOrEqual(Level.WARN)
        if (!isProblem && (!event.level.isGreaterOrEqual(Level.INFO) || event.isTransportLog)) return
        val message = event.formattedMessage.orEmpty().clean(MAX_MESSAGE_LENGTH)
        val stackTrace = event.throwableProxy?.let { ThrowableProxyUtil.asString(it).clean(MAX_STACK_TRACE_LENGTH) }
        synchronized(entries) {
            val target = if (isProblem) problems else entries
            if (target.size == if (isProblem) maxProblems else maxEntries) target.removeFirst()
            target += ServerLogEntry(
                id = nextId++,
                timestamp = Instant.fromEpochMilliseconds(event.timeStamp),
                level = event.level.levelStr,
                logger = event.loggerName.substringAfterLast('.'),
                message = message,
                stackTrace = stackTrace,
            )
        }
    }

    fun find(
        after: Long,
        onlyProblems: Boolean,
    ): List<ServerLogEntry> =
        synchronized(entries) { if (onlyProblems) problems.toList() else entries + problems }
            .filter { it.id > after }
            .sortedBy { it.id }

    /** Cut first for speed, and again so that no secret is left which was cut in two. */
    private fun String.clean(maxLength: Int) = redactor.redact(take(maxLength * 2)).take(maxLength)
}

/** These would describe how they were sent themselves. */
internal val ILoggingEvent.isTransportLog: Boolean
    get() = loggerName.startsWith("io.ktor.") || loggerName.startsWith("io.netty.")
