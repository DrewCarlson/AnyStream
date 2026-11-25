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

import anystream.config.AnyStreamConfig
import anystream.library.observability.NotificationBus
import anystream.models.api.Notification
import anystream.service.logs.LogRedactor
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.LoggingEvent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class ServerLogNotifierTest :
    FunSpec({
        test("log producer emits formatted messages and excludes transport feedback") {
            val bus = NotificationBus()
            val context = LoggerContext()
            val appender = NotificationLogAppender(bus, LogRedactor(AnyStreamConfig())).apply {
                this.context = context
                start()
            }
            try {
                coroutineScope {
                    val event = async(start = CoroutineStart.UNDISPATCHED) {
                        withTimeout(2_000) { bus.events.first() as Notification.ServerLog }
                    }
                    appender.doAppend(LoggingEvent("test", context.getLogger("io.ktor.websocket"), Level.INFO, "secret token", null, null))
                    appender.doAppend(
                        LoggingEvent("test", context.getLogger("anystream.test"), Level.WARN, "Processed {} items", null, arrayOf(3)),
                    )
                    event.await().also {
                        it.level shouldBe "WARN"
                        it.message shouldBe "Processed 3 items"
                    }
                }
            } finally {
                appender.stop()
                context.stop()
            }
        }
    })
