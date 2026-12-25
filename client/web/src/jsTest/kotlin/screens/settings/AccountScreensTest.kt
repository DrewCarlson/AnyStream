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
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.UserStreamLimits
import anystream.models.api.ApiKeyInfo
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.ManagedUser
import anystream.models.api.TwoStepRecoveryCodes
import anystream.models.api.TwoStepSetup
import anystream.models.api.TwoStepStatus
import anystream.models.api.UserDevice
import anystream.screens.settings.sections.AccountSection
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

private const val KEYS = "/api/api-keys"

class AccountScreensTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val now = Clock.System.now()
    private val libraries = listOf(
        Library(LibraryId("movies"), MediaKind.MOVIE, "Movies"),
        Library(LibraryId("shows"), MediaKind.TV, "Shows"),
    )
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
        limits: ContentAccess = ContentAccess.All,
        isManaged: Boolean = false,
        streamLimits: UserStreamLimits = UserStreamLimits(),
        hasTwoStepLogin: Boolean = false,
    ) = ManagedUser(
        user = UserPublic(UserId(id), id, id),
        permissions = permissions,
        authSource = source,
        isDisabled = false,
        createdAt = now,
        arePermissionsManaged = isManaged,
        access = limits,
        limits = streamLimits,
        hasTwoStepLogin = hasTwoStepLogin,
    )

    private fun checkUsers(
        limits: ContentAccess = ContentAccess.All,
        check: suspend () -> Unit,
    ): TestResult =
        runTest {
            val users =
                listOf(
                    user("me", permissions = setOf(Permission.Global), limits = limits),
                    user("viewer", limits = limits),
                    user("provided", AuthSource.OIDC),
                )
            server.bodies["/api/users/admin"] = json.encodeToString(users)
            server.bodies["/api/users/invite"] = "[]"
            server.bodies["/api/library"] = json.encodeToString(libraries)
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
            assertEquals(
                5,
                viewer
                    .all("fieldset")
                    .first()
                    .all("input[type=checkbox]")
                    .size,
            )
            assertEquals(1, viewer.all("input[type=text]").size)
            assertEquals(listOf("What provided can see", "What provided can stream"), provided.all("legend").map { it.textContent })
            assertTrue(provided.all("input:not([type=checkbox])").isEmpty())
            assertEquals(
                listOf(null, null, "Disable provided", "Delete provided"),
                provided.all("button").map { it.getAttribute("aria-label") },
            )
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
            server.bodies["/api/library"] = "[]"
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
    fun limitsAreSavedOnceTheyChanged() =
        checkUsers {
            val provided = root.all("details")[2]
            val save = provided.all("button").first { it.textContent == "Save limits" } as HTMLButtonElement

            fun checkboxes() = provided.all("fieldset").first().all("input[type=checkbox]")
            assertTrue(save.disabled)
            assertEquals(1, checkboxes().size)

            val ages = provided.all("select").first() as HTMLSelectElement
            ages.value = "12"
            ages.dispatchEvent(Event("change", js("({ bubbles: true })")))
            waitUntil { checkboxes().size == 2 }
            checkboxes().last().click()
            waitUntil { checkboxes().size == 4 }
            checkboxes().last().click()
            waitUntil { !(checkboxes().last() as HTMLInputElement).checked }

            server.requests.clear()
            save.click()
            waitUntil { "GET /api/users/admin" in server.requests }
            assertEquals("PUT /api/users/provided/access", server.requests.first())
            assertEquals(ContentAccess(setOf(libraries.first().id), maxAge = 12), json.decodeFromString(server.changes.last()))
        }

    @Test
    fun streamingLimitsAreSavedOnceTheyChanged() =
        checkUsers {
            val provided = root.all("details")[2]
            val save = provided.all("button").first { it.textContent == "Save streaming limits" } as HTMLButtonElement
            assertTrue(save.disabled)

            val limits = provided.all("fieldset").last()
            limits.all("select").zip(listOf("2", "8000000")).forEach { (select, value) ->
                (select as HTMLSelectElement).value = value
                select.dispatchEvent(Event("change", js("({ bubbles: true })")))
                waitUntil { select.all("option[selected]").singleOrNull()?.getAttribute("value") == value }
            }
            assertTrue(!save.disabled)
            limits.all("input[type=checkbox]").single().click()
            waitUntil { !(limits.all("input[type=checkbox]").single() as HTMLInputElement).checked }

            server.requests.clear()
            val expected = UserStreamLimits(maxStreams = 2, maxBitrate = 8_000_000, allowsEncoding = false)
            server.bodies["/api/users/admin"] = json.encodeToString(listOf(user("provided", AuthSource.OIDC, streamLimits = expected)))
            save.click()
            waitUntil { "GET /api/users/admin" in server.requests }
            assertEquals("PUT /api/users/provided/limits", server.requests.first())
            assertEquals(expected, json.decodeFromString(server.changes.last()))
            waitUntil { root.all("details").size == 1 }
            assertContains(
                root
                    .all("summary")
                    .single()
                    .textContent
                    .orEmpty(),
                "2 videos at a time · up to 8 Mbps · no transcoding",
            )
        }

    @Test
    fun limitsAreShownWhileTheyApply() =
        checkUsers(limits = ContentAccess(setOf(libraries.last().id), maxAge = 12)) {
            val (me, viewer) = root.all("details summary").map { it.textContent.orEmpty() }
            assertContains(viewer, "Up to age 12 · Shows")
            assertFalse("12" in me)
        }

    @Test
    fun twoStepLoginIsRemovedAfterAQuestion() =
        runTest {
            server.bodies["/api/users/admin"] = json.encodeToString(listOf(user("viewer", hasTwoStepLogin = true)))
            server.bodies["/api/users/invite"] = "[]"
            server.bodies["/api/library"] = "[]"
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { UserManagerScreen(UserId("me")) } }
            waitUntil { root.all("details").size == 1 }
            assertContains(
                root
                    .all("summary")
                    .single()
                    .textContent
                    .orEmpty(),
                "two-step login",
            )

            fun buttons() = root.all("button").filter { it.textContent == "Turn off two-step login" }
            val confirm = window.asDynamic().confirm
            try {
                server.requests.clear()
                window.asDynamic().confirm = { _: String -> false }
                buttons().single().click()
                assertTrue(server.requests.isEmpty())

                server.bodies["/api/users/admin"] = json.encodeToString(listOf(user("viewer")))
                window.asDynamic().confirm = { _: String -> true }
                buttons().single().click()
                waitUntil { buttons().isEmpty() }
            } finally {
                window.asDynamic().confirm = confirm
            }
            assertEquals("DELETE /api/users/viewer/two-step", server.requests.first())
        }

    @Test
    fun twoStepLoginIsSwitchedOn() =
        runTest {
            server.bodies["/api/users/session/list"] = "[]"
            server.bodies["/api/two-step"] = json.encodeToString(TwoStepStatus(isAvailable = true, isEnabled = false))
            server.results["/api/two-step/setup"] = json.encodeToString(TwoStepSetup("ABCDEFGH", "otpauth://totp/user?secret=ABCDEFGH"))
            server.results["/api/two-step/confirm"] = json.encodeToString(TwoStepRecoveryCodes(listOf("AAAA-BBBB", "CCCC-DDDD")))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { AccountSection() } }

            fun button(text: String) = root.all("button").firstOrNull { it.textContent == text } as HTMLButtonElement?

            suspend fun submit(
                value: String,
                text: String,
            ) {
                waitUntil { button(text) != null }
                val field = root.all("form input:not([type=checkbox])").last() as HTMLInputElement
                field.value = value
                field.dispatchEvent(Event("input", js("({ bubbles: true })")))
                waitUntil { button(text)?.disabled == false }
                button(text)!!.click()
            }
            submit("password", "Set up two-step login")
            submit("123456", "Turn on two-step login")
            waitUntil { root.all("pre").isNotEmpty() }

            assertEquals("AAAA-BBBB\nCCCC-DDDD", root.all("pre").single().textContent)
            assertEquals(listOf("""{"password":"password"}""", """{"code":"123456"}"""), server.changes)

            server.bodies["/api/two-step"] =
                json.encodeToString(TwoStepStatus(isAvailable = true, isEnabled = true, recoveryCodesLeft = 10))
            button("I've saved them")!!.click()
            waitUntil { button("Turn off two-step login") != null }
            assertContains(root.textContent.orEmpty(), "Recovery codes left: 10.")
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
    fun aNewKeyIsShownOnce() =
        runTest {
            val old = ApiKeyInfo("old", "Script", isReadOnly = true, createdAt = now)
            val new = ApiKeyInfo("new", "Kodi", createdAt = now)
            server.bodies["/api/users/session/list"] = "[]"
            server.bodies[KEYS] = json.encodeToString(listOf(old))
            server.answers["POST $KEYS"] = json.encodeToString(CreateApiKeyResponse("ask_secret", new))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { AccountSection() } }
            waitUntil { root.all("ul[aria-label='API keys'] li").size == 1 }
            assertContains(root.textContent.orEmpty(), "Read-only · Never used")
            assertEquals(1, root.all("a[href$='/api/openapi.json']").size)

            root.all("button").single { it.textContent == "Create a key" }.click()
            waitUntil { root.all("input[maxlength='64']").isNotEmpty() }
            val name = root.all("input[maxlength='64']").single() as HTMLInputElement
            name.value = "Kodi"
            name.dispatchEvent(Event("input", js("({ bubbles: true })")))
            val access = root.all("select").first() as HTMLSelectElement
            access.value = "1"
            access.dispatchEvent(Event("change", js("({ bubbles: true })")))
            val submit = root.all("button[type=submit]").single { it.textContent == "Create key" } as HTMLButtonElement
            waitUntil { !submit.disabled }
            server.bodies[KEYS] = json.encodeToString(listOf(new, old))
            submit.click()
            waitUntil { root.all("ul[aria-label='API keys'] li").size == 2 }
            assertEquals(CreateApiKeyBody("Kodi"), json.decodeFromString(server.changes.single()))
            assertEquals("ask_secret", (root.all("input[readonly]").single() as HTMLInputElement).value)

            root.all("button").single { it.textContent == "Create a key" }.click()
            waitUntil { root.all("input[readonly]").isEmpty() }
            assertTrue(root.all("input[readonly]").isEmpty())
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
                "Password changed",
            )
            assertTrue(fields.all { it.value.isEmpty() })
        }
}
