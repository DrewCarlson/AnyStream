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
package anystream.screens.settings

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.models.Permission
import anystream.waitUntil
import app.softwork.routingcompose.route
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun openUnknown(permission: Permission): TestResult =
        runTest {
            server.session.writePermissions(setOf(permission))
            val router = FakeRouter()
            composition = renderComposable(root) {
                FakeApp(server.client, router) { router.route("/") { SettingsScreen("libraries") } }
            }
            waitUntil { router.opened.isNotEmpty() }
            val expected = if (permission == Permission.Global) "/settings/server" else "/settings/profiles"
            assertEquals(listOf(expected), router.opened.toList())
        }

    @Test
    fun anUnknownSectionLeadsToTheFirstOne() = openUnknown(Permission.Global)

    @Test
    fun anUnknownSectionLeadsToOneThatTheUserMaySee() = openUnknown(Permission.ViewCollection)
}
