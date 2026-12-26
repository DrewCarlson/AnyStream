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

import anystream.db.*
import anystream.db.pojos.toMediaLink
import anystream.db.tables.references.MEDIA_LINK
import anystream.models.*
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile

class MatchingUpdateTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val fs by bindFileSystem()

        test("files with problems are looked at once more after the rules have changed") {
            val libraries = LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first { it.mediaKind == MediaKind.MOVIE }
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            fs.getPath("/movies").createDirectories()
            val links = MediaLinkDao(db)
            val dao = SqliteJobDao(db)
            val movie = TestLibrary(db).addMovie("Movie")

            suspend fun file(
                name: String,
                problem: ProblemCode?,
                isLinked: Boolean = false,
            ): MediaLinkId {
                val link = fs.getPath("/movies/$name.mkv").createFile().toMediaLink(MediaKind.MOVIE, Descriptor.VIDEO, directory.id)
                links.insertLink(link)
                if (isLinked) links.updateMetadataIds(MediaLinkMetadataUpdate(link.id, movie, movie))
                val row = testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    targetPath = "/${link.id.value}",
                    nextAttemptAt = 0,
                )
                val job = dao.enqueue(row)
                dao.claim(Stage.IDENTIFY, "test", 0).shouldNotBeNull()
                dao.complete(job, 1, JobResult(problem = problem?.let { JobProblem(it, "", target = "match") }))
                return link.id
            }
            val uncertain = file("uncertain", ProblemCode.UNCERTAIN_MATCH, isLinked = true)
            val chosen = file("chosen", ProblemCode.UNCERTAIN_MATCH, isLinked = true)
            db
                .update(MEDIA_LINK)
                .set(MEDIA_LINK.CHOSEN_AT, 1L)
                .where(MEDIA_LINK.ID.eq(chosen))
                .execute()
            val unknown = file("unknown", ProblemCode.NO_MATCH)
            file("fine", problem = null)
            file("waiting", ProblemCode.PROVIDER_UNAVAILABLE)

            suspend fun claimAll(): List<JobRow> = buildList { while (true) add(dao.claim(Stage.IDENTIFY, "test", 10)?.row ?: break) }

            MatchingUpdate(db, dao, version = 1).recheckOnce(now = 10)
            val rows = claimAll()
            rows.associate { it.targetId to it.payload } shouldBe
                mapOf(uncertain.value to JobPayload.Recheck.encode(), unknown.value to null)
            rows.map { it.priority }.toSet() shouldBe setOf(LOOKUP_JOB_PRIORITY)
            rows.forEach { dao.complete(it.id, 11) }

            MatchingUpdate(db, dao, version = 1).recheckOnce(now = 12)
            claimAll() shouldBe emptyList()
        }
    })
