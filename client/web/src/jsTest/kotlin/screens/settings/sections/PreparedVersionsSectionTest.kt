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
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.PrepareVersionsBody
import anystream.models.api.PrepareVersionsResponse
import anystream.models.api.PreparedVersionProgress
import anystream.models.api.PreparedVersionView
import anystream.models.api.PreparedVersionsResponse
import anystream.models.api.SettingView
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

private const val PATH = "/api/prepared-versions"

class PreparedVersionsSectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val quality = VideoQuality(1080, 8_000_000)
    private val confirm = window.asDynamic().confirm
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        window.asDynamic().confirm = confirm
        composition?.dispose()
        root.remove()
    }

    private fun version(
        id: Int,
        title: String,
        state: PreparedVersionState,
        problem: String? = null,
    ) = PreparedVersionView(id, title, quality = quality, state = state, problem = problem)

    private fun check(
        permission: Permission = Permission.ManageCollection,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.session.writePermissions(setOf(permission))
            server.bodies["/api/library"] = json.encodeToString(
                listOf(
                    Library(LibraryId("music"), MediaKind.MUSIC, "Music"),
                    Library(LibraryId("movies"), MediaKind.MOVIE, "Movies"),
                ),
            )
            server.bodies[PATH] = json.encodeToString(
                PreparedVersionsResponse(
                    versions = listOf(
                        version(1, "First", PreparedVersionState.QUEUED),
                        version(2, "Second", PreparedVersionState.READY),
                        version(3, "Third", PreparedVersionState.FAILED, "Broken"),
                    ),
                    total = 3,
                    counts = mapOf("QUEUED" to 1, "READY" to 1, "FAILED" to 1),
                    current = PreparedVersionProgress(1, 0.5f),
                    usedBytes = 2_000_000_000,
                    maxBytes = 100_000_000_000,
                    qualities = listOf(VideoQuality(1080, 12_000_000), quality),
                ),
            )
            listOf("start_hour" to "22", "end_hour" to "6", "max_gb" to "77").forEach { (key, value) ->
                server.bodies["/api/settings/prepared.$key"] =
                    json.encodeToString(SettingView("prepared.$key", value, "", "", "", "", "", "", null, 0))
            }
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { PreparedVersionsSection() } }
            waitUntil { root.all("ul[aria-label='Prepared versions'] li").size == 3 && "Prepare" in buttons() }
            block()
        }

    private fun buttons() = root.all("button").map { it.textContent }

    private fun click(label: String) =
        (root.all("button").first { it.getAttribute("aria-label") == label || it.textContent == label } as HTMLButtonElement).click()

    @Test
    fun theProgressAndSpaceAreShown() =
        check {
            val text = root.textContent.orEmpty()
            assertContains(text, "Converting, 50%")
            assertContains(text, "2 GB of 100 GB used")
            assertContains(text, "Broken")
            assertFalse("Convert from" in text)
        }

    @Test
    fun administratorsChooseTheHours() =
        check(Permission.Global) {
            waitUntil { "Convert from" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "77")
            assertContains(root.all("select option:checked").map { it.textContent }, "22:00")
        }

    @Test
    fun everythingUnwatchedOfALibraryIsOrdered() =
        check {
            server.results[PATH] = json.encodeToString(PrepareVersionsResponse(added = 4))
            click("Prepare everything unwatched")
            waitUntil { "Added 4 versions to the queue." in document.body!!.textContent.orEmpty() }
            assertContains(server.requests, "POST $PATH")
            val body = json.decodeFromString<PrepareVersionsBody>(server.changes.single())
            assertEquals(PrepareVersionsBody(quality, libraryId = LibraryId("movies")), body)
        }

    @Test
    fun onlyFinishedVersionsAreDeletedAfterAQuestion() =
        check {
            window.asDynamic().confirm = { _: String -> false }
            click("Delete Second, ${quality.label}")
            assertFalse(server.requests.any { it.startsWith("DELETE") })
            click("Cancel First, ${quality.label}")
            waitUntil { "DELETE $PATH/1" in server.requests }
            assertContains(server.requests, "DELETE $PATH/1")
        }

    @Test
    fun aFailedVersionIsTriedAgain() =
        check {
            click("Try again: Third, ${quality.label}")
            waitUntil { "POST $PATH/3/retry" in server.requests }
            assertContains(server.requests, "POST $PATH/3/retry")
        }
}
