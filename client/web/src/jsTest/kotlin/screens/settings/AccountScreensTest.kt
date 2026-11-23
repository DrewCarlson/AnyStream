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
package anystream.screens.settings

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.AuthSource
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.ManagedUser
import anystream.models.api.UserDevice
import anystream.screens.settings.sections.AccountSection
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

class AccountScreensTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val now = Clock.System.now()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun user(
        id: String,
        source: AuthSource = AuthSource.INTERNAL,
        permissions: Set<Permission> = setOf(Permission.ViewCollection),
        isManaged: Boolean = false,
    ) = ManagedUser(
        user = UserPublic(UserId(id), id, id),
        permissions = permissions,
        authSource = source,
        isDisabled = false,
        createdAt = now,
        arePermissionsManaged = isManaged,
    )

    private fun checkUsers(check: suspend () -> Unit): TestResult =
        runTest {
            val users = listOf(user("me", permissions = setOf(Permission.Global)), user("viewer"), user("provided", AuthSource.OIDC))
            server.bodies["/api/users/admin"] = json.encodeToString(users)
            server.bodies["/api/users/invite"] = "[]"
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { UserManagerScreen(UserId("me")) } }
            waitUntil { root.all("details").size == 3 }
            assertEquals(3, root.all("details").size)
            check()
        }

    @Test
    fun administratorsOnlyChangeWhatTheServerAllows() =
        checkUsers {
            val (me, viewer, provided) = root.all("details")
            assertTrue(me.all("button, input").isEmpty())
            assertEquals(5, viewer.all("input[type=checkbox]").size)
            assertTrue(provided.all("input").isEmpty())
            assertEquals(listOf("Disable provided", "Delete provided"), provided.all("button").map { it.getAttribute("aria-label") })
        }

    @Test
    fun permissionsAreSavedOnceTheyChanged() =
        checkUsers {
            val viewer = root.all("details")[1]
            val save = viewer.all("button").first { it.textContent == "Save permissions" } as HTMLButtonElement
            assertTrue(save.disabled)
            viewer.all("input[type=checkbox]")[2].click()
            waitUntil { !save.disabled }
            assertFalse(save.disabled)
            server.requests.clear()
            save.click()
            waitUntil { "GET /api/users/admin" in server.requests }
            assertEquals("PUT /api/users/viewer/permissions", server.requests.first())
        }

    @Test
    fun permissionsOfTheProviderAreReplacedBySavingTheShownOnes() =
        runTest {
            server.bodies["/api/users/admin"] = json.encodeToString(listOf(user("linked", AuthSource.BOTH)))
            server.bodies["/api/users/invite"] = "[]"
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { UserManagerScreen(UserId("me")) } }
            waitUntil { root.all("details").size == 1 }

            fun save() = root.all("button").first { it.textContent == "Save permissions" } as HTMLButtonElement

            fun summary() =
                root
                    .all("summary")
                    .single()
                    .textContent
                    .orEmpty()
            assertContains(summary(), "identity provider")
            assertFalse(save().disabled)

            server.bodies["/api/users/admin"] = json.encodeToString(listOf(user("linked", AuthSource.BOTH, isManaged = true)))
            save().click()
            waitUntil { save().disabled && "identity provider" !in root.textContent.orEmpty() }
            assertContains(server.requests, "PUT /api/users/linked/permissions")
            assertFalse("identity provider" in root.textContent.orEmpty())
            assertTrue(save().disabled)
        }

    @Test
    fun aNewPasswordStaysUntilItWasSaved() =
        checkUsers {
            val viewer = root.all("details")[1]
            val field = viewer.all("input:not([type=checkbox])").single() as HTMLInputElement
            val submit = viewer.all("button").first { it.textContent == "Set password" } as HTMLButtonElement

            suspend fun submit() {
                server.requests.clear()
                submit.click()
                waitUntil { "GET /api/users/admin" in server.requests }
                waitUntil { field.value.isEmpty() }
                assertContains(server.requests, "POST /api/users/viewer/password")
            }
            field.value = "password"
            field.dispatchEvent(Event("input", js("({ bubbles: true })")))
            waitUntil { !submit.disabled }
            server.refused = setOf("/api/users/viewer/password")
            submit()
            assertEquals("password", field.value)
            server.refused = emptySet()
            submit()
            assertEquals("", field.value)
        }

    @Test
    fun otherDevicesAreSignedOut() =
        runTest {
            val devices = listOf(
                UserDevice("current", "Firefox on Linux", "Web", now, now, isCurrent = true),
                UserDevice("phone", "Phone", "Android", now, now),
            )
            server.bodies["/api/users/session/list"] = json.encodeToString(devices)
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { AccountSection() } }
            waitUntil { root.all("li").size == 2 }
            assertContains(
                root
                    .all("li")
                    .first()
                    .textContent
                    .orEmpty(),
                "This device",
            )
            server.bodies["/api/users/session/list"] = json.encodeToString(devices.take(1))
            root.all("li button").single().click()
            waitUntil { root.all("li").size == 1 }
            assertContains(server.requests, "DELETE /api/users/session/list/phone")
            assertEquals(1, root.all("li").size)
        }

    @Test
    fun aChangedPasswordEmptiesTheForm() =
        runTest {
            server.bodies["/api/users/session/list"] = "[]"
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { AccountSection() } }
            val fields = root.all("input[type=password]").map { it as HTMLInputElement }
            fields.forEach {
                it.value = "password"
                it.dispatchEvent(Event("input", js("({ bubbles: true })")))
            }
            val submit = root.all("button[type=submit]").single() as HTMLButtonElement
            waitUntil { !submit.disabled }
            submit.click()
            waitUntil { fields.all { it.value.isEmpty() } && root.all("[role=status]").isNotEmpty() }
            assertContains(server.requests, "PUT /api/users/user")
            assertContains(
                root
                    .all("[role=status]")
                    .single()
                    .textContent
                    .orEmpty(),
                "was changed",
            )
            assertTrue(fields.all { it.value.isEmpty() })
        }
}
