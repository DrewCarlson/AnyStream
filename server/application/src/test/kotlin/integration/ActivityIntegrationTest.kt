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
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.ProblemCode
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivityHistoryPage
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityItemsResponse
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivityResult
import anystream.models.api.ActivitySnapshot
import anystream.models.api.CreateUserBody
import anystream.models.api.EpisodeOptions
import anystream.models.api.ItemListView
import anystream.models.api.ItemMatchRequest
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
import io.ktor.client.request.put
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

        test("the episodes that a file can be are listed, and only those of the chosen show are accepted") {
            integrationTest(libraryFileTree = MIXED_LAYOUT) {
                val session = signupAdmin()
                val file = awaitValue("a NO_MATCH problem") {
                    client
                        .get("/api/activity/items") {
                            withSession(session)
                            url.parameters.append("problem", ProblemCode.NO_MATCH.name)
                        }.body<ItemListView>()
                        .items
                        .firstOrNull()
                }
                val path = "/api/activity/items/${file.mediaLinkId.value}"
                val options = client.get("$path/episodes") { withSession(session) }.body<EpisodeOptions>()
                options.showName shouldBe UNMATCHED
                options.show shouldBe null
                options.seasonNumber shouldBe 1
                client.get("$path/episodes?show=wire:movie:1") { withSession(session) }.status shouldBe HttpStatusCode.UnprocessableEntity
                client.get("$path/episodes") {}.status shouldBe HttpStatusCode.Unauthorized
                client.get("/api/activity/items/gone/episodes") { withSession(session) }.status shouldBe HttpStatusCode.NotFound

                suspend fun choose(vararg episodes: String) =
                    client
                        .post("$path/match") {
                            withSession(session)
                            contentType(ContentType.Application.Json)
                            setBody(ItemMatchRequest("wire:tv:1", episodes.toList()))
                        }.status
                listOf("wire:tv:2-1-1", "wire:tv:1-1", "wire:movie:1", "other:tv:1-1-1", "?").forEach {
                    choose("wire:tv:1-1-1", it) shouldBe HttpStatusCode.UnprocessableEntity
                }
                choose("wire:tv:1-1-1", "wire:tv:1-1-2") shouldBe HttpStatusCode.OK
            }
        }

        test("activity routes are limited to users who manage something") {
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

        test("a finished scan is in the history, and only administrators see it") {
            integrationTest(libraryFileTree = MIXED_LAYOUT) {
                val admin = signupAdmin()
                val library = awaitValue("a library with shows") { listLibraries(admin).find { it.mediaKind == MediaKind.TV } }
                // The first one found a new file, although nothing is known about it.
                val scan = awaitValue("a finished scan") {
                    client
                        .get("/api/activity/history") { withSession(admin) }
                        .body<ActivityHistoryPage>()
                        .entries
                        .find { it.kind == ActivityKind.SCAN && it.libraryName == library.name }
                }
                (scan.done > 0) shouldBe true
                scan.added shouldBe 0
                scan.result shouldBe ActivityResult.DONE
                val file = client
                    .get("/api/activity/history/${scan.id}/items") { withSession(admin) }
                    .body<ActivityItemsResponse>()
                    .items
                    .single()
                file shouldBe scan.item
                file.run { Triple(title, mediaKind, libraryName) } shouldBe
                    Triple("$UNMATCHED - S01E01 - Pilot.mkv", MediaKind.TV, library.name)
                file.run { state to problem } shouldBe (ActivityItemState.FAILED to ProblemCode.NO_MATCH)
                // The movie can't be read in this environment, and nothing is known about the show.
                awaitValue("the files that need attention") {
                    client
                        .get("/api/activity/now") { withSession(admin) }
                        .body<ActivitySnapshot>()
                        .takeIf { it.attentionCount == 2 && it.historyAt != null }
                }.attentionAt.shouldNotBeNull()
                client
                    .get("/api/activity/problems/groups") { withSession(admin) }
                    .body<ProblemGroupListView>()
                    .files shouldBe 2

                val manager = signupInvited(admin, "manager", Permission.ManageCollection)
                client.get("/api/activity/now") { withSession(manager) }.status shouldBe HttpStatusCode.OK
                client.get("/api/activity/folders") { withSession(manager) }.status shouldBe HttpStatusCode.OK
                client.get("/api/activity/problems/groups") { withSession(manager) }.status shouldBe HttpStatusCode.OK
                client.get("/api/activity/history") { withSession(manager) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/activity/active") { withSession(manager) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/activity/operations") { withSession(manager) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/activity/failures/PREVIEWS") { withSession(manager) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/activity/history/${scan.id}/items") { withSession(manager) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/activity/tasks/scan:gone/items") { withSession(manager) }.status shouldBe HttpStatusCode.NotFound
                client.get("/api/activity/tasks/previews/items") { withSession(manager) }.status shouldBe HttpStatusCode.Forbidden
                client.post("/api/activity/tasks/scan:gone/cancel") { withSession(manager) }.status shouldBe HttpStatusCode.NotFound
                client.post("/api/activity/tasks/previews/cancel") { withSession(manager) }.status shouldBe HttpStatusCode.Forbidden

                val viewer = signupInvited(admin, "viewer")
                client.get("/api/activity/now") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                client.get("/api/activity/tasks/metadata/items") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                client.post("/api/activity/tasks/metadata/retry") { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
            }
        }

        test("work in the background is paused and resumed by administrators") {
            integrationTest {
                val admin = signupAdmin()

                suspend fun setPause(
                    session: String,
                    isPaused: Boolean,
                ) = client
                    .put("/api/activity/pause") {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody(ActivityPauseRequest(isPaused))
                    }.status

                suspend fun awaitPause(isPaused: Boolean) =
                    awaitValue("isPaused is $isPaused") {
                        client
                            .get("/api/activity/now") { withSession(admin) }
                            .body<ActivitySnapshot>()
                            .takeIf { it.isPaused == isPaused }
                    }

                setPause(signupInvited(admin, "manager", Permission.ManageCollection), true) shouldBe HttpStatusCode.Forbidden
                setPause(admin, true) shouldBe HttpStatusCode.NoContent
                awaitPause(true)
                setPause(admin, false) shouldBe HttpStatusCode.NoContent
                awaitPause(false)

                client
                    .get("/api/activity/failures/PREVIEWS") { withSession(admin) }
                    .body<List<ActivityFailure>>()
                    .shouldBeEmpty()
                client.post("/api/activity/failures/PREVIEWS/retry") { withSession(admin) }.status shouldBe HttpStatusCode.NoContent
                client.get("/api/activity/failures/GONE") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
            }
        }
    })
