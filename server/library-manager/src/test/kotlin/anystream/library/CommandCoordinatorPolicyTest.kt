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
package anystream.library

import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.LibraryCommand
import anystream.commands.RejectionReason
import anystream.library.jobs.CommandTarget
import anystream.library.jobs.JobDao
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.policy.PolicyOutcome
import anystream.library.policy.PolicyResolver
import anystream.models.DirectoryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration

/**
 * Verifies that [CommandCoordinator] translates each [PolicyOutcome] into
 * the right [CommandAcceptance] shape and persists rows / cancellations
 * correctly. Uses [InMemoryJobDao] for assertions on enqueued / cancelled
 * state and a stub resolver for outcome control.
 */
class CommandCoordinatorPolicyTest :
    FunSpec({

        val testTimeout = Duration.parse("10s")

        class StubResolver(
            private val outcome: PolicyOutcome,
        ) : PolicyResolver(
                jobDao = InMemoryJobDao(),
                policyDao = object : anystream.library.policy.CommandPolicyDao {
                    override suspend fun findRules(
                        incomingCommand: String,
                        runningStage: Stage,
                        runningRelation: anystream.library.policy.Relation,
                    ) = emptyList<anystream.library.policy.PolicyRow>()
                },
            ) {
            override suspend fun resolve(
                command: LibraryCommand,
                target: CommandTarget,
                targetPath: String,
                plannedStage: Stage,
            ): PolicyOutcome = outcome
        }

        /** Tracks calls to cancel / markShouldCancel for assertions. */
        class TrackingDao(
            private val inner: InMemoryJobDao = InMemoryJobDao(),
        ) : JobDao by inner {
            val cancelled: MutableList<JobId> = mutableListOf()
            val markedCancel: MutableList<JobId> = mutableListOf()
            val enqueued get() = inner.enqueued

            override suspend fun cancel(
                jobId: JobId,
                now: Long,
            ) {
                cancelled += jobId
            }

            override suspend fun markShouldCancel(
                jobId: JobId,
                now: Long,
            ) {
                markedCancel += jobId
            }
        }

        val refreshCommand = LibraryCommand.RefreshMetadata(
            MetadataTarget.Movie(MetadataId("m-1")),
            RefreshDepth.SELF_ONLY,
        )
        val rescanCommand = LibraryCommand.RescanDirectory(DirectoryId("dir-1"))
        val rematchCommand = LibraryCommand.RematchMediaLink(
            MediaLinkId("ml-1"),
            anystream.models.RemoteId.parseOrThrow("wire:movie:1"),
        )

        test("ProceedAsNew → Accepted, row enqueued")
            .config(timeout = testTimeout) {
                val dao = TrackingDao()
                val coord = CommandCoordinator(dao, StubResolver(PolicyOutcome.ProceedAsNew), stubJobScopeResolver())

                val acceptance = coord.submit(rescanCommand)

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                dao.enqueued.size shouldBe 1
                dao.cancelled.shouldBeEmpty()
            }

        test("Coalesce → Coalesced, no enqueue")
            .config(timeout = testTimeout) {
                val dao = TrackingDao()
                val existing = JobId(99)
                val coord = CommandCoordinator(dao, StubResolver(PolicyOutcome.Coalesce(existing)), stubJobScopeResolver())

                val acceptance = coord.submit(rescanCommand)

                acceptance.shouldBeInstanceOf<CommandAcceptance.Coalesced>()
                acceptance.jobId shouldBe existing
                dao.enqueued.size shouldBe 0
            }

        test("Replace → Replaced, supersededJobId present, existing cancelled")
            .config(timeout = testTimeout) {
                val dao = TrackingDao()
                val existing = JobId(7)
                val coord = CommandCoordinator(dao, StubResolver(PolicyOutcome.Replace(existing)), stubJobScopeResolver())

                val acceptance = coord.submit(rematchCommand)

                acceptance.shouldBeInstanceOf<CommandAcceptance.Replaced>()
                acceptance.supersededJobId shouldBe existing
                dao.cancelled shouldBe listOf(existing)
                dao.markedCancel shouldBe listOf(existing)
                dao.enqueued.size shouldBe 1
            }

        test("Reject → Rejected with reason")
            .config(timeout = testTimeout) {
                val dao = TrackingDao()
                val running = JobId(5)
                val coord = CommandCoordinator(
                    dao,
                    StubResolver(PolicyOutcome.Reject(RejectionReason.ConflictsWithRunningJob(running))),
                    stubJobScopeResolver(),
                )

                val acceptance = coord.submit(rescanCommand)

                acceptance.shouldBeInstanceOf<CommandAcceptance.Rejected>()
                val reason = acceptance.reason
                reason.shouldBeInstanceOf<RejectionReason.ConflictsWithRunningJob>()
                reason.runningJobId shouldBe running
                dao.enqueued.size shouldBe 0
            }

        test("Hold → Accepted with parentJobId set on the new row")
            .config(timeout = testTimeout) {
                val dao = TrackingDao()
                val parent = JobId(11)
                val coord = CommandCoordinator(dao, StubResolver(PolicyOutcome.Hold(parent)), stubJobScopeResolver())

                val acceptance = coord.submit(refreshCommand)

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                dao.enqueued.size shouldBe 1
                dao.enqueued
                    .single()
                    .second.parentJobId shouldBe parent
            }

        test("CancelDescendantsThenRun → Accepted, descendants all cancelled")
            .config(timeout = testTimeout) {
                val dao = TrackingDao()
                val descendants = listOf(JobId(1), JobId(2), JobId(3))
                val coord = CommandCoordinator(
                    dao,
                    StubResolver(PolicyOutcome.CancelDescendantsThenRun(descendants)),
                    stubJobScopeResolver(),
                )

                val acceptance = coord.submit(LibraryCommand.RemoveLibraryRoot(DirectoryId("d")))

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                dao.cancelled shouldBe descendants
                dao.markedCancel shouldBe descendants
                dao.enqueued.size shouldBe 1
            }
    })
