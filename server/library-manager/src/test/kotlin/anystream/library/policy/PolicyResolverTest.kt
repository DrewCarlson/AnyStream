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
package anystream.library.policy

import anystream.commands.LibraryCommand
import anystream.commands.RejectionReason
import anystream.db.bindTestDatabase
import anystream.library.jobs.CommandTarget
import anystream.library.jobs.JobState
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.TargetKind
import anystream.library.jobs.testNewJobRow
import anystream.models.DirectoryId
import anystream.models.LibraryTarget
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.time.Duration

/**
 * Drives the conflict resolver against a real, V2-migrated SQLite database.
 * Each test seeds live job rows directly via [SqliteJobDao.enqueue] and then
 * asserts the [PolicyOutcome] produced by [PolicyResolver.resolve] for a
 * synthesised incoming command. The `command_policy` table is populated by
 * the V2 migration seed.
 */
class PolicyResolverTest :
    FunSpec({

        val testTimeout = Duration.parse("10s")

        val db: DSLContext by bindTestDatabase()
        lateinit var jobDao: SqliteJobDao
        lateinit var policyDao: SqliteCommandPolicyDao
        lateinit var resolver: PolicyResolver

        beforeTest {
            jobDao = SqliteJobDao(db)
            policyDao = SqliteCommandPolicyDao(db)
            resolver = PolicyResolver(jobDao, policyDao)
        }

        suspend fun seed(
            stage: Stage,
            path: String,
            targetId: String = path.substringAfterLast('/'),
            kind: TargetKind = TargetKind.DIRECTORY,
            // Caller can transition the row to RUNNING via dao.claim if desired.
        ): Long {
            val id = jobDao.enqueue(
                testNewJobRow(
                    stage = stage,
                    targetKind = kind,
                    targetId = targetId,
                    targetPath = path,
                    nextAttemptAt = 0L,
                ),
            )
            return id.value
        }

        suspend fun runIt(
            stage: Stage = Stage.DISCOVER,
            claimedBy: String = "w",
        ) {
            jobDao.claim(stage, claimedBy, now = 1_000L)
        }

        test("RescanDirectory(D) coalesces with running DISCOVER on D")
            .config(timeout = testTimeout) {
                seed(Stage.DISCOVER, "/lib_a/dir_b")
                runIt() // promote to RUNNING

                val outcome = resolver.resolve(
                    command = LibraryCommand.RescanDirectory(DirectoryId("dir_b")),
                    target = CommandTarget.Directory(DirectoryId("dir_b")),
                    targetPath = "/lib_a/dir_b",
                    plannedStage = Stage.DISCOVER,
                )

                outcome.shouldBeInstanceOf<PolicyOutcome.Coalesce>()
            }

        test("RescanDirectory(D) coalesces with PENDING DISCOVER on D")
            .config(timeout = testTimeout) {
                seed(Stage.DISCOVER, "/lib_a/dir_b")

                val outcome = resolver.resolve(
                    LibraryCommand.RescanDirectory(DirectoryId("dir_b")),
                    CommandTarget.Directory(DirectoryId("dir_b")),
                    "/lib_a/dir_b",
                    Stage.DISCOVER,
                )

                outcome.shouldBeInstanceOf<PolicyOutcome.Coalesce>()
            }

        test("RescanDirectory(D) rejects when DISCOVER on parent is running")
            .config(timeout = testTimeout) {
                // Parent at /lib_a/dir_b, child new command at /lib_a/dir_b/dir_c
                seed(Stage.DISCOVER, "/lib_a/dir_b")
                runIt()

                val outcome = resolver.resolve(
                    LibraryCommand.RescanDirectory(DirectoryId("dir_c")),
                    CommandTarget.Directory(DirectoryId("dir_c")),
                    "/lib_a/dir_b/dir_c",
                    Stage.DISCOVER,
                )

                // REJECT (priority 100) wins over HOLD (priority 90) for same-row.
                outcome.shouldBeInstanceOf<PolicyOutcome.Reject>()
                val reason = outcome.reason
                reason.shouldBeInstanceOf<RejectionReason.ConflictsWithRunningJob>()
            }

        test("RefreshMetadata on same metadata target coalesces into existing")
            .config(timeout = testTimeout) {
                seed(
                    stage = Stage.REFRESH_METADATA,
                    path = "/metadata/show-1",
                    targetId = "show-1",
                    kind = TargetKind.METADATA,
                )

                val outcome = resolver.resolve(
                    LibraryCommand.RefreshMetadata(
                        MetadataTarget.Show(MetadataId("show-1")),
                        RefreshDepth.SELF_AND_DESCENDANTS,
                    ),
                    CommandTarget.Metadata(MetadataId("show-1")),
                    "/metadata/show-1",
                    Stage.REFRESH_METADATA,
                )

                outcome.shouldBeInstanceOf<PolicyOutcome.Coalesce>()
            }

        test("RematchMediaLink replaces running IDENTIFY on same media link")
            .config(timeout = testTimeout) {
                seed(
                    stage = Stage.IDENTIFY,
                    path = "/lib_a/dir_b/ml_1",
                    targetId = "ml_1",
                    kind = TargetKind.MEDIA_LINK,
                )
                runIt(stage = Stage.IDENTIFY)

                val outcome = resolver.resolve(
                    LibraryCommand.RematchMediaLink(
                        MediaLinkId("ml_1"),
                        RemoteId.parseOrThrow("wire:movie:42"),
                    ),
                    CommandTarget.MediaLink(MediaLinkId("ml_1")),
                    "/lib_a/dir_b/ml_1",
                    Stage.IDENTIFY,
                )

                outcome.shouldBeInstanceOf<PolicyOutcome.Replace>()
            }

        test("RemoveLibraryRoot cancels descendant workers and runs")
            .config(timeout = testTimeout) {
                // Several descendants under /lib_a in different stages.
                val d1 = seed(Stage.IDENTIFY, "/lib_a/dir_b/ml_1", "ml_1", TargetKind.MEDIA_LINK)
                val d2 = seed(Stage.ANALYZE, "/lib_a/dir_b/ml_2", "ml_2", TargetKind.MEDIA_LINK)
                val d3 = seed(Stage.ENRICH, "/lib_a/dir_c/ml_3", "ml_3", TargetKind.MEDIA_LINK)

                val outcome = resolver.resolve(
                    LibraryCommand.RemoveLibraryRoot(DirectoryId("lib_a")),
                    CommandTarget.Directory(DirectoryId("lib_a")),
                    "/lib_a",
                    Stage.DISCOVER,
                )

                outcome.shouldBeInstanceOf<PolicyOutcome.CancelDescendantsThenRun>()
                val ids = outcome.descendantJobIds.map { it.value }
                ids shouldContain d1
                ids shouldContain d2
                ids shouldContain d3
            }

        test("IdentifyTarget(MediaLink) coalesces with running IDENTIFY on parent Directory")
            .config(timeout = testTimeout) {
                seed(
                    stage = Stage.IDENTIFY,
                    path = "/lib_a/dir_b",
                    targetId = "dir_b",
                    kind = TargetKind.DIRECTORY,
                )
                runIt(stage = Stage.IDENTIFY)

                val outcome = resolver.resolve(
                    LibraryCommand.IdentifyTarget(LibraryTarget.MediaLink(MediaLinkId("ml_1"))),
                    CommandTarget.MediaLink(MediaLinkId("ml_1")),
                    "/lib_a/dir_b/ml_1",
                    Stage.IDENTIFY,
                )

                outcome.shouldBeInstanceOf<PolicyOutcome.Coalesce>()
            }

        test("RescanDirectory under DISCOVER on grand-ancestor holds, since REJECT only matches direct ancestor stage match too")
            .config(timeout = testTimeout) {
                // Two-deep descent: new command at /lib_a/dir_b/dir_c, ancestor running
                // is at /lib_a (not direct parent /lib_a/dir_b). Both REJECT@100 and
                // HOLD@90 fire on ANCESTOR_TARGET; REJECT (higher priority) wins.
                seed(Stage.DISCOVER, "/lib_a", "lib_a", TargetKind.DIRECTORY)
                runIt()

                val outcome = resolver.resolve(
                    LibraryCommand.RescanDirectory(DirectoryId("dir_c")),
                    CommandTarget.Directory(DirectoryId("dir_c")),
                    "/lib_a/dir_b/dir_c",
                    Stage.DISCOVER,
                )

                outcome.shouldBeInstanceOf<PolicyOutcome.Reject>()
            }

        test("Refresh under running DISCOVER ancestor holds with parentJobId")
            .config(timeout = testTimeout) {
                // RefreshMetadata only has HOLD on DISCOVER ancestor (no REJECT row).
                val parent = seed(Stage.DISCOVER, "/lib_a/dir_b", "dir_b", TargetKind.DIRECTORY)
                runIt()

                // Refresh targets metadata (not directory), but per the policy
                // table, RefreshMetadata × DISCOVER × ANCESTOR_TARGET → HOLD. We
                // synthesise a metadata-target path that descends from the
                // running discover for the test by calling resolver directly.
                val outcome = resolver.resolve(
                    LibraryCommand.RefreshMetadata(
                        MetadataTarget.Movie(MetadataId("mov-1")),
                        RefreshDepth.SELF_ONLY,
                    ),
                    CommandTarget.Directory(DirectoryId("ml_1")),
                    "/lib_a/dir_b/ml_1",
                    Stage.REFRESH_METADATA,
                )

                outcome.shouldBeInstanceOf<PolicyOutcome.Hold>()
                outcome.parentJobId.value shouldBe parent
            }

        test("ProceedAsNew when no overlap")
            .config(timeout = testTimeout) {
                seed(Stage.DISCOVER, "/lib_a/dir_b", "dir_b", TargetKind.DIRECTORY)

                val outcome = resolver.resolve(
                    LibraryCommand.RescanDirectory(DirectoryId("dir_z")),
                    CommandTarget.Directory(DirectoryId("dir_z")),
                    "/lib_z/dir_z",
                    Stage.DISCOVER,
                )

                outcome shouldBe PolicyOutcome.ProceedAsNew
            }

        test("Completed jobs are ignored: only PENDING/RUNNING count")
            .config(timeout = testTimeout) {
                val id = seed(Stage.DISCOVER, "/lib_a/dir_b")
                runIt()
                jobDao.complete(anystream.commands.JobId(id), 2_000L)

                val outcome = resolver.resolve(
                    LibraryCommand.RescanDirectory(DirectoryId("dir_b")),
                    CommandTarget.Directory(DirectoryId("dir_b")),
                    "/lib_a/dir_b",
                    Stage.DISCOVER,
                )

                outcome shouldBe PolicyOutcome.ProceedAsNew
            }
    })
