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
package anystream.commands

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

class WorkerOutcomeTest :
    FunSpec({

        test("fold runs success branch on Success") {
            val outcome: WorkerOutcome<Int> = WorkerOutcome.Success(42)
            val result = outcome.fold(onSuccess = { "ok=$it" }, onFailure = { "err=$it" })
            result shouldBe "ok=42"
        }

        test("fold runs failure branch on Failure") {
            val outcome: WorkerOutcome<Int> = WorkerOutcome.Failure.UnsupportedMediaKind
            val result = outcome.fold(onSuccess = { "ok" }, onFailure = { "err" })
            result shouldBe "err"
        }

        test("map transforms success") {
            val outcome: WorkerOutcome<Int> = WorkerOutcome.Success(7)
            outcome.map { it * 2 } shouldBe WorkerOutcome.Success(14)
        }

        test("map preserves failure identity") {
            val failure = WorkerOutcome.Failure.NoLibraryForTarget
            val outcome: WorkerOutcome<Int> = failure
            outcome.map { it * 2 } shouldBe failure
        }

        test("flatMap chains success") {
            val outcome: WorkerOutcome<Int> = WorkerOutcome.Success(3)
            val chained = outcome.flatMap { WorkerOutcome.Success(it.toString()) }
            chained shouldBe WorkerOutcome.Success("3")
        }

        test("flatMap short-circuits on failure") {
            val outcome: WorkerOutcome<Int> = WorkerOutcome.Failure.NoProcessorForMediaKind
            var transformCalled = false
            val chained = outcome.flatMap {
                transformCalled = true
                WorkerOutcome.Success(it.toString())
            }
            transformCalled shouldBe false
            chained shouldBe WorkerOutcome.Failure.NoProcessorForMediaKind
        }

        test("flatMap can transition success to failure") {
            val outcome: WorkerOutcome<Int> = WorkerOutcome.Success(1)
            val chained: WorkerOutcome<String> = outcome.flatMap { WorkerOutcome.Failure.ParserFailure("nope") }
            chained.shouldBeInstanceOf<WorkerOutcome.Failure.ParserFailure>().reason shouldBe "nope"
        }

        test("a provider that isn't ready is asked again") {
            WorkerOutcome.Failure.NotReady("wire", retryAt = 1, message = "loading").isRetriable shouldBe true
        }

        test("ProviderFailure carries provider id even when cause is dropped") {
            val outcome: WorkerOutcome<Nothing> = WorkerOutcome.Failure.ProviderFailure(
                providerId = "wire",
                cause = IllegalStateException("boom"),
            )
            (outcome as WorkerOutcome.Failure.ProviderFailure).providerId shouldBe "wire"
        }

        test("Cancelled carries originating job id") {
            val outcome: WorkerOutcome<Nothing> = WorkerOutcome.Failure.Cancelled(JobId(99))
            (outcome as WorkerOutcome.Failure.Cancelled).byJobId shouldBe JobId(99)
        }

        test("Cancelled allows null job id") {
            val outcome: WorkerOutcome<Nothing> = WorkerOutcome.Failure.Cancelled()
            (outcome as WorkerOutcome.Failure.Cancelled).byJobId shouldBe null
        }
    })
