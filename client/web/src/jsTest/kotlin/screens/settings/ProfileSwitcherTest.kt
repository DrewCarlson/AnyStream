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
import anystream.all
import anystream.client.json
import anystream.components.settings.enter
import anystream.models.AvatarColor
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Profile
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class ProfileSwitcherTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private val owner = Profile(UserPublic(UserId("user"), "user", "User"), hasPin = true)
    private val child = Profile(UserPublic(UserId("child"), "child", "Child", AvatarColor.TEAL, isManaged = true), hasPin = true)
    private var closed = 0
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        owner: Profile = this.owner,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.session.writePermissions(setOf(Permission.ViewCollection))
            server.bodies["/api/household/profiles"] = json.encodeToString(listOf(owner, child))
            composition = renderComposable(root) { FakeApp(server.client, router) { ProfileSwitcher(onClose = { closed++ }) } }
            waitUntil { root.all(".as-profiles button").size == 2 }
            block()
        }

    private fun button(text: String) = root.all("dialog button").first { it.textContent.orEmpty().startsWith(text) } as HTMLButtonElement

    private val titles get() = root.all("dialog h2").map { it.textContent }

    @Test
    fun aPinIsNeededToSwitch() =
        check {
            assertEquals(listOf("UUser", "CChildNeeds a PIN"), root.all(".as-profiles button").map { it.textContent })
            button("CChild").click()
            waitUntil { titles == listOf("PIN for Child") }
            assertEquals(listOf<String?>("PIN for Child"), titles)
            assertEquals(true, button("Switch").disabled)
            root.all("dialog input").single().enter("12a34")
            waitUntil { !button("Switch").disabled }
            button("Switch").click()
            waitUntil { server.changes.isNotEmpty() }
            assertContains(server.changes.single(), "\"1234\"")
        }

    @Test
    fun whoHasNoPinChoosesOneFirst() =
        check(Profile(owner.user, hasPin = false)) {
            button("CChild").click()
            waitUntil { titles == listOf("Set a PIN for yourself") }
            assertContains(root.textContent.orEmpty(), "You need it to switch back to yourself")
            button("Cancel").click()
            waitUntil { root.all(".as-profiles").isNotEmpty() }
            assertEquals(emptyList(), server.changes)
        }

    @Test
    fun thePresentProfileOnlyClosesAndOthersAreManagedInTheSettings() =
        check {
            button("UUser").click()
            assertEquals(1, closed)
            button("Manage profiles").click()
            assertEquals(2, closed)
            assertEquals(listOf("/settings/profiles"), router.opened)
        }
}
