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
package anystream.activity

import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.service.tasks.TaskReport
import anystream.service.tasks.TaskRun
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ServerTaskSourceTest :
    FunSpec({
        val start = Instant.fromEpochSeconds(1_800_000_000)

        fun createRun(
            problem: String? = null,
            isRequested: Boolean = false,
            report: TaskReport.() -> Unit = {},
        ) = TaskRun(start, start + 1.minutes, TaskReport().apply(report), problem, isRequested)

        test("only tasks that did something, failed or were requested are worth telling") {
            createRun().toEntry("Delete unused files").shouldBeNull()
            createRun { removed = 12 }.toEntry("Delete unused files").shouldNotBeNull().run {
                kind shouldBe ActivityKind.SERVER_TASK
                name shouldBe "Delete unused files"
                result shouldBe ActivityResult.DONE
                removed shouldBe 12
                finishedAt shouldBe start + 1.minutes
            }
            createRun { isWorthTelling = true }.toEntry("Back up").shouldNotBeNull()
            createRun(isRequested = true).toEntry("Back up").shouldNotBeNull()
            createRun(problem = "Broken").toEntry("Back up").shouldNotBeNull().result shouldBe ActivityResult.FAILED
        }
    })
