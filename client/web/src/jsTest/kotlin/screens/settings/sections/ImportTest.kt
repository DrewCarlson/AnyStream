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
import anystream.models.AuthSource
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.ImportCount
import anystream.models.api.ImportServer
import anystream.models.api.ImportServerLibrary
import anystream.models.api.ImportServerUser
import anystream.models.api.ImportStatus
import anystream.models.api.ImportedUser
import anystream.models.api.ManagedUser
import anystream.models.api.UnmatchedTitle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Clock

private const val IMPORT = "/api/admin/import"

class ImportTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        status: ImportStatus,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.bodies[IMPORT] = json.encodeToString(status)
            server.results["$IMPORT/connect"] = json.encodeToString(
                ImportServer(
                    name = "Home",
                    version = "1.40",
                    users = listOf(ImportServerUser("1", "Ann"), ImportServerUser("5", "Kid", hasEverything = false)),
                    libraries = listOf(ImportServerLibrary("Movies", true), ImportServerLibrary("Songs", false)),
                ),
            )
            server.bodies["/api/users/admin"] = json.encodeToString(
                listOf(
                    ManagedUser(
                        user = UserPublic(UserId("ann-id"), "ann", "Ann"),
                        permissions = emptySet(),
                        authSource = AuthSource.INTERNAL,
                        isDisabled = false,
                        createdAt = Clock.System.now(),
                    ),
                ),
            )
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { ImportContent() } }
            waitUntil { root.querySelector("ul[aria-label='Imported users']") != null }
            block()
        }

    private fun button(text: String) = root.all("button").first { it.textContent == text } as HTMLButtonElement

    private fun text() = root.textContent.orEmpty()

    private fun input(index: Int) = root.all("input")[index] as HTMLInputElement

    private fun enter(
        index: Int,
        value: String,
    ) {
        val input = input(index)
        input.value = value
        input.dispatchEvent(Event("input", EventInit(bubbles = true)))
    }

    @Test
    fun usersWithTheSameNameAreAssigned() =
        check(ImportStatus(isPreview = false, isRunning = false)) {
            listOf("http://plex.test", "secret").forEachIndexed(::enter)
            waitUntil { !button("Connect").disabled }
            button("Connect").click()
            waitUntil { root.all("button").any { it.textContent == "Preview" } }
            assertContains(text(), "Libraries: Movies")
            assertContains(text(), "Songs")

            waitUntil { !button("Preview").disabled }
            button("Preview").click()
            waitUntil { "POST $IMPORT" in server.requests }
            assertContains(server.changes.last(), "\"1\":\"ann-id\"")
            assertContains(server.changes.last(), "\"isPreview\":true")
            assertEquals(false, "\"5\"" in server.changes.last())
        }

    @Test
    fun aNameThatTwoUsersHaveIsNotAssigned() =
        check(ImportStatus(isPreview = false, isRunning = false)) {
            val users = listOf(
                UserPublic(UserId("ann-id"), "ann", "Ann"),
                UserPublic(UserId("profile-id"), "profile-1", "Ann", isManaged = true),
                UserPublic(UserId("kid-id"), "kid", "Kid"),
            )
            server.bodies["/api/users/admin"] = json.encodeToString(
                users.map { user ->
                    ManagedUser(user, emptySet(), AuthSource.INTERNAL, isDisabled = false, createdAt = Clock.System.now())
                },
            )
            listOf("http://plex.test", "secret").forEachIndexed(::enter)
            waitUntil { !button("Connect").disabled }
            button("Connect").click()
            waitUntil { root.all("button").any { it.textContent == "Preview" } }
            waitUntil { !button("Preview").disabled }
            button("Preview").click()
            waitUntil { "POST $IMPORT" in server.requests }
            assertContains(server.changes.last(), "\"5\":\"kid-id\"")
            assertEquals(false, "\"1\"" in server.changes.last())
        }

    @Test
    fun anotherServerDoesNotGetTheToken() =
        check(ImportStatus(isPreview = false, isRunning = false)) {
            enter(0, "http://plex.tst")
            enter(1, "secret")
            // Nothing is connected yet, so this only corrects the address.
            enter(0, "http://plex.test")
            waitUntil { !button("Connect").disabled }
            assertEquals("secret", input(1).value)
            button("Connect").click()
            waitUntil { root.all("button").any { it.textContent == "Preview" } }
            waitUntil { !input(0).disabled }

            enter(0, "http://other.test")
            waitUntil { button("Connect").disabled }
            assertEquals("", input(1).value)
            // What is entered for the other one stays while its address is corrected.
            enter(1, "other-secret")
            enter(0, "http://other.test:8096")
            waitUntil { !button("Connect").disabled }
            assertEquals("other-secret", input(1).value)
        }

    @Test
    fun theResultNamesWhatIsMissing() =
        check(
            ImportStatus(
                isPreview = false,
                isRunning = false,
                users = listOf(ImportedUser(UserId("ann-id"), "Ann", watched = ImportCount(12, 3))),
                unmatched = listOf(UnmatchedTitle("Dark", episodes = 4), UnmatchedTitle("Heat", fileName = "Heat.mkv")),
                unmatchedCount = 5,
            ),
        ) {
            assertContains(text(), "Watched: 12 new, 3 unchanged")
            assertContains(text(), "Not found in AnyStream: 5")
            assertContains(text(), "4 episodes")
            assertContains(text(), "Heat.mkv")
            assertContains(text(), "And 3 more.")
        }

    @Test
    fun aRunningImportCanBeCancelled() =
        check(ImportStatus(isPreview = false, isRunning = true, step = "Reading", done = 500, total = 900)) {
            assertContains(text(), "Reading · 500 of 900")
            button("Cancel").click()
            waitUntil { "DELETE $IMPORT" in server.requests }
            assertContains(server.requests, "DELETE $IMPORT")
        }
}
