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
import anystream.models.api.ActivityHistoryPage
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ServerTask
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingGroup
import anystream.models.api.SettingOption
import anystream.models.api.SettingPage
import anystream.models.api.SettingPages
import anystream.models.api.SettingSection
import anystream.models.api.SettingUnit
import anystream.models.api.SettingValue
import anystream.models.api.SettingValues
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.routing.OverviewPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.TimeZone
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val TASKS = "/api/admin/tasks"

class SchedulesTest :
    FunSpec({
        val start = Instant.parse("2026-01-10T03:00:00Z")
        val scan = ServerTask("libraries", "Scan libraries", "New files", isRunning = false, canStart = true, lastStartedAt = start)
        val previews = ServerTask("previews", "Create previews", "For seeking", isRunning = false, canStart = false)
        val podcasts = ServerTask("podcasts", "Update podcasts", "Looks for new episodes", isRunning = false, canStart = true)

        fun ScheduleRow.shown(now: Instant) = text(now, TimeZone.UTC) { "03:00" }

        fun FakeServer.sends(vararg tasks: ServerTask) {
            bodies[TASKS] = { json.encodeToString(tasks.toList()) }
        }

        fun server() =
            FakeServer().apply {
                val interval = SettingField(
                    id = "libraries.scan_interval",
                    type = SettingFieldType.DURATION,
                    title = "Scan for new files",
                    units = listOf(SettingUnit.HOURS.name, SettingUnit.DAYS.name),
                    isInterval = true,
                    named = listOf(SettingOption("0", "Off")),
                )
                val switch = SettingField(id = "previews.enabled", type = SettingFieldType.SWITCH, title = "Create previews")
                val page = SettingPage("libraries", "Libraries", groups = listOf(SettingGroup("scan", fields = listOf(interval, switch))))
                val values = mapOf(
                    interval.id to SettingValue(value = 1.days.inWholeSeconds.toString(), text = "Every day", version = "1"),
                    switch.id to SettingValue(value = "false", text = "Off", version = "1"),
                )
                bodies["/api/activity/now"] = { json.encodeToString(ActivitySnapshot(1)) }
                bodies["/api/activity/history"] = { json.encodeToString(ActivityHistoryPage()) }
                bodies["/api/settings/pages"] = {
                    json.encodeToString(SettingPages(listOf(SettingSection("server", "Server", pages = listOf(page)))))
                }
                bodies["/api/settings/values"] = { json.encodeToString(SettingValues(values)) }
                sends(scan, previews, podcasts)
            }

        fun FakeServer.open(
            onSettingClicked: (SettingLink) -> Unit = {},
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val client = client()
            session.writePermissions(setOf(Permission.ConfigureSystem))
            val presenter = OverviewPagePresenter(client)
            val props = OverviewPageProps(OverviewPage.ACTIVITY, onSettingClicked = onSettingClicked)
            present({ presenter.model(props) }, block)
        }

        suspend fun StateFlow<Any>.awaitRow(
            id: String,
            isReady: (ScheduleRow) -> Boolean,
        ): ScheduleRow {
            fun ActivityModel.find() = schedules?.rows?.find { it.id == id }
            return awaitModel<ActivityModel> { it.find()?.let(isReady) == true }.find().shouldNotBeNull()
        }

        test("a row tells when it runs and ran") {
            val row = ScheduleRow("a", "Scan libraries", "", schedule = "Every day", lastStartedAt = start)
            row.shown(start) shouldBe "Every day · Last run today, 03:00"
            row.shown(start + 1.days) shouldBe "Every day · Last run yesterday, 03:00"
            row.copy(lastStartedAt = null).shown(start) shouldBe "Every day"
            row.copy(schedule = null, lastStartedAt = null).shown(start) shouldBe "Not run since the server started"
            row.copy(isRunning = true, detail = "Movies").shown(start) shouldBe "Running · Movies"
            row.copy(isRunning = true).shown(start) shouldBe "Running"
        }

        test("the schedules come from the settings and lead to them") {
            val opened = mutableListOf<SettingLink>()
            server().open(onSettingClicked = { opened += it }) { models ->
                val scanned = models.awaitRow("libraries") { it.schedule != null }
                scanned.schedule shouldBe "Every day"
                scanned.link shouldBe SettingLink("Change schedule", "libraries", "libraries.scan_interval")
                val disabled = models.awaitRow("previews") { it.link != null }
                disabled.schedule shouldBe "Off"
                disabled.link shouldBe SettingLink("Change setting", "libraries", "previews.enabled")
                disabled.onStart.shouldBeNull()
                val other = models.awaitRow("podcasts") { true }
                other.link.shouldBeNull()
                other.schedule.shouldBeNull()
                other.onStart.shouldNotBeNull()
                models.awaitModel<ActivityModel>().onSettingClicked(scanned.link.shouldNotBeNull())
            }
            opened.single().id shouldBe "libraries.scan_interval"
        }

        test("a task is started, and a failure is told") {
            val server = server()
            server.open { models ->
                models
                    .awaitRow("libraries") { it.onStart != null }
                    .onStart
                    .shouldNotBeNull()
                    .invoke()
                val failed = models.awaitModel<ActivityModel> { it.feedback.message != null }
                failed.feedback.message shouldBe "Couldn't start the task. Try again."
                failed.feedback.isError shouldBe true
                // Only the page tells it.
                failed.schedules
                    .shouldNotBeNull()
                    .feedback.message
                    .shouldBeNull()
                failed.feedback.onShown()

                server.bodies["$TASKS/libraries/start"] = {
                    server.sends(ServerTask("libraries", "Scan libraries", "", isRunning = true, canStart = true, detail = "Movies"))
                    ""
                }
                models
                    .awaitRow("libraries") { it.onStart != null }
                    .onStart
                    .shouldNotBeNull()
                    .invoke()
                models.awaitRow("libraries") { it.isRunning && it.detail == "Movies" }.onStart.shouldBeNull()
                // It is asked for again until it is done.
                server.sends(ServerTask("libraries", "Scan libraries", "", isRunning = false, canStart = true, problem = "No folder"))
                models.awaitRow("libraries") { !it.isRunning && it.problem != null }.problem shouldBe "Last run failed: No folder"
            }
            server.requests.count { it.method == HttpMethod.Post } shouldBe 2
        }

        test("schedules that couldn't be loaded are loaded again") {
            val server = server()
            server.bodies -= TASKS
            server.open { models ->
                val failed = models.awaitModel<ActivityModel> { it.schedules?.hasFailed == true }
                failed.hasFailed shouldBe false
                server.sends(podcasts)
                failed.schedules.shouldNotBeNull().onRetry()
                models.awaitRow("podcasts") { true }
            }
        }
    })
