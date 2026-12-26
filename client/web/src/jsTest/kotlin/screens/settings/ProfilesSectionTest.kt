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
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AddAccountBody
import anystream.models.api.PinBody
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import anystream.models.api.SwitchProfileBody
import anystream.models.api.SwitchProfileResponse
import anystream.models.api.ViewingLimits
import anystream.models.api.ViewingTime
import anystream.screens.settings.sections.ProfilesSection
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLOptionElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val PROFILES = "/api/household/profiles"

class ProfilesSectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val viewer = setOf(Permission.ViewCollection)
    private val owner = Profile(UserPublic(UserId("user"), "user", "User"), hasPin = true)
    private val child = Profile(
        user = UserPublic(UserId("child"), "child", "Child", AvatarColor.TEAL, isManaged = true),
        hasPin = true,
        access = ContentAccess(maxAge = 12),
        limits = ContentAccess(maxAge = 16),
    )
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        profiles: List<Profile> = listOf(owner, child),
        permissions: Set<Permission> = viewer,
        check: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.session.writePermissions(permissions)
            server.bodies[PROFILES] = json.encodeToString(profiles)
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { ProfilesSection() } }
            waitUntil { root.all("li").size == profiles.size }
            assertEquals(profiles.size, root.all("li").size)
            check()
        }

    private fun button(text: String) =
        root.all("button").first {
            it.textContent == text || it.getAttribute("aria-label") == text
        } as HTMLButtonElement

    private fun type(
        field: HTMLElement,
        text: String,
    ) {
        (field as HTMLInputElement).value = text
        field.dispatchEvent(Event("input", js("({ bubbles: true })")))
    }

    private suspend fun press(text: String) {
        waitUntil { !button(text).disabled }
        button(text).click()
    }

    @Test
    fun aPinIsNeededToSwitch() =
        check {
            assertContains(
                root
                    .all("li")
                    .last()
                    .textContent
                    .orEmpty(),
                "Needs a PIN · Up to age 12",
            )
            press("Switch to Child")
            waitUntil { root.all("dialog").isNotEmpty() }
            val field = root.all("dialog input").single()

            fun submit() = root.all("dialog button[type=submit]").single() as HTMLButtonElement
            assertTrue(submit().disabled)
            type(field, "12a4")
            settle()
            assertTrue(submit().disabled)
            type(field, "1234")
            waitUntil { !submit().disabled }
            server.results["/api/household/switch"] = json.encodeToString(SwitchProfileResponse("next", child.user, viewer))
            submit().click()
            waitUntil { server.session.fetchToken() == "next" }
            assertEquals(child.user, server.session.fetchUser())
            assertEquals("1234", json.decodeFromString<SwitchProfileBody>(server.changes.single()).pin)
        }

    @Test
    fun moreTimeCanBeAddedForToday() =
        check {
            val path = "$PROFILES/child/viewing-time"
            val today = ViewingTime(ViewingLimits(timeZone = "Europe/Berlin"), "Europe/Berlin", watchedMinutes = 60, minutesLeft = 0)
            server.bodies[path] = json.encodeToString(today)
            server.results["$path/extra"] = json.encodeToString(today.copy(minutesLeft = 15))
            press("Viewing time for Child")
            waitUntil { root.all("dialog [role=group]").size == 7 }
            assertContains(
                root
                    .all("dialog")
                    .single()
                    .textContent
                    .orEmpty(),
                "can't watch right now",
            )
            press("15 minutes more today")
            waitUntil {
                "15 min left" in root
                    .all("dialog [role=status]")
                    .first()
                    .textContent
                    .orEmpty()
            }
            assertTrue("POST $path/extra" in server.requests)
        }

    @Test
    fun aNewProfileHasItsOwnLimits() =
        check(listOf(Profile(owner.user, hasPin = false))) {
            press("Add profile")
            waitUntil { root.all("dialog").isNotEmpty() }
            press("New profile")
            waitUntil { root.all("dialog input[type=password]").size == 1 }
            type(root.all("dialog input[type=password]").single(), "1234")
            press("Continue")
            waitUntil { root.all("dialog input[type=text]").size == 1 }
            type(root.all("dialog input[type=text]").single(), " Lea ")
            root.all("dialog input[type=radio]")[2].click()
            server.results[PROFILES] = json.encodeToString(child)
            server.bodies[PROFILES] = json.encodeToString(listOf(owner, child))
            press("Add")
            waitUntil { root.all("li").size == 2 && root.all("dialog").isEmpty() }
            assertEquals(ProfileBody("Lea", AvatarColor.TEAL, ContentAccess.All, "1234"), json.decodeFromString(server.changes.single()))
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun changesAreExplainedWhenTheyFailAndKeepTheLimits() =
        check {
            press("Edit Child")
            waitUntil { root.all("dialog").isNotEmpty() }
            type(root.all("dialog input[type=text]").single(), "Lea")
            server.refused = setOf("$PROFILES/child")
            press("Save")
            waitUntil { root.all("dialog [role=alert]").isNotEmpty() }
            assertEquals("Couldn't save your change. Try again.", root.all("dialog [role=alert]").single().textContent)
            server.refused = emptySet()
            press("Save")
            waitUntil { root.all("dialog").isEmpty() }
            assertEquals(ProfileBody("Lea", AvatarColor.TEAL, access = null), json.decodeFromString(server.changes.last()))

            press("Edit Child")
            waitUntil { root.all("dialog").isNotEmpty() }
            press("Remove PIN")
            waitUntil { root.all("dialog").isEmpty() }
            assertEquals("PUT $PROFILES/child/pin", server.requests.last { it.startsWith("PUT") })
            assertEquals(null, json.decodeFromString<PinBody>(server.changes.last()).pin)
        }

    @Test
    fun limitsOfTheUserAreNotStoredInTheProfile() =
        check {
            press("Edit Child")
            waitUntil { root.all("dialog").isNotEmpty() }
            assertContains(
                root
                    .all("dialog option")
                    .first { (it as HTMLOptionElement).selected && it.value.isNotEmpty() }
                    .textContent
                    .orEmpty(),
                "16",
            )
            assertContains(root.querySelector("dialog")?.textContent.orEmpty(), "Music, audiobooks and books have no ratings")
            root.all("dialog label").first { it.textContent == "Show unrated titles" }.click()
            press("Save")
            waitUntil { root.all("dialog").isEmpty() }
            assertEquals(
                ContentAccess(maxAge = 16, allowsUnrated = true),
                json.decodeFromString<ProfileBody>(server.changes.single()).access,
            )
        }

    @Test
    fun anAccountIsAddedWithItsPassword() =
        check(listOf(owner)) {
            val anna = Profile(UserPublic(UserId("anna"), "anna", "Anna"), hasPin = false, addedTo = "User")
            press("Add profile")
            waitUntil { root.all("dialog").isNotEmpty() }
            press("Add existing account")
            waitUntil { root.all("dialog input").size == 2 }
            type(root.all("dialog input[type=text]").single(), "anna")
            settle()
            type(root.all("dialog input[type=password]").single(), "secret")
            server.results["/api/household/accounts"] = json.encodeToString(anna)
            server.bodies[PROFILES] = json.encodeToString(listOf(owner, anna))
            press("Add")
            waitUntil { root.all("li").size == 2 && root.all("dialog").isEmpty() }
            assertContains(root.textContent.orEmpty(), "Own account")
            json.decodeFromString<AddAccountBody>(server.changes.single()).run { assertEquals("anna" to "secret", username to password) }

            press("Edit Anna")
            waitUntil { root.all("dialog").isNotEmpty() }
            assertTrue(root.all("dialog input").isEmpty())
            assertTrue(root.all("dialog button").any { it.textContent == "Remove from household" })
        }

    @Test
    fun theOwnPinIsNeededToSwitchBack() =
        check {
            press("Edit User")
            waitUntil { root.all("dialog").isNotEmpty() }
            assertContains(
                root
                    .all("dialog")
                    .single()
                    .textContent
                    .orEmpty(),
                "You need it to switch back",
            )
            assertFalse(root.all("dialog button").any { it.textContent == "Remove PIN" })
        }

    @Test
    fun managedProfilesOnlySwitch() =
        runTest {
            server.session.replace("token", child.user, viewer)
            server.bodies[PROFILES] = json.encodeToString(listOf(owner, child))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { ProfilesSection() } }
            waitUntil { root.all("li").size == 2 }
            assertEquals(listOf<String?>("Switch to User"), root.all("button").map { it.getAttribute("aria-label") })
        }
}
