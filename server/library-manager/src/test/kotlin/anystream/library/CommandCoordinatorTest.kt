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
import anystream.commands.LibraryCommand
import anystream.commands.RejectionReason
import anystream.db.bindTestDatabase
import anystream.library.jobs.JobPayload
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.TargetKind
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LibraryTarget
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

class CommandCoordinatorTest :
    FunSpec({
        val db by bindTestDatabase()

        val libId = LibraryId("lib-1")
        val dirId = DirectoryId("dir-1")
        val linkId = MediaLinkId("link-1")
        val movieMetadataId = MetadataId("mov-1")
        val movieRemoteId = RemoteId.parseOrThrow("wire:movie:42")

        val cases: List<Triple<String, LibraryCommand, Pair<Stage, TargetKind>>> = listOf(
            Triple(
                "AddLibraryRoot maps to DISCOVER on LIBRARY",
                LibraryCommand.AddLibraryRoot(libId, "/movies"),
                Stage.DISCOVER to TargetKind.LIBRARY,
            ),
            Triple(
                "RemoveLibraryRoot maps to DISCOVER on DIRECTORY",
                LibraryCommand.RemoveLibraryRoot(dirId),
                Stage.DISCOVER to TargetKind.DIRECTORY,
            ),
            Triple(
                "RescanDirectory maps to DISCOVER on DIRECTORY",
                LibraryCommand.RescanDirectory(dirId),
                Stage.DISCOVER to TargetKind.DIRECTORY,
            ),
            Triple(
                "CancelDirectory maps to DISCOVER on DIRECTORY",
                LibraryCommand.CancelDirectory(dirId),
                Stage.DISCOVER to TargetKind.DIRECTORY,
            ),
            Triple(
                "IdentifyTarget(MediaLink) maps to IDENTIFY on MEDIA_LINK",
                LibraryCommand.IdentifyTarget(LibraryTarget.MediaLink(linkId)),
                Stage.IDENTIFY to TargetKind.MEDIA_LINK,
            ),
            Triple(
                "IdentifyTarget(Directory) maps to IDENTIFY on DIRECTORY",
                LibraryCommand.IdentifyTarget(LibraryTarget.Directory(dirId)),
                Stage.IDENTIFY to TargetKind.DIRECTORY,
            ),
            Triple(
                "RematchMediaLink maps to IDENTIFY on MEDIA_LINK",
                LibraryCommand.RematchMediaLink(linkId, movieRemoteId),
                Stage.IDENTIFY to TargetKind.MEDIA_LINK,
            ),
            Triple(
                "RefreshMetadata(Movie) maps to REFRESH_METADATA on METADATA",
                LibraryCommand.RefreshMetadata(MetadataTarget.Movie(movieMetadataId), RefreshDepth.SELF_ONLY),
                Stage.REFRESH_METADATA to TargetKind.METADATA,
            ),
            Triple(
                "RefetchImages(Movie) maps to REFRESH_METADATA on METADATA",
                LibraryCommand.RefetchImages(MetadataTarget.Movie(movieMetadataId)),
                Stage.REFRESH_METADATA to TargetKind.METADATA,
            ),
        )

        cases.forEach { (label, command, expected) ->
            test(label) {
                val (expectedStage, expectedKind) = expected
                val dao = InMemoryJobDao()
                val coordinator = CommandCoordinator(dao, NoOpPolicyResolver(), stubJobScopeResolver())

                val acceptance = coordinator.submit(command)

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                dao.enqueued.size shouldBe 1
                val (jobId, row) = dao.enqueued.single()
                acceptance.jobId shouldBe jobId
                row.stage shouldBe expectedStage
                row.targetKind shouldBe expectedKind
            }
        }

        test("rejects with TargetNotFound when DAO returns no path") {
            val dao = InMemoryJobDao().apply { resolveTargetPath = { null } }
            val coordinator = CommandCoordinator(dao, NoOpPolicyResolver(), stubJobScopeResolver())

            val acceptance = coordinator.submit(LibraryCommand.RescanDirectory(dirId))

            acceptance.shouldBeInstanceOf<CommandAcceptance.Rejected>()
            acceptance.reason shouldBe RejectionReason.TargetNotFound
            dao.enqueued.size shouldBe 0
        }

        test("a refresh that needs the latest state only joins another one that loads it") {
            val dao = SqliteJobDao(db)
            val coordinator = CommandCoordinator(dao, PolicyResolver(dao, SqliteCommandPolicyDao(db)), stubJobScopeResolver())
            val command = LibraryCommand.RefreshMetadata(MetadataTarget.Show(MetadataId("show-1")), RefreshDepth.SELF_AND_DESCENDANTS)
            val scheduled = coordinator.submit(command).shouldBeInstanceOf<CommandAcceptance.Accepted>()
            coordinator.submit(command).shouldBeInstanceOf<CommandAcceptance.Coalesced>().jobId shouldBe scheduled.jobId

            val current = coordinator.submit(command, isCurrent = true).shouldBeInstanceOf<CommandAcceptance.Accepted>()
            dao
                .get(current.jobId)
                ?.payload
                .decodeJobPayload<JobPayload.RefreshMetadata>()
                ?.isCurrent shouldBe true
            coordinator
                .submit(command, isCurrent = true)
                .shouldBeInstanceOf<CommandAcceptance.Coalesced>()
                .jobId shouldBe current.jobId
        }
    })
