/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.db

import anystream.db.tables.references.PROBLEM_REPORT
import anystream.db.tables.references.USER
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.ProblemType
import anystream.models.UserId
import anystream.models.api.ProblemReportBody
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlin.time.Duration.Companion.minutes

class ProblemReportDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val reports by bindForTest({ ProblemReportDao(db) })

        suspend fun report(
            user: UserId,
            title: MetadataId? = null,
            file: MediaLinkId? = null,
            type: ProblemType? = ProblemType.SOUND,
            text: String = "",
            access: ContentAccess = ContentAccess.All,
            playback: ReportedPlayback = ReportedPlayback(),
        ) = reports.create(user, ProblemReportBody(type, text, title, file), playback, access)

        test("a report of a file names its title and how it was played") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(2 to 2), hasFile = { _, _ -> false })
            val file = library.addFile(listOf(MetadataId("show-s2e1"), MetadataId("show-s2e2")), show)
            val playback = ReportedPlayback(
                position = 5.minutes,
                method = PlaybackMethod.HLS_FULL,
                reasons = setOf(PlaybackReason.VIDEO_CODEC, PlaybackReason.QUALITY),
                device = "TV",
                client = "Android",
            )
            report(user, file = file, text = "Quiet", playback = playback) shouldBe ProblemReportResult.CREATED

            val report = reports.findAll(limit = 10).reports.single()
            report.run { listOf(title, showTitle, season, episode, text, type, isClosed) } shouldBe
                listOf("show-s2e1", "show", 2, 1, "Quiet", ProblemType.SOUND, false)
            report.metadataId shouldBe MetadataId("show-s2e1")
            val details = report.details.shouldNotBeNull()
            details.user.id shouldBe user
            details.filePath shouldBe "/media/$file"
            details.run { listOf(position, method, reasons, device, client) } shouldBe
                playback.run { listOf(position, method, reasons, device, client) }
            // Others don't learn where the files are.
            reports
                .find(user, ContentAccess.All, limit = 10)
                .reports
                .single()
                .details
                .shouldBeNull()
        }

        test("a report of a title names the season but no episode") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(3 to 1))
            listOf("show", "show-s3").forEach { report(user, title = MetadataId(it), type = null) }
            reports.findAll(limit = 10).reports.map { listOf(it.title, it.showTitle, it.season, it.episode, it.type) } shouldBe listOf(
                listOf("show-s3", "show", 3, null, ProblemType.OTHER),
                listOf("show", null, null, null, ProblemType.OTHER),
            )
        }

        test("only what the user can see is reported and shown") {
            val user = library.addUser("user")
            val adults = library.addMovie("adults", minAge = 18)
            val movie = library.addMovie("movie", minAge = 6)
            val file = MediaLinkDao(db).findByMetadataId(adults, ContentAccess.All).single().id
            val access = ContentAccess(maxAge = 12)
            report(user, title = adults, access = access) shouldBe ProblemReportResult.UNKNOWN_TITLE
            report(user, file = file, access = access) shouldBe ProblemReportResult.UNKNOWN_TITLE
            report(user, title = movie, file = file, access = access) shouldBe ProblemReportResult.UNKNOWN_TITLE
            report(user, title = MetadataId("unknown")) shouldBe ProblemReportResult.UNKNOWN_TITLE
            report(user) shouldBe ProblemReportResult.UNKNOWN_TITLE
            report(user, title = movie, access = access) shouldBe ProblemReportResult.CREATED

            report(user, title = adults)
            reports.find(user, access, limit = 10).reports.map { it.title } shouldBe listOf("movie")
            db.execute("DELETE FROM metadata")
            reports.find(user, access, limit = 10).reports.shouldBeEmpty()
            reports.find(user, ContentAccess.All, limit = 10).reports.map { it.title to it.metadataId } shouldBe
                listOf("adults" to null, "movie" to null)
        }

        test("a user can report a limited number of problems in a day") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            val movie = library.addMovie("movie")
            repeat(20) { report(user, movie) shouldBe ProblemReportResult.CREATED }
            report(user, movie) shouldBe ProblemReportResult.TOO_MANY
            report(other, movie) shouldBe ProblemReportResult.CREATED
            db.execute("UPDATE problem_report SET created_at = '2026-01-01T00:00:00Z' WHERE id = 1")
            report(user, movie) shouldBe ProblemReportResult.CREATED
            report(user, movie) shouldBe ProblemReportResult.TOO_MANY
        }

        test("reports are filtered, answered, closed and opened again") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            listOf(ProblemType.SOUND, ProblemType.VIDEO, ProblemType.SOUND).forEach { report(user, movie, type = it) }
            reports.countOpen() shouldBe 3
            val (last, video, first) = reports.findAll(limit = 10).reports.map { it.id }

            reports.answer(last, "Replaced", isClosed = true) shouldBe true
            reports.answer(999, "Replaced", isClosed = true) shouldBe false
            reports.countOpen() shouldBe 2

            suspend fun ids(
                isClosed: Boolean? = null,
                type: ProblemType? = null,
            ) = reports.findAll(10, isClosed = isClosed, type = type).reports.map { it.id }
            ids(isClosed = true) shouldBe listOf(last)
            ids(isClosed = false) shouldBe listOf(video, first)
            ids(type = ProblemType.SOUND) shouldBe listOf(last, first)
            ids(isClosed = false, type = ProblemType.SOUND) shouldBe listOf(first)
            reports
                .find(user, ContentAccess.All, limit = 10)
                .reports
                .first()
                .run { answer to isClosed } shouldBe ("Replaced" to true)

            reports.answer(last, null, isClosed = false) shouldBe true
            reports.countOpen() shouldBe 3
            // Opening it again doesn't take back what somebody else has written.
            reports
                .findAll(limit = 10)
                .reports
                .first()
                .run { answer to isClosed } shouldBe ("Replaced" to false)
            reports.answer(last, "", isClosed = false) shouldBe true
            reports
                .findAll(limit = 10)
                .reports
                .first()
                .answer
                .shouldBeNull()
        }

        test("pages end at the last report") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            repeat(3) { report(user, movie) }
            val first = reports.findAll(limit = 2)
            val second = reports.findAll(limit = 2, before = first.nextCursor?.toInt())
            (first.reports + second.reports).map { it.id } shouldBe listOf(3, 2, 1)
            second.nextCursor.shouldBeNull()
        }

        test("nothing is left of a deleted user") {
            val user = library.addUser("user")
            report(user, library.addMovie("movie"))
            db.deleteFrom(USER).awaitFirstOrNull()
            db.fetchCount(PROBLEM_REPORT) shouldBe 0
        }
    })
