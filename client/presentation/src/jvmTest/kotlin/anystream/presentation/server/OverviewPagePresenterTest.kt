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
package anystream.presentation.server

import anystream.client.json
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.ProblemCode
import anystream.models.ProblemType
import anystream.models.api.ActivityHistoryPage
import anystream.models.api.ActivitySnapshot
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.ProblemAnswerBody
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupView
import anystream.models.api.ProblemReport
import anystream.models.api.ProblemReportsResponse
import anystream.models.api.ServerStats
import anystream.models.api.ServerTask
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.core.LastLoaded
import anystream.presentation.present
import anystream.presentation.show
import anystream.routing.OverviewPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val NOW = "/api/activity/now"
private const val GROUPS = "/api/activity/problems/groups"
private const val HISTORY = "/api/activity/history"
private const val TASKS = "/api/admin/tasks"
private const val HEALTH = "/api/admin/health"
private const val REPORTS = "/api/problems/all"

class OverviewPagePresenterTest :
    FunSpec({
        /** Returns how often the page was left. */
        fun FakeServer.open(
            page: OverviewPage,
            vararg permissions: Permission,
            block: suspend (StateFlow<Any>) -> Unit,
        ): Int {
            var left = 0
            val client = client()
            session.writePermissions(permissions.toSet())
            val presenter = OverviewPagePresenter(client)
            val props = OverviewPageProps(page, onForbidden = { left++ })
            present({ presenter.model(props) }) { models ->
                block(models)
                delay(1.seconds)
            }
            return left
        }

        fun server(attentionCount: Int = 2) =
            FakeServer().apply {
                val group = ProblemGroupView(
                    name = "Show",
                    libraryId = LibraryId("shows"),
                    libraryName = "TV Shows",
                    mediaKind = MediaKind.TV,
                    files = 2,
                    problems = mapOf(ProblemCode.NO_MATCH to 2),
                    directoryId = DirectoryId("show"),
                )
                val task = ServerTask("podcasts", "Update podcasts", "Looks for new episodes", isRunning = false, canStart = true)
                bodies[NOW] = { json.encodeToString(ActivitySnapshot(1, attentionCount = attentionCount)) }
                bodies[GROUPS] = { json.encodeToString(ProblemGroupListView(listOf(group))) }
                bodies[HISTORY] = { json.encodeToString(ActivityHistoryPage()) }
                bodies[TASKS] = { json.encodeToString(listOf(task)) }
                bodies[HEALTH] = { json.encodeToString(listOf(HealthCheck("FFmpeg", HealthStatus.OK, "Version 7.1"))) }
                bodies["/api/admin/stats"] = { json.encodeToString(ServerStats()) }
                bodies[REPORTS] = { json.encodeToString(ProblemReportsResponse(emptyList())) }
            }

        fun FakeServer.asked(path: String) = requests.filter { it.url.encodedPath == path }

        test("the activity has the schedules for those who configure the server") {
            val server = server()
            server.statuses[GROUPS] = HttpStatusCode.Forbidden
            val forbidden = server.open(OverviewPage.ACTIVITY, Permission.ConfigureSystem) { models ->
                val model = models.awaitModel<ActivityModel> { it.snapshot != null && it.schedules?.rows != null }
                model.schedules
                    ?.rows
                    ?.single()
                    ?.title shouldBe "Update podcasts"
                model.canPause shouldBe true
                // The server only refuses the files.
                model.hasAttentionFailed shouldBe false
                model.attention.shouldBeNull()
            }
            forbidden shouldBe 0
        }

        test("the activity has the files for those who manage the libraries") {
            val server = server()
            server.statuses[HISTORY] = HttpStatusCode.Forbidden
            val forbidden = server.open(OverviewPage.ACTIVITY, Permission.ManageCollection) { models ->
                val model = models.awaitModel<ActivityModel> { it.attention != null }
                model.attention
                    .shouldNotBeNull()
                    .single()
                    .name shouldBe "Show"
                model.schedules.shouldBeNull()
                model.canPause shouldBe false
                model.hasRecentFailed shouldBe false
            }
            forbidden shouldBe 0
            server.asked(TASKS).shouldBeEmpty()
        }

        test("schedules that the server refuses are only left out") {
            val server = server()
            server.statuses[TASKS] = HttpStatusCode.Forbidden
            val forbidden = server.open(OverviewPage.ACTIVITY, Permission.Global) { models ->
                models.awaitModel<ActivityModel> { it.snapshot != null && it.schedules == null }
            }
            forbidden shouldBe 0
        }

        test("the files that need attention have a page of their own") {
            val server = server()
            server.open(OverviewPage.FILES, Permission.ManageCollection) { models ->
                val model = models.awaitModel<FilesModel> { it.attention != null }
                val group = model.attention.shouldNotBeNull().single()
                group.onChooseTitle()
                models.awaitModel<FilesModel> { it.titleFinder != null }
            } shouldBe 0
            server.asked(HISTORY).shouldBeEmpty()

            server(attentionCount = 0).open(OverviewPage.FILES, Permission.ManageCollection) { models ->
                models.awaitModel<FilesModel> { it.attention?.isEmpty() == true }.hasFailed shouldBe false
            }
        }

        test("files that couldn't be loaded can be loaded again") {
            val server = server()
            val now = server.bodies.getValue(NOW)
            server.bodies -= NOW
            server.open(OverviewPage.FILES, Permission.ManageCollection) { models ->
                val failed = models.awaitModel<FilesModel> { it.hasFailed }
                failed.attention.shouldBeNull()
                server.bodies[NOW] = now
                failed.onRetry()
                models.awaitModel<FilesModel> { it.attention != null }.hasFailed shouldBe false
            } shouldBe 0
        }

        test("a page is left when the server refuses it, not when it fails") {
            val refused = server()
            refused.statuses[HEALTH] = HttpStatusCode.Forbidden
            refused.open(OverviewPage.HEALTH, Permission.ConfigureSystem) { models ->
                models.awaitModel<HealthModel> { it.isForbidden }
            } shouldBe 1

            val failing = server()
            failing.bodies -= HEALTH
            failing.open(OverviewPage.HEALTH, Permission.ConfigureSystem) { models ->
                models.awaitModel<HealthModel> { it.hasFailed }.isForbidden shouldBe false
            } shouldBe 0
        }

        test("reports that the server refuses close their page") {
            val server = server()
            server.statuses[REPORTS] = HttpStatusCode.Forbidden
            server.open(OverviewPage.PROBLEMS, Permission.ManageCollection) { models ->
                models.awaitModel<ProblemsModel> { it.isForbidden }
            } shouldBe 1
            server().open(OverviewPage.PROBLEMS, Permission.ManageCollection) { models ->
                models.awaitModel<ProblemsModel> { it.reports != null }.isForbidden shouldBe false
            } shouldBe 0
        }

        test("a page without its permission is left at once") {
            val pages = mapOf(
                Permission.ManageCollection to listOf(OverviewPage.HEALTH),
                Permission.ConfigureSystem to
                    listOf(OverviewPage.FILES, OverviewPage.STORAGE, OverviewPage.OPTIMIZED, OverviewPage.PROBLEMS),
                Permission.ViewCollection to OverviewPage.entries,
            )
            pages.forEach { (permission, refused) ->
                refused.forEach { page ->
                    server().open(page, permission) { models -> models.awaitModel<OverviewPageModel>() } shouldBe 1
                }
            }
        }

        test("a closed report leaves the open ones and an answer stays with it") {
            val reports = listOf(1, 2).map {
                ProblemReport(it, ProblemType.SOUND, title = "Movie $it", createdAt = Instant.fromEpochSeconds(0))
            }
            val server = FakeServer()
            server.bodies[REPORTS] = { json.encodeToString(ProblemReportsResponse(reports)) }
            server.bodies["/api/problems/1"] = { "" }
            server.open(OverviewPage.PROBLEMS, Permission.ManageCollection) { models ->
                val loaded = models.awaitModel<ProblemsModel> { it.reports?.size == 2 && !it.isLoading }
                loaded.onAnswer(reports[1], "Later", false)
                val refused = models.awaitModel<ProblemsModel> { it.feedback.message != null }
                refused.feedback.message.shouldNotBeNull() shouldContain "Couldn't change"
                refused.feedback.onShown()
                refused.onAnswer(reports[0], "Later", false)
                val answered = models.awaitModel<ProblemsModel> { it.reports?.first()?.answer == "Later" }
                models.awaitModel<ProblemsModel> { it.feedback.message == "Answer saved" }
                answered.onAnswer(reports[0], null, true)
                val closed = models.awaitModel<ProblemsModel> { it.reports?.map(ProblemReport::id) == listOf(2) }
                server.bodies[REPORTS] = { json.encodeToString(ProblemReportsResponse(emptyList())) }
                closed.onShowsClosedChanged(true)
                models.awaitModel<ProblemsModel> { it.showsClosed && it.reports?.isEmpty() == true }
            }
            val bodies = server.requests.filter { it.method == HttpMethod.Put }.map { (it.body as TextContent).text }
            json.decodeFromString<ProblemAnswerBody>(bodies.last()) shouldBe ProblemAnswerBody(answer = null, isClosed = true)
            server.requests
                .last { it.url.encodedPath == REPORTS }
                .url.parameters["closed"] shouldBe "true"
        }

        test("an answer that wasn't saved is kept, also while another page is open") {
            val report = ProblemReport(1, ProblemType.SOUND, title = "Movie", createdAt = Instant.fromEpochSeconds(0))
            val server = FakeServer()
            server.bodies[REPORTS] = { json.encodeToString(ProblemReportsResponse(listOf(report))) }
            val client = server.client()
            server.session.writePermissions(setOf(Permission.ManageCollection))
            val presenter = OverviewPagePresenter(client)
            val props = OverviewPageProps(OverviewPage.PROBLEMS, lastLoaded = LastLoaded())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<ProblemsModel> { it.reports != null }.onDraftChanged(report, "Later ")
                models.awaitModel<ProblemsModel> { it.drafts.isNotEmpty() }.onAnswer(report, "Later", false)
                models.awaitModel<ProblemsModel> { it.feedback.message != null }.drafts shouldBe mapOf(1 to "Later ")
            }
            server.bodies["/api/problems/1"] = { "" }
            present({ presenter.model(props) }) { models ->
                val model = models.awaitModel<ProblemsModel> { it.reports != null }
                model.drafts shouldBe mapOf(1 to "Later ")
                model.onAnswer(report, "Later", false)
                models.awaitModel<ProblemsModel> { it.feedback.message == "Answer saved" }.drafts shouldBe emptyMap<Int, String>()
                model.onDraftChanged(report, "Never")
                models.awaitModel<ProblemsModel> { it.drafts.isNotEmpty() }.onDraftChanged(report, null)
                models.awaitModel<ProblemsModel> { it.drafts.isEmpty() }
            }
        }
    })
