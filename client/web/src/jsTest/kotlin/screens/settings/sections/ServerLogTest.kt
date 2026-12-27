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
import anystream.models.api.ServerLogEntry
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Clock

class ServerLogTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val now = Clock.System.now()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    @Test
    fun theNewestMessageIsFirst() =
        runTest {
            server.session.writePermissions(setOf(Permission.Global))
            server.bodies["/api/admin/logs"] = json.encodeToString(
                listOf(
                    ServerLogEntry(1, now, "WARN", "Old", "older"),
                    ServerLogEntry(2, now, "ERROR", "New", "newer", stackTrace = "at line 1"),
                ),
            )
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { ServerLog() } }
            waitUntil { root.all("ul[aria-label='Server messages'] li").size == 2 }
            val rows = root.all("ul[aria-label='Server messages'] li").map { it.textContent.orEmpty() }
            assertEquals(2, rows.size)
            assertContains(rows.first(), "newer")
            assertContains(rows.first(), "at line 1")
        }
}
