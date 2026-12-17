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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.Permission
import anystream.models.api.BackupReason
import anystream.models.api.BackupsResponse
import anystream.models.api.DatabaseBackup
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.RestoreResult
import anystream.models.api.ServerLogEntry
import anystream.models.api.ServerTask
import anystream.models.api.SettingView
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

private const val BACKUPS = "/api/admin/backups"

class MaintenanceSectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val now = Clock.System.now()
    private val backup = DatabaseBackup("first.db", now, 2048, BackupReason.MANUAL)
    private val confirm = window.asDynamic().confirm
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        window.asDynamic().confirm = confirm
        composition?.dispose()
        root.remove()
    }

    private fun check(
        permission: Permission = Permission.Global,
        checks: List<HealthCheck> = listOf(
            HealthCheck("Database", HealthStatus.OK, "Works"),
            HealthCheck("FFmpeg", HealthStatus.ERROR, "Missing"),
        ),
        response: BackupsResponse = BackupsResponse(listOf(backup), "/data/backups"),
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.session.writePermissions(setOf(permission))
            server.bodies["/api/admin/health"] = json.encodeToString(checks)
            server.bodies["/api/admin/tasks"] = json.encodeToString(
                listOf(
                    ServerTask(
                        "backup",
                        "Back up",
                        "Saves",
                        isRunning = false,
                        canStart = true,
                        lastStartedAt = now,
                        problem = "Disk full",
                    ),
                    ServerTask("previews", "Pictures", "Works", isRunning = true, canStart = false, detail = "file.mkv"),
                ),
            )
            server.bodies["/api/admin/logs"] = json.encodeToString(
                listOf(
                    ServerLogEntry(1, now, "WARN", "Old", "older"),
                    ServerLogEntry(2, now, "ERROR", "New", "newer", stackTrace = "at line 1"),
                ),
            )
            server.bodies[BACKUPS] = json.encodeToString(response)
            listOf("backups.interval" to "\"36h\"", "backups.kept" to "7").forEach { (key, value) ->
                server.bodies["/api/settings/$key"] =
                    json.encodeToString(SettingView(key, value, "", "", "", "", "", "", null, 0))
            }
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { MaintenanceSection() } }
            waitUntil {
                root.querySelector("ul[aria-label='Messages of the server']") != null &&
                    root.all("ul").all { it.childElementCount > 0 }
            }
            block()
        }

    private fun button(label: String) =
        root
            .all(
                "button",
            ).first { it.getAttribute("aria-label")?.startsWith(label) == true || it.textContent == label } as HTMLButtonElement

    private fun text() = root.textContent.orEmpty()

    @Test
    fun problemsAreNamedAndTasksStarted() =
        check {
            assertContains(root.querySelector("ul[aria-label='Problems']")?.textContent.orEmpty(), "FFmpeg")
            assertFalse("Everything works" in text())
            assertContains(text(), "Failed the last time: Disk full")
            assertContains(text(), "file.mkv")
            assertEquals(1, root.all("button").count { it.textContent == "Run now" })
            button("Run now").click()
            waitUntil { "POST /api/admin/tasks/backup/start" in server.requests }
            assertContains(server.requests, "POST /api/admin/tasks/backup/start")
        }

    @Test
    fun healthIsOneLineWithoutProblems() =
        check(checks = listOf(HealthCheck("Database", HealthStatus.OK, "Connected"))) {
            assertContains(text(), "Everything works")
            assertFalse("Connected" in text())
            button("Show all checks").click()
            waitUntil { "Connected" in text() }
            assertContains(text(), "Connected")
        }

    @Test
    fun theNewestMessageIsFirst() =
        check {
            waitUntil { root.all("ul[aria-label='Messages of the server'] li").size == 2 }
            val rows = root.all("ul[aria-label='Messages of the server'] li").map { it.textContent.orEmpty() }
            assertEquals(2, rows.size)
            assertContains(rows.first(), "newer")
            assertContains(rows.first(), "at line 1")
        }

    @Test
    fun aRestoreIsConfirmedAndCanBeCancelled() =
        check {
            window.asDynamic().confirm = { _: String -> false }
            button("Restore the backup").click()
            assertFalse(server.requests.any { it.startsWith("POST") })

            window.asDynamic().confirm = { _: String -> true }
            server.bodies[BACKUPS] = json.encodeToString(BackupsResponse(listOf(backup), "/data", preparedRestore = backup.name))
            button("Restore the backup").click()
            waitUntil { root.querySelector("[role=alert]") != null }
            assertContains(server.requests, "POST $BACKUPS/first.db/restore")
            assertContains(root.querySelector("[role=alert]")!!.textContent.orEmpty(), "Restart the server")

            waitUntil { !button("Cancel the restore").disabled }
            button("Cancel the restore").click()
            waitUntil { "DELETE $BACKUPS/restore" in server.requests }
            assertContains(server.requests, "DELETE $BACKUPS/restore")
        }

    @Test
    fun settingsShowOtherValuesAndAreSaved() =
        check(response = BackupsResponse(emptyList(), "/data", lastRestore = RestoreResult("Broken"))) {
            assertContains(text(), "Broken")
            assertContains(text(), "There is no backup yet")
            val interval = root.all("select").first() as HTMLSelectElement
            assertEquals("36h", interval.selectedOptions.item(0)?.textContent)
            interval.value = "0"
            interval.dispatchEvent(Event("change", js("({ bubbles: true })")))
            waitUntil { server.changes.isNotEmpty() }
            assertContains(server.requests, "PUT /api/settings/backups.interval")
            assertContains(server.changes.single(), "\\\"0\\\"")
        }

    @Test
    fun backupsAreOnlyForAdministrators() =
        check(Permission.ConfigureSystem) {
            assertFalse("Back up now" in text())
            assertTrue(server.requests.none { BACKUPS in it })
        }
}
