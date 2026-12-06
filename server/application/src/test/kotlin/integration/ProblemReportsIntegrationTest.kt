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
package anystream.integration

import anystream.db.MediaLinkDao
import anystream.db.TestLibrary
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.ProblemType
import anystream.models.api.CLIENT_HEADER
import anystream.models.api.DEVICE_HEADER
import anystream.models.api.MAX_PROBLEM_TEXT_LENGTH
import anystream.models.api.ProblemAnswerBody
import anystream.models.api.ProblemReportBody
import anystream.models.api.ProblemReportsCount
import anystream.models.api.ProblemReportsResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.time.Duration.Companion.minutes

class ProblemReportsIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.report(
            session: String,
            body: Any,
        ) = client
            .post("/api/problems") {
                withSession(session)
                header(DEVICE_HEADER, "Pixel")
                header(CLIENT_HEADER, "Android")
                contentType(ContentType.Application.Json)
                setBody(body)
            }.status

        suspend fun IntegrationTestScope.read(
            session: String,
            path: String,
        ) = client.get("/api/problems$path") { withSession(session) }

        suspend fun IntegrationTestScope.answer(
            session: String,
            id: Any,
            body: ProblemAnswerBody,
        ) = client
            .put("/api/problems/$id") {
                withSession(session)
                contentType(ContentType.Application.Json)
                setBody(body)
            }.status

        test("a viewer reports a problem and sees the answer of a manager") {
            integrationTest {
                val admin = signupAdmin()
                val movie = TestLibrary(db).addMovie("movie")
                val file = MediaLinkDao(db).findByMetadataId(movie, ContentAccess.All).single()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                report(viewer, ProblemReportBody(ProblemType.SOUND, " Too quiet ", mediaLinkId = file.id, position = 5.minutes)) shouldBe
                    HttpStatusCode.Created

                read(admin, "/count").body<ProblemReportsCount>().open shouldBe 1
                val report = read(admin, "/all?closed=false&type=SOUND").body<ProblemReportsResponse>().reports.single()
                report.text shouldBe "Too quiet"
                report.metadataId shouldBe movie
                val details = report.details.shouldNotBeNull()
                details.run { listOf(user.username, position, method, device, client) } shouldBe
                    listOf("viewer", 5.minutes, null, "Pixel", "Android")
                details.filePath shouldBe file.filePath
                read(admin, "/all?closed=true").body<ProblemReportsResponse>().reports shouldHaveSize 0
                read(admin, "/all?type=VIDEO").body<ProblemReportsResponse>().reports shouldHaveSize 0

                answer(admin, report.id, ProblemAnswerBody("Replaced", isClosed = true)) shouldBe HttpStatusCode.NoContent
                read(admin, "/count").body<ProblemReportsCount>().open shouldBe 0
                val own = read(viewer, "").body<ProblemReportsResponse>().reports.single()
                own.run { answer to isClosed } shouldBe ("Replaced" to true)
                own.details.shouldBeNull()
                read(admin, "").body<ProblemReportsResponse>().reports shouldHaveSize 0
            }
        }

        test("only those who manage libraries see all reports and answer them") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                report(viewer, ProblemReportBody(ProblemType.VIDEO, metadataId = MetadataId("movie"))) shouldBe HttpStatusCode.Created
                listOf("/all", "/count").forEach { read(viewer, it).status shouldBe HttpStatusCode.Forbidden }
                answer(viewer, 1, ProblemAnswerBody("Fixed")) shouldBe HttpStatusCode.Forbidden
                listOf(99, "unknown").forEach { answer(admin, it, ProblemAnswerBody("Fixed")) shouldBe HttpStatusCode.NotFound }
                client.get("/api/problems").status shouldBe HttpStatusCode.Unauthorized
            }
        }

        test("reports that can't be used are refused") {
            integrationTest {
                val admin = signupAdmin()
                val movie = TestLibrary(db).addMovie("movie")
                listOf(
                    "[]",
                    ProblemReportBody(ProblemType.OTHER, " ", movie),
                    ProblemReportBody(ProblemType.SOUND, "x".repeat(MAX_PROBLEM_TEXT_LENGTH + 1), movie),
                ).forEach { report(admin, it) shouldBe HttpStatusCode.UnprocessableEntity }
                report(admin, ProblemReportBody(ProblemType.SOUND)) shouldBe HttpStatusCode.NotFound
                // A type that only newer apps know.
                report(admin, """{"type":"SMELL","text":"Text","metadataId":"movie"}""") shouldBe HttpStatusCode.Created
                read(admin, "/all")
                    .body<ProblemReportsResponse>()
                    .reports
                    .single()
                    .type shouldBe ProblemType.OTHER
                listOf("?cursor=x", "/all?cursor=x", "/all?type=SMELL").forEach {
                    read(admin, it).status shouldBe HttpStatusCode.UnprocessableEntity
                }

                repeat(19) { report(admin, ProblemReportBody(ProblemType.SOUND, metadataId = movie)) shouldBe HttpStatusCode.Created }
                report(admin, ProblemReportBody(ProblemType.SOUND, metadataId = movie)) shouldBe HttpStatusCode.TooManyRequests
            }
        }
    })
