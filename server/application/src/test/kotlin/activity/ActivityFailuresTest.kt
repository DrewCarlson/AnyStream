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

import anystream.db.BackgroundFailure
import anystream.db.BackgroundFailureDao
import anystream.jobs.LoudnessScheduler
import anystream.jobs.MarkerScheduler
import anystream.jobs.PreviewScheduler
import anystream.models.MediaLinkId
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivityKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlin.time.Instant

class ActivityFailuresTest :
    FunSpec({
        val id = MediaLinkId("a")
        val time = Instant.fromEpochSeconds(1)

        test("failures don't show where the files are") {
            val dao = mockk<BackgroundFailureDao> {
                coEvery { find(ActivityKind.PREVIEWS) } returns
                    listOf(BackgroundFailure(id, "/movies/Movie/Movie.mkv", "Movies", "broken", time))
            }
            ActivityFailures(dao, mockk(), mockk(), mockk()).list(ActivityKind.PREVIEWS) shouldBe
                listOf(ActivityFailure(id, ActivityKind.PREVIEWS, "Movie.mkv", "Movies", "broken", time))
        }

        test("only the files of one kind of work are tried once more") {
            val dao = mockk<BackgroundFailureDao>(relaxUnitFun = true) {
                coEvery { findIds(ActivityKind.MARKERS) } returns listOf(id)
                coEvery { findIds(ActivityKind.LOUDNESS) } returns emptyList()
            }
            val previews = mockk<PreviewScheduler>()
            val markers = mockk<MarkerScheduler>(relaxUnitFun = true)
            val loudness = mockk<LoudnessScheduler>()
            val failures = ActivityFailures(dao, previews, markers, loudness)
            failures.retry(ActivityKind.MARKERS)
            // One that fails again right away must not be forgotten.
            coVerifyOrder {
                dao.delete(ActivityKind.MARKERS, listOf(id))
                markers.retry(listOf(id))
            }
            failures.retry(ActivityKind.LOUDNESS)
            coVerify(exactly = 1) { dao.delete(any(), any()) }
        }
    })
