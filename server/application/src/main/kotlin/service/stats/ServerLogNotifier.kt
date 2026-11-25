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
import anystream.service.logs.LogRedactor
import anystream.service.logs.attachAppender
import anystream.service.logs.isTransportLog
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope

@SingleIn(ServerScope::class)
@Inject
class ServerLogNotifier(
    bus: NotificationBus,
    redactor: LogRedactor,
    scope: CoroutineScope,
) {
    init {
        attachAppender(scope, "notifications", NotificationLogAppender(bus, redactor))
    }
}

internal class NotificationLogAppender(
    private val bus: NotificationBus,
    private val redactor: LogRedactor,
) : AppenderBase<ILoggingEvent>() {
    override fun append(event: ILoggingEvent) {
        if (event.isTransportLog) return
        bus.tryEmit(
            Notification.ServerLog(
                level = event.level.levelStr,
                timestamp = event.timeStamp,
                message = redactor.redact(event.formattedMessage),
                markers = event.markerList?.map { it.name }.orEmpty(),
            ),
        )
    }
}
