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

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.importing.CopyActivity
import anystream.db.AcquisitionDao
import anystream.db.ActivityHistoryDao
import anystream.db.TestLibrary
import anystream.db.WorkTargetDao
import anystream.db.bindForTest
import anystream.db.bindPooledTestDatabase
import anystream.db.createAcquisition
import anystream.models.AcquisitionId
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ContentAccess
import anystream.models.CopyStep
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivityState
import anystream.models.api.ActivityWaitingReason
import anystream.models.api.ClientDownloadState
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AcquisitionSourceTest :
    FunSpec({
        val db by bindPooledTestDatabase()
        val titles by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ AcquisitionDao(db) })
        val states by bindForTest({ AcquisitionStates(dao, Clock.System) })
        val history by bindForTest({ ActivityHistory(ActivityHistoryDao(db)) })
        val scope by bindForTest({ CoroutineScope(SupervisorJob() + Dispatchers.Default) }, { it.cancel() })

        val copies by bindForTest({ CopyActivity() })

        fun createSource(acquisitions: AcquisitionDao = dao) =
            AcquisitionSource(states, acquisitions, history, copies, WorkTargetDao(db), Clock.System, scope)

        suspend fun add(
            id: String,
            state: AcquisitionState,
            change: AcquisitionRow.() -> AcquisitionRow = { this },
        ): AcquisitionRow {
            val movie: MetadataId = titles.addMovie("movie of $id")
            val library: LibraryId = titles.libraryId(MediaKind.MOVIE)
            val row = createAcquisition(id, movie, library, state).copy(createdAt = Clock.System.now()).change()
            states.add(row, listOf(movie))
            return row
        }

        test("only what is loaded or imported is work, with the progress of all together") {
            add("first", AcquisitionState.DOWNLOADING) { copy(sizeBytes = 100, leftBytes = 25) }
            val oldest = add("second", AcquisitionState.DOWNLOADING) {
                copy(sizeBytes = 300, leftBytes = 275, createdAt = createdAt - 5.minutes)
            }
            add("unknown size", AcquisitionState.CHECKING)
            add("checked again", AcquisitionState.CHECKING) { copy(isSuperseded = true) }
            add("paused", AcquisitionState.DOWNLOADING) { copy(clientState = ClientDownloadState.PAUSED) }
            add("without sources", AcquisitionState.DOWNLOADING) { copy(isSuperseded = true, sizeBytes = 100, leftBytes = 60) }
            add("importing", AcquisitionState.IMPORTING)
            add("seeding", AcquisitionState.SEEDING)
            add("waiting for a person", AcquisitionState.NEEDS_ATTENTION)

            val (downloads, imports) = createSource().tasks.first()
            downloads.kind shouldBe ActivityKind.DOWNLOAD
            downloads.state shouldBe ActivityState.RUNNING
            downloads.total shouldBe 4
            downloads.current shouldContainExactlyInAnyOrder
                listOf("movie of first", "movie of second", "movie of unknown size", "movie of checked again")
            downloads.shownProgress shouldBe 0.25f
            downloads.startedAt shouldBe oldest.createdAt
            imports.kind shouldBe ActivityKind.IMPORT
            imports.total shouldBe 1
            imports.shownProgress.shouldBeNull()
        }

        test("an import tells how far its copies are") {
            val copying = add("copying", AcquisitionState.IMPORTING)
            add("linked", AcquisitionState.IMPORTING)
            copies.createMeter(copying.id, totalBytes = 100, doneBytes = 0, fileBytes = 100).run {
                start(CopyStep.COPYING)
                add(50)
            }
            createSource()
                .tasks
                .first()
                .single()
                .shownProgress shouldBe 0.25f
        }

        test("a copy that runs again doesn't wait") {
            val row = add("first", AcquisitionState.IMPORTING) { copy(waitingReason = AcquisitionWaitingReason.NOT_ENOUGH_SPACE) }
            val source = createSource()
            source.tasks
                .first()
                .single()
                .state shouldBe ActivityState.WAITING
            copies.createMeter(row.id, totalBytes = 100, doneBytes = 0, fileBytes = 100).start(CopyStep.COPYING)
            createSource().tasks.first().single().run {
                state shouldBe ActivityState.RUNNING
                waiting.shouldBeNull()
            }
        }

        test("work waits only when nothing goes on") {
            add("first", AcquisitionState.SENDING) { copy(waitingReason = AcquisitionWaitingReason.CLIENT_UNREACHABLE) }
            createSource().tasks.first().single().run {
                state shouldBe ActivityState.WAITING
                waiting shouldBe ActivityWaitingReason.DOWNLOAD_CLIENT
                current.shouldBeEmpty()
                shownProgress.shouldBeNull()
            }
            add("second", AcquisitionState.DOWNLOADING)
            createSource().tasks.first().single().run {
                state shouldBe ActivityState.RUNNING
                waiting.shouldBeNull()
            }
        }

        test("a new download is noticed while nothing goes on") {
            val source = createSource()
            source.tasks.first().shouldBeEmpty()
            add("first", AcquisitionState.SENDING)
            source.tasks
                .first { it.isNotEmpty() }
                .single()
                .total shouldBe 1
        }

        test("a download is found when it couldn't be read at first") {
            add("first", AcquisitionState.DOWNLOADING)
            val entries = dao.findEntries(ContentAccess.All)
            val broken = mockk<AcquisitionDao> {
                coEvery { findEntries(any(), any()) } throws IOException("Locked") andThen entries
            }
            val source = createSource(broken)
            withTimeout(20.seconds) { source.tasks.first { it.isNotEmpty() } }.single().total shouldBe 1
        }

        test("downloads and imports that end without success have stopped") {
            suspend fun hasStopped(
                id: String,
                state: AcquisitionState,
                end: suspend (AcquisitionRow) -> Unit,
            ): Boolean {
                val task = if (state == AcquisitionState.IMPORTING) "imports" else "downloads"
                val row = add(id, state)
                val source = createSource()
                withTimeout(20.seconds) {
                    source.tasks.first { tasks ->
                        val isPresent = tasks.any { it.id == task }
                        if (isPresent) end(row)
                        !isPresent
                    }
                }
                return source.hasStopped(task)
            }

            suspend fun hasStoppedAfter(
                from: AcquisitionState,
                to: AcquisitionState,
            ) = hasStopped("$from to $to", from) { states.move(it.id, from, to) }

            hasStoppedAfter(AcquisitionState.DOWNLOADING, AcquisitionState.CANCELLED) shouldBe true
            hasStoppedAfter(AcquisitionState.DOWNLOADING, AcquisitionState.FAILED) shouldBe true
            hasStoppedAfter(AcquisitionState.DOWNLOADING, AcquisitionState.NEEDS_ATTENTION) shouldBe true
            hasStopped("paused", AcquisitionState.DOWNLOADING) {
                states.setWaiting(it, AcquisitionWaitingReason.CLIENT_PAUSED)
            } shouldBe true
            hasStoppedAfter(AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION) shouldBe true
            hasStoppedAfter(AcquisitionState.IMPORTING, AcquisitionState.SEEDING) shouldBe false
            hasStoppedAfter(AcquisitionState.DOWNLOADING, AcquisitionState.IMPORTING) shouldBe false
        }

        test("what ends is counted in the history, failures on their own") {
            createSource()
            listOf("first", "second", "broken", "unclear").forEach { add(it, AcquisitionState.DOWNLOADING) }

            suspend fun move(
                id: String,
                from: AcquisitionState,
                to: AcquisitionState,
            ) = states.move(AcquisitionId(id), from, to)
            listOf("first", "second").forEach {
                move(it, AcquisitionState.DOWNLOADING, AcquisitionState.IMPORTING)
                move(it, AcquisitionState.IMPORTING, AcquisitionState.SEEDING)
                // Seeding was no work.
                move(it, AcquisitionState.SEEDING, AcquisitionState.FINISHED)
            }
            move("broken", AcquisitionState.DOWNLOADING, AcquisitionState.FAILED)
            // It hasn't ended yet.
            move("unclear", AcquisitionState.DOWNLOADING, AcquisitionState.NEEDS_ATTENTION)

            eventually(5.seconds) {
                history.find().entries.map { listOf(it.kind, it.result, it.done, it.failed) } shouldContainExactlyInAnyOrder listOf(
                    listOf(ActivityKind.DOWNLOAD, ActivityResult.DONE, 2, 0),
                    listOf(ActivityKind.IMPORT, ActivityResult.DONE, 2, 0),
                    listOf(ActivityKind.DOWNLOAD, ActivityResult.FAILED, 0, 1),
                )
            }
        }
    })
