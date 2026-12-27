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
package anystream.acquisition

import anystream.db.AcquisitionDao
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AcquisitionStatesTest :
    FunSpec({
        val db by bindTestDatabase()

        test("others hear of changes that were saved, and only of those") {
            val clock = TestClock()
            val states = AcquisitionStates(AcquisitionDao(db), clock)
            val changes = mutableListOf<Pair<AcquisitionState?, AcquisitionState>>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                states.changes.collect { changes += it.previous to it.acquisition.state }
            }
            val download = createAcquisition("a", infoHash = "hash")
            states.add(download, emptyList()) shouldBe true
            states.add(createAcquisition("b", infoHash = "hash"), emptyList()) shouldBe false
            states.move(download.id, AcquisitionState.IMPORTING, AcquisitionState.SEEDING).shouldBeNull()

            states.setWaiting(download, AcquisitionWaitingReason.CLIENT_UNREACHABLE)
            clock.advance(5.minutes)
            val failed = states.move(download.id, AcquisitionState.SENDING, AcquisitionState.FAILED, AcquisitionReason.NO_METADATA)
            failed.shouldNotBeNull().finishedAt shouldBe download.createdAt + 5.minutes

            eventually(5.seconds) { changes shouldHaveSize 3 }
            collector.cancel()
            changes shouldContainExactly listOf(
                null to AcquisitionState.SENDING,
                AcquisitionState.SENDING to AcquisitionState.SENDING,
                AcquisitionState.SENDING to AcquisitionState.FAILED,
            )
        }
    })
