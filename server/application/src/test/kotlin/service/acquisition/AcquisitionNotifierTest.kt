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
package anystream.service.acquisition

import anystream.acquisition.AcquisitionStates
import anystream.db.AcquisitionDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.library.observability.NotificationBus
import anystream.models.MetadataId
import anystream.models.api.Notification
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AcquisitionNotifierTest :
    FunSpec({
        val db by bindTestDatabase()
        val scope by bindForTest({ CoroutineScope(SupervisorJob() + Dispatchers.Default) }, { it.cancel() })

        fun createNotifier(
            states: AcquisitionStates,
            bus: NotificationBus,
            wantedItems: Flow<Set<MetadataId>> = emptyFlow(),
            stored: Flow<MetadataId> = emptyFlow(),
            automation: Flow<Unit> = emptyFlow(),
        ) = AcquisitionNotifier(
            states = states,
            wantedItems = mockk { every { changes } returns wantedItems.shareIn(scope, SharingStarted.Lazily) },
            wantedDownloads = mockk { every { changes } returns stored.shareIn(scope, SharingStarted.Lazily) },
            automation = mockk { every { changes } returns automation.shareIn(scope, SharingStarted.Lazily) },
            bus = bus,
            scope = scope,
        )

        test("many changes at once become two notifications, at the start and after them") {
            val states = AcquisitionStates(AcquisitionDao(db), Clock.System)
            val bus = NotificationBus()
            val received = CopyOnWriteArrayList<Notification>()
            scope.launch(start = CoroutineStart.UNDISPATCHED) { bus.events.collect { received += it } }
            createNotifier(states, bus)

            states.add(createAcquisition("first"), emptyList())
            eventually(5.seconds) { received.size shouldBe 1 }
            repeat(20) { states.add(createAcquisition("other $it"), emptyList()) }
            eventually(5.seconds) { received.size shouldBe 2 }
            delay(1_200.milliseconds)
            received.toSet() shouldBe setOf(Notification.AcquisitionsChanged)
            // The last ones can have come after the second notification when the test is slow.
            (received.size <= 3) shouldBe true
        }

        test("wanted movies, suggestions and the mode are told as well") {
            val movie = MetadataId("movie")
            for (kind in 0..2) {
                val bus = NotificationBus()
                val received = CopyOnWriteArrayList<Notification>()
                scope.launch(start = CoroutineStart.UNDISPATCHED) { bus.events.collect { received += it } }
                createNotifier(
                    states = AcquisitionStates(AcquisitionDao(db), Clock.System),
                    bus = bus,
                    wantedItems = if (kind == 0) flowOf(setOf(movie)) else emptyFlow(),
                    stored = if (kind == 1) flowOf(movie) else emptyFlow(),
                    automation = if (kind == 2) flowOf(Unit) else emptyFlow(),
                )
                eventually(5.seconds) { received.toList() shouldBe listOf(Notification.AcquisitionsChanged) }
            }
        }
    })
