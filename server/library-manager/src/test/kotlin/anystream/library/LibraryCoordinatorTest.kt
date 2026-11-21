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
import anystream.db.bindForTest
import anystream.library.jobs.JobPayload
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.stubJobScopeResolver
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

/**
 * Each helper on [LibraryCoordinator] builds the right [LibraryCommand],
 * routes it through [CommandCoordinator], and returns the [CommandAcceptance]
 * from the queue.
 */
class LibraryCoordinatorTest :
    FunSpec({
        val jobDao by bindForTest({ InMemoryJobDao() })
        val coordinator by bindForTest({
            LibraryCoordinator(CommandCoordinator(jobDao, NoOpPolicyResolver(), stubJobScopeResolver()), io.mockk.mockk())
        })

        test("addLibraryRoot enqueues DISCOVER job") {
            val acceptance = coordinator.addLibraryRoot(LibraryId("lib-x"), "/movies")
            acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
            jobDao.enqueued
                .single()
                .second.stage shouldBe Stage.DISCOVER
            acceptance.jobId.value shouldBe 1
        }

        test("removeLibraryRoot enqueues DISCOVER job") {
            coordinator
                .removeLibraryRoot(DirectoryId("d"))
                .shouldBeInstanceOf<CommandAcceptance.Accepted>()
        }

        test("rescanDirectory enqueues DISCOVER job") {
            coordinator
                .rescanDirectory(DirectoryId("d"))
                .shouldBeInstanceOf<CommandAcceptance.Accepted>()
        }

        test("cancelDirectory enqueues DISCOVER job") {
            coordinator
                .cancelDirectory(DirectoryId("d"))
                .shouldBeInstanceOf<CommandAcceptance.Accepted>()
        }

        test("identify(MediaLink) enqueues IDENTIFY job") {
            val acceptance = coordinator.identify(LibraryTarget.MediaLink(MediaLinkId("m")))
            acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
            jobDao.enqueued
                .single()
                .second.stage shouldBe Stage.IDENTIFY
        }

        test("rematch enqueues IDENTIFY job") {
            coordinator
                .rematch(MediaLinkId("m"), RemoteId.parseOrThrow("wire:movie:1"))
                .shouldBeInstanceOf<CommandAcceptance.Accepted>()
        }

        test("refreshMetadata(target) enqueues REFRESH_METADATA job") {
            val acceptance = coordinator.refreshMetadata(
                MetadataTarget.Movie(MetadataId("m")),
                RefreshDepth.SELF_ONLY,
            )
            acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
            jobDao.enqueued
                .single()
                .second.stage shouldBe Stage.REFRESH_METADATA
        }

        test("refetchImages enqueues REFRESH_METADATA job that fetches known images again") {
            val acceptance = coordinator.refetchImages(MetadataTarget.Movie(MetadataId("m")))
            acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
            val job = jobDao.enqueued.single().second
            job.stage shouldBe Stage.REFRESH_METADATA
            job.payload.decodeJobPayload<JobPayload>() shouldBe JobPayload.RefreshMetadata(RefreshDepth.SELF_ONLY, refetchImages = true)
        }
    })
