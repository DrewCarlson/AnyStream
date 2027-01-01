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
import anystream.models.Permission
import anystream.models.PreparedVersionState
import anystream.models.api.ActivityHistoryPage
import anystream.models.api.ActivitySnapshot
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.PlaybackSessions
import anystream.models.api.PreparedVersionsResponse
import anystream.models.api.StorageDisk
import anystream.models.api.StorageFiles
import anystream.models.api.StorageOverview
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.routing.OverviewPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.StateFlow

private const val SESSIONS = "/api/admin/playback-sessions"
private const val HEALTH = "/api/admin/health"
private const val STORAGE = "/api/storage"
private const val OPTIMIZED = "/api/prepared-versions"
private const val REPORTS = "/api/problems/count"

class OverviewPresenterTest :
    FunSpec({
        fun server(
            reports: Int = 0,
            health: List<HealthCheck> = listOf(HealthCheck("FFmpeg", HealthStatus.OK, "Version 7.1")),
        ) = FakeServer().apply {
            val noFiles = StorageFiles(0, 0)
            val storage = StorageOverview(
                libraries = emptyList(),
                disks = listOf(
                    StorageDisk(emptyList(), hasServerFiles = true, totalBytes = 8_000_000_000_000, freeBytes = 4_000_000_000_000),
                    StorageDisk(emptyList(), hasServerFiles = false, totalBytes = 1_000_000_000_000, freeBytes = 200_000_000_000),
                    StorageDisk(emptyList(), hasServerFiles = false),
                ),
                downloads = noFiles,
                preparedVersions = noFiles,
                previews = noFiles,
                arePreviewsEnabled = true,
            )
            val optimized = PreparedVersionsResponse(
                versions = emptyList(),
                total = 15,
                counts = mapOf(PreparedVersionState.READY.name to 12, PreparedVersionState.QUEUED.name to 3),
                usedBytes = 0,
                qualities = emptyList(),
            )
            bodies[SESSIONS] = { json.encodeToString(PlaybackSessions()) }
            bodies[HEALTH] = { json.encodeToString(health) }
            bodies[STORAGE] = { json.encodeToString(storage) }
            bodies[OPTIMIZED] = { json.encodeToString(optimized) }
            bodies[REPORTS] = { """{"open":$reports}""" }
            bodies["/api/activity/history"] = { json.encodeToString(ActivityHistoryPage()) }
        }

        suspend fun FakeServer.open(
            vararg permissions: Permission,
            snapshot: ActivitySnapshot? = ActivitySnapshot(1),
            props: OverviewProps = OverviewProps(),
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val client = client()
            session.writePermissions(permissions.toSet())
            if (snapshot != null) sendActivity(client, snapshot)
            val presenter = OverviewPresenter(client)
            present({ presenter.model(props) }, block)
        }

        fun FakeServer.paths(): List<String> = requests.map { it.url.encodedPath }

        fun OverviewModel.text(page: OverviewPage): String? = pages.find { it.page == page }?.text

        test("all is well while nothing is to do") {
            val server = server()
            server.open(Permission.Global) { models ->
                val model = models.awaitModel<OverviewModel> { model ->
                    listOf(OverviewPage.STORAGE, OverviewPage.OPTIMIZED, OverviewPage.HEALTH).all { model.text(it) != null }
                }
                model.attention.shouldBeEmpty()
                model.playing.shouldNotBeNull()
                val activity = model.activity.shouldNotBeNull()
                activity.isQuiet shouldBe true
                activity.quietTitle shouldBe "Up to date"
                activity.quietDetail shouldBe "Nothing to do right now"
                // The card leads to the activity.
                model.pages shouldBe listOf(
                    OverviewRow(OverviewPage.FILES),
                    OverviewRow(OverviewPage.STORAGE, "4.2 TB free"),
                    OverviewRow(OverviewPage.OPTIMIZED, "12 ready, 3 waiting"),
                    OverviewRow(OverviewPage.PROBLEMS),
                    OverviewRow(OverviewPage.HEALTH, "Everything works"),
                )
            }
        }

        test("what is loaded for the first time says so") {
            val server = server()
            val props = OverviewProps()

            fun OverviewModel.loading() = pages.filter { it.isLoading }.map { it.page }
            server.open(Permission.Global, props = props) { models ->
                models.awaitModel<OverviewModel>().loading() shouldBe
                    listOf(OverviewPage.STORAGE, OverviewPage.OPTIMIZED, OverviewPage.HEALTH)
                models.awaitModel<OverviewModel> { model -> model.pages.isNotEmpty() && model.loading().isEmpty() }
            }
            server.open(Permission.Global, props = props) { models ->
                models.awaitModel<OverviewModel>().loading().shouldBeEmpty()
            }
        }

        test("what needs attention is at the top and nowhere else, whatever runs") {
            val failed = HealthCheck("FFmpeg", HealthStatus.ERROR, "FFmpeg can't be started.")
            val server = server(reports = 2, health = listOf(failed, HealthCheck("Backups", HealthStatus.WARNING, "Off")))
            server.open(Permission.Global, snapshot = ActivitySnapshot(1, attentionCount = 3)) { models ->
                val model = models.awaitModel<OverviewModel> { it.attention.size == 3 }
                model.attention shouldBe listOf(
                    AttentionItem(OverviewPage.FILES, 3, "3 files need attention"),
                    AttentionItem(OverviewPage.PROBLEMS, 2, "2 problem reports"),
                    AttentionItem(OverviewPage.HEALTH, 1, "1 health check failed"),
                )
                model.pages.filter { it.badge != null } shouldBe listOf(
                    OverviewRow(OverviewPage.FILES, badge = 3),
                    OverviewRow(OverviewPage.PROBLEMS, badge = 2),
                    OverviewRow(OverviewPage.HEALTH, badge = 1),
                )
                val activity = model.activity.shouldNotBeNull()
                activity.attention.shouldBeNull()
                activity.isQuiet shouldBe true
                activity.quietTitle shouldBe "Nothing is running"
                activity.quietDetail.shouldBeNull()
            }
            // Only the card for itself tells what is wrong with the files.
            server.paths() shouldNotContain "/api/activity/problems/groups"
        }

        test("a warning doesn't need attention") {
            val server = server(health = listOf(HealthCheck("Backups", HealthStatus.WARNING, "Off")))
            server.open(Permission.ConfigureSystem) { models ->
                val model = models.awaitModel<OverviewModel> { it.text(OverviewPage.HEALTH) != null }
                model.text(OverviewPage.HEALTH) shouldBe "1 warning"
                model.attention.shouldBeEmpty()
            }
        }

        test("who only manages the libraries sees nothing of the server itself") {
            val server = server(reports = 1)
            server.open(Permission.ManageCollection) { models ->
                val model = models.awaitModel<OverviewModel> { it.text(OverviewPage.STORAGE) != null && it.attention.isNotEmpty() }
                model.playing.shouldBeNull()
                model.activity.shouldNotBeNull()
                model.pages.map { it.page } shouldBe
                    listOf(OverviewPage.FILES, OverviewPage.STORAGE, OverviewPage.OPTIMIZED, OverviewPage.PROBLEMS)
                model.attention.map { it.text } shouldBe listOf("1 problem report")
            }
            server.paths().filter { it.startsWith("/api/admin") }.shouldBeEmpty()
        }

        test("who only configures the server sees nothing of the files") {
            val server = server(reports = 1)
            server.open(Permission.ConfigureSystem, snapshot = ActivitySnapshot(1, attentionCount = 3)) { models ->
                val model = models.awaitModel<OverviewModel> { it.text(OverviewPage.HEALTH) != null }
                model.playing.shouldNotBeNull()
                model.pages.map { it.page } shouldBe listOf(OverviewPage.HEALTH)
                model.attention.shouldBeEmpty()
            }
            listOf(STORAGE, OPTIMIZED, REPORTS).filter { it in server.paths() }.shouldBeEmpty()
        }

        test("everybody else sees nothing") {
            Permission.all.filter { it !in setOf(Permission.Global, Permission.ManageCollection, Permission.ConfigureSystem) }.forEach {
                val server = server(reports = 1)
                server.open(it, snapshot = null) { models ->
                    val model = models.awaitModel<OverviewModel>()
                    model.playing.shouldBeNull()
                    model.pages.shouldBeEmpty()
                    model.attention.shouldBeEmpty()
                }
                listOf(SESSIONS, HEALTH, STORAGE, OPTIMIZED, REPORTS).filter { path -> path in server.paths() }.shouldBeEmpty()
            }
        }

        test("what fails leaves the rest, and what was known stays while the page is opened again") {
            val server = server(reports = 2)
            server.bodies -= STORAGE
            server.statuses[HEALTH] = HttpStatusCode.Forbidden
            server.bodies -= REPORTS
            val props = OverviewProps()
            server.open(Permission.Global, snapshot = ActivitySnapshot(1, attentionCount = 1), props = props) { models ->
                val model = models.awaitModel<OverviewModel> { it.text(OverviewPage.OPTIMIZED) != null && it.attention.isNotEmpty() }
                model.attention.map { it.page } shouldBe listOf(OverviewPage.FILES)
                model.pages shouldContain OverviewRow(OverviewPage.STORAGE)
                model.pages shouldContain OverviewRow(OverviewPage.HEALTH)
            }
            server.bodies -= OPTIMIZED
            server.open(Permission.Global, props = props) { models ->
                models.awaitModel<OverviewModel>().text(OverviewPage.OPTIMIZED) shouldBe "12 ready, 3 waiting"
            }
        }

        test("an older server without the card has a row for the activity") {
            server().open(Permission.ManageCollection, snapshot = null) { models ->
                val model = models.awaitModel<OverviewModel> { it.pages.firstOrNull()?.page == OverviewPage.ACTIVITY }
                model.activity.shouldBeNull()
            }
        }

        test("versions that don't exist aren't counted") {
            PreparedVersionsResponse(emptyList(), 0, emptyMap(), usedBytes = 0, qualities = emptyList()).countsLabel.shouldBeNull()
            PreparedVersionsResponse(emptyList(), 1, mapOf("FAILED" to 1, "READY" to 0), usedBytes = 0, qualities = emptyList())
                .countsLabel shouldBe "1 failed"
        }

        test("versions that aren't needed are only named when there are no others") {
            fun label(vararg counts: Pair<String, Int>) =
                PreparedVersionsResponse(emptyList(), 1, mapOf(*counts), usedBytes = 0, qualities = emptyList()).countsLabel
            label("UNNEEDED" to 2) shouldBe "2 not needed"
            label("READY" to 1, "UNNEEDED" to 2) shouldBe "1 ready"
            label("UNNEEDED" to 0).shouldBeNull()
        }
    })
