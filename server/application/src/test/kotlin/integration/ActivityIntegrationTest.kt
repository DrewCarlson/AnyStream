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
package anystream.integration

import anystream.commands.CommandAcceptance
import anystream.metadata.testing.WireFixtures
import anystream.models.InviteCode
import anystream.models.Permission
import anystream.models.ProblemCode
import anystream.models.api.CreateUserBody
import anystream.models.api.ItemListView
import anystream.models.api.ProblemCountsView
import anystream.models.api.ProblemFileView
import anystream.models.api.ProblemGroupDetailView
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

private val UNMATCHED = WireFixtures.EMPTY_TV_QUERY

private val MIXED_LAYOUT =
    """
    /media
    ├── [Movies]/Memento (2000)/Memento (2000).mkv
    └── [TV]/$UNMATCHED/Season 1
        └── $UNMATCHED - S01E01 - Pilot.mkv
    """.trimIndent()

class ActivityIntegrationTest :
    FunSpec({
        test("unmatched files are counted, listed by problem and can be retried but not dismissed") {
            integrationTest(libraryFileTree = MIXED_LAYOUT) {
                val session = signupAdmin()
                awaitValue("a NO_MATCH problem") {
                    client
                        .get("/api/activity/problems") { withSession(session) }
                        .body<ProblemCountsView>()
                        .counts[ProblemCode.NO_MATCH]
                        ?.takeIf { it > 0 }
                } shouldBe 1

                val items = client
                    .get("/api/activity/items") {
                        withSession(session)
                        url.parameters.append("problem", ProblemCode.NO_MATCH.name)
                    }.body<ItemListView>()
                    .items
                val file = items.single()
                file.filePath.endsWith("$UNMATCHED - S01E01 - Pilot.mkv") shouldBe true
                val problem = file.problems.single { it.code == ProblemCode.NO_MATCH }

                client
                    .post("/api/activity/problems/${problem.id}/dismiss") { withSession(session) }
                    .status shouldBe HttpStatusCode.UnprocessableEntity
                val retry = client.post("/api/activity/problems/${problem.id}/retry") { withSession(session) }
                retry.status shouldBe HttpStatusCode.OK
                retry.body<CommandAcceptance>().shouldBeInstanceOf<CommandAcceptance.Accepted>()

                client
                    .post("/api/activity/problems/999999/retry") { withSession(session) }
                    .status shouldBe HttpStatusCode.NotFound
                client
                    .get("/api/activity/items") {
                        withSession(session)
                        url.parameters.append("problem", ProblemCode.UNCERTAIN_MATCH.name)
                    }.body<ItemListView>()
                    .items
                    .shouldBeEmpty()
            }
        }

        test("files with a problem are grouped by show, with actions for all of them") {
            integrationTest(libraryFileTree = MIXED_LAYOUT) {
                val session = signupAdmin()
                val groups = "/api/activity/problems/groups"
                val group = awaitValue("a show with a problem") {
                    client
                        .get(groups) { withSession(session) }
                        .body<ProblemGroupListView>()
                        .groups
                        .firstOrNull { it.name == UNMATCHED && it.processing == 0 }
                }
                group.files shouldBe 1
                group.seasons shouldBe listOf(1)
                val path = "$groups/${group.directoryId.shouldNotBeNull().value}"

                suspend fun change(
                    action: String,
                    body: String,
                ) = client.post("$path/$action") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }

                val detail = client.get(path) { withSession(session) }.body<ProblemGroupDetailView>()
                val section = detail.sections.single()
                section.name shouldBe "Season 1"
                val files = client
                    .get("$path/files") {
                        withSession(session)
                        url.parameters.append("section", section.key)
                    }.body<List<ProblemFileView>>()
                files.single().mediaLinkId shouldBe group.mediaLinkId
                client.get("$path/matches") { withSession(session) }.status shouldBe HttpStatusCode.UnprocessableEntity

                change("match", """{"remoteId":"wire:movie:1"}""").status shouldBe HttpStatusCode.UnprocessableEntity
                change("match", """{"remoteId":"wire:tv:1-1-1"}""").status shouldBe HttpStatusCode.UnprocessableEntity
                change("keep", "{}").body<ProblemGroupResult>().files shouldBe 0
                change("retry", """{"section":"Season 1/"}""").body<ProblemGroupResult>().files shouldBe 1
                client
                    .post("/api/activity/problems/retry") {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody("""{"problem":"UNCERTAIN_MATCH"}""")
                    }.body<ProblemGroupResult>()
                    .files shouldBe 0
                client.get("$groups/gone") { withSession(session) }.status shouldBe HttpStatusCode.NotFound
            }
        }

        test("activity routes are limited to admins") {
            integrationTest {
                val admin = signupAdmin()
                val invite = client
                    .post("/api/users/invite") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(setOf(Permission.ViewCollection))
                    }.body<InviteCode>()
                val signup = client.post("/api/users") {
                    contentType(ContentType.Application.Json)
                    setBody(CreateUserBody("viewer", "alsosecret", invite.secret))
                }
                val viewer = checkNotNull(signup.headers[IntegrationTestScope.SESSION_HEADER])

                client.get("/api/activity/problems") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/activity/problems/groups") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/activity/items") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                client.post("/api/activity/problems/1/dismiss") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/activity/problems") { withSession(admin) }.status shouldBe HttpStatusCode.OK
            }
        }
    })
