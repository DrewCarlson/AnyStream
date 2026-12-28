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
package anystream.library.jobs

import anystream.commands.CommandAcceptance
import anystream.commands.LibraryCommand
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.CommandCoordinator
import anystream.library.NoOpPolicyResolver
import anystream.models.MediaKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectory
import kotlin.time.Duration

/**
 * Tests covering [JobTrigger] persistence and inheritance:
 *   - HTTP-flavoured submits via [CommandCoordinator] default to whatever
 *     trigger the caller passes (LibraryCoordinator defaults that to MANUAL).
 *   - The watcher / scheduler explicitly passes AUTO.
 *   - Persisted on the row and survives a fresh DAO read.
 *
 * Cross-fan-out inheritance is exercised by the worker tests; here we
 * focus on the coordinator boundary so a regression on the persisted
 * column or the submit-time defaulting is caught directly.
 */
class JobTriggerTest :
    FunSpec({
        val testTimeout = Duration.parse("10s")

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val fs by bindFileSystem()

        fun coordinator() =
            CommandCoordinator(
                jobDao = SqliteJobDao(db),
                policyResolver = NoOpPolicyResolver(),
                scopeResolver = DaoJobScopeResolver(libraryDao, mediaLinkDao, metadataDao, WantedTitleDao(db)),
            )

        suspend fun seedFreshLibraryRoot(): Pair<anystream.models.LibraryId, String> {
            libraryDao.insertDefaultLibraries().shouldBeTrue()
            val library = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val rootPath = fs.getPath("/movies").createDirectory().absolutePathString()
            return library.id to rootPath
        }

        test("MANUAL trigger persists on the inserted job row")
            .config(timeout = testTimeout) {
                val (libraryId, rootPath) = seedFreshLibraryRoot()

                val acceptance = coordinator().submit(
                    LibraryCommand.AddLibraryRoot(libraryId, rootPath),
                    trigger = JobTrigger.MANUAL,
                )

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                val row = SqliteJobDao(db).get(acceptance.jobId).shouldNotBeNull()
                row.trigger shouldBe JobTrigger.MANUAL
            }

        test("AUTO trigger persists on the inserted job row")
            .config(timeout = testTimeout) {
                val (libraryId, rootPath) = seedFreshLibraryRoot()

                val acceptance = coordinator().submit(
                    LibraryCommand.AddLibraryRoot(libraryId, rootPath),
                    trigger = JobTrigger.AUTO,
                )

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                val row = SqliteJobDao(db).get(acceptance.jobId).shouldNotBeNull()
                row.trigger shouldBe JobTrigger.AUTO
            }

        test("CommandCoordinator.submit defaults to AUTO when no trigger passed")
            .config(timeout = testTimeout) {
                val (libraryId, rootPath) = seedFreshLibraryRoot()

                // Internal callers (workers, scheduler, watcher) typically
                // route through CommandCoordinator directly; the default here
                // is AUTO so unmarked submits don't masquerade as user actions.
                val acceptance = coordinator().submit(
                    LibraryCommand.AddLibraryRoot(libraryId, rootPath),
                )

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                val row = SqliteJobDao(db).get(acceptance.jobId).shouldNotBeNull()
                row.trigger shouldBe JobTrigger.AUTO
            }

        test("LibraryCoordinator surface defaults its submits to MANUAL")
            .config(timeout = testTimeout) {
                val (libraryId, rootPath) = seedFreshLibraryRoot()

                val library = anystream.library.LibraryCoordinator(coordinator(), io.mockk.mockk())
                val acceptance = library.addLibraryRoot(libraryId, rootPath)

                acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
                val row = SqliteJobDao(db).get(acceptance.jobId).shouldNotBeNull()
                row.trigger shouldBe JobTrigger.MANUAL
            }
    })
