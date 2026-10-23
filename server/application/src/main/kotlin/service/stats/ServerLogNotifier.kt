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
package anystream.service.stats

import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.models.api.Notification
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.slf4j.LoggerFactory

@SingleIn(ServerScope::class)
@Inject
class ServerLogNotifier(
    bus: NotificationBus,
    scope: CoroutineScope,
) {
    init {
        val context = LoggerFactory.getILoggerFactory() as LoggerContext
        val root = context.getLogger(Logger.ROOT_LOGGER_NAME)
        val appender = NotificationLogAppender(bus).apply {
            this.context = context
            name = "notifications"
            start()
        }
        root.addAppender(appender)
        scope.coroutineContext[Job]?.invokeOnCompletion {
            root.detachAppender(appender)
            appender.stop()
        }
    }
}

internal class NotificationLogAppender(
    private val bus: NotificationBus,
) : AppenderBase<ILoggingEvent>() {
    override fun append(event: ILoggingEvent) {
        // Exclude transport logs to prevent feedback loops and token exposure.
        if (event.loggerName.startsWith("io.ktor.") || event.loggerName.startsWith("io.netty.")) return
        bus.tryEmit(
            Notification.ServerLog(
                level = event.level.levelStr,
                timestamp = event.timeStamp,
                message = event.formattedMessage,
                markers = event.markerList?.map { it.name }.orEmpty(),
            ),
        )
    }
}
