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
package anystream.library.observability

import anystream.models.MetadataId
import anystream.models.api.Notification
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

class NotificationBusTest :
    FunSpec({
        test("a subscriber that falls behind is told to resync") {
            val bus = NotificationBus()
            val gate = CompletableDeferred<Unit>()
            val received = Channel<Notification>(Channel.UNLIMITED)
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                bus.events.collect {
                    gate.await()
                    received.send(it)
                }
            }
            repeat(1_000) { bus.emit(Notification.MediaProcessingStarted(MetadataId("m$it"))) }
            gate.complete(Unit)
            val events = withTimeout(5.seconds) {
                buildList {
                    while (true) {
                        val next = received.receive()
                        add(next)
                        if (next == Notification.MediaProcessingStarted(MetadataId("m999"))) break
                    }
                }
            }
            collector.cancel()
            events shouldContain Notification.ResyncRequired
            events.size shouldBe events.distinct().size
        }

        test("a subscriber that keeps up never sees a resync") {
            val bus = NotificationBus()
            val received = Channel<Notification>(Channel.UNLIMITED)
            val collector = launch(start = CoroutineStart.UNDISPATCHED) { bus.events.collect { received.send(it) } }
            repeat(10) {
                bus.emit(Notification.MediaProcessingStarted(MetadataId("m$it")))
                received.receive() shouldBe Notification.MediaProcessingStarted(MetadataId("m$it"))
            }
            collector.cancel()
        }
    })
