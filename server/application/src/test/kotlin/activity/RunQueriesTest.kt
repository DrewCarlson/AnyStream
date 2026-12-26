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

import anystream.commands.JobId
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.library.jobs.JobProblem
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.TargetKind
import anystream.models.Directory
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.ProblemCode
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class RunQueriesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val jobs by bindForTest({ SqliteJobDao(db) })
        val queries by bindForTest({ RunQueries(db, SettingsDao(db)) })
        val now = Clock.System
            .now()
            .toEpochMilliseconds()
            .toInstant()
        val time = now.toEpochMilliseconds()

        suspend fun enqueue(
            directory: Directory,
            file: MediaLinkId,
        ): JobId =
            jobs.enqueue(
                NewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = file.value,
                    targetPath = "/${directory.libraryId}/${directory.id}/$file",
                    libraryId = checkNotNull(directory.libraryId),
                    directoryId = directory.id,
                    nextAttemptAt = time,
                ),
            )

        suspend fun addFailedFile(problem: JobProblem): JobId {
            val directory = library.addDirectory(MediaKind.MOVIE)
            val file = library.addFile(library.addMovie("movie", hasFile = false), directory = directory)
            val run = enqueue(directory, file)
            checkNotNull(jobs.claim(Stage.IDENTIFY, "test", time))
            jobs.fail(run, "Failed", time, retryAt = problem.retryAt, terminal = problem.code.needsAttention, problem = problem)
            return run
        }

        test("a run waits for the provider until its next attempt, which can start right away") {
            val until = now + 4.minutes
            val run = addFailedFile(JobProblem(ProblemCode.WAITING_FOR_DETAILS, retryAt = until.toEpochMilliseconds()))
            queries.findWaits(listOf(run)) shouldBe mapOf(run to until)
            queries.startNow(listOf(run), now)
            queries.findWaits(listOf(run)) shouldBe mapOf(run to now)
            queries.findAttention().count shouldBe 0
            // Its run already tells that.
            queries.findLaterAttempt(now).shouldBeNull()
        }

        test("a run with new work doesn't wait") {
            val directory = library.addDirectory(MediaKind.MOVIE)
            val run = enqueue(directory, library.addFile(library.addMovie("movie", hasFile = false), directory = directory))
            queries.findWaits(listOf(run)).shouldBeEmpty()
            queries.findWaits(emptyList()).shouldBeEmpty()
        }

        test("files that need a decision are counted with the time of the newest") {
            addFailedFile(JobProblem(ProblemCode.NO_MATCH))
            queries.findAttention() shouldBe Attention(1, now)
            queries.findLaterAttempt(now).shouldBeNull()
        }

        test("files that wait for their details are tried again later, unless it takes very long") {
            addFailedFile(JobProblem(ProblemCode.WAITING_FOR_DETAILS, retryAt = (now + 30.minutes).toEpochMilliseconds()))
            queries.findLaterAttempt(now).shouldNotBeNull().run {
                (at > now) shouldBe true
                since shouldBe now
            }
            queries.findLaterAttempt(now - 5.hours).shouldBeNull()
        }

        test("only files that were found since then are new, without those of other libraries") {
            val directory = library.addDirectory(MediaKind.MOVIE)
            val libraryId = checkNotNull(directory.libraryId)
            library.addFile(library.addMovie("movie", hasFile = false), directory = directory)
            queries.hasNewFiles(libraryId, since = now) shouldBe true
            queries.hasNewFiles(libraryId, since = Clock.System.now() + 1.minutes) shouldBe false
            queries.hasNewFiles(checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId), since = now) shouldBe false
        }

        test("only titles that are refreshed by the schedule are due") {
            library.addMovie("movie")
            library.addShow("show", mapOf(1 to 2))
            db.update(METADATA).set(METADATA.NEXT_REFRESH_AT, time).awaitFirstOrNull()
            queries.countDueTitles(now) shouldBe 2
            queries.countDueTitles(now - 1.minutes) shouldBe 0
        }
    })
