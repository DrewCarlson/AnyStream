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
import anystream.models.api.Notification
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AcquisitionNotifierTest :
    FunSpec({
        val db by bindTestDatabase()
        val scope by bindForTest({ CoroutineScope(SupervisorJob() + Dispatchers.Default) }, { it.cancel() })

        test("many changes at once become two notifications, at the start and after them") {
            val states = AcquisitionStates(AcquisitionDao(db), Clock.System)
            val bus = NotificationBus()
            val received = CopyOnWriteArrayList<Notification>()
            scope.launch(start = CoroutineStart.UNDISPATCHED) { bus.events.collect { received += it } }
            AcquisitionNotifier(states, bus, scope)

            states.add(createAcquisition("first"), emptyList())
            eventually(5.seconds) { received.size shouldBe 1 }
            repeat(20) { states.add(createAcquisition("other $it"), emptyList()) }
            eventually(5.seconds) { received.size shouldBe 2 }
            delay(1_200.milliseconds)
            received.toSet() shouldBe setOf(Notification.AcquisitionsChanged)
            // The last ones can have come after the second notification when the test is slow.
            (received.size <= 3) shouldBe true
        }
    })
