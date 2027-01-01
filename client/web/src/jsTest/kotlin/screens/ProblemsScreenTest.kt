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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.ProblemDialog
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlaybackMethod
import anystream.models.ProblemType
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.NewEpisode
import anystream.models.api.ProblemAnswerBody
import anystream.models.api.ProblemDetails
import anystream.models.api.ProblemReport
import anystream.models.api.ProblemReportBody
import anystream.models.api.ProblemReportsResponse
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.CalendarView
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.problem.ProblemTarget
import anystream.presentation.problem.produceProblemForm
import anystream.screens.calendar.CalendarScreen
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.HTMLTextAreaElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class ProblemsScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private val now = Clock.System.now()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(content: @Composable () -> Unit) {
        composition = renderComposable(root) { FakeApp(server.client, router) { content() } }
    }

    private fun button(text: String) = root.all("button").first { it.textContent == text }

    private fun HTMLElement.change(
        value: String,
        event: String,
    ) {
        asDynamic().value = value
        dispatchEvent(Event(event, js("({ bubbles: true })")))
    }

    @Test
    fun aProblemIsReportedWithoutUsingTheKeysOfThePage() =
        runTest {
            server.results["/api/problems"] = ""
            var target by mutableStateOf<ProblemTarget?>(ProblemTarget(MetadataId("movie")))
            show { produceProblemForm(server.client, target, onDismiss = { target = null })?.let { ProblemDialog(it) } }
            waitUntil { root.all("dialog select").isNotEmpty() }
            assertTrue(button("Send").hasAttribute("disabled"))
            (root.all("dialog select").single() as HTMLSelectElement).change("SOUND", "change")
            val text = root.all("dialog textarea").single() as HTMLTextAreaElement
            text.change("No voices", "input")
            waitUntil { !button("Send").hasAttribute("disabled") }

            var keys = 0
            val listener: (Event) -> Unit = { keys++ }
            document.addEventListener("keydown", listener)
            button("Send").dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "k", bubbles = true)))
            document.removeEventListener("keydown", listener)
            assertEquals(0, keys)

            button("Send").click()
            waitUntil { "Problem reported" in root.textContent.orEmpty() && document.activeElement == button("Close") }
            assertEquals(button("Close"), document.activeElement)
            assertEquals(
                ProblemReportBody(ProblemType.SOUND, "No voices", MetadataId("movie")),
                json.decodeFromString<ProblemReportBody>(server.changes.single()),
            )
            button("Close").click()
            waitUntil { root.all("dialog").isEmpty() }
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun managersAnswerAndCloseReports() =
        runTest {
            val report = ProblemReport(
                id = 1,
                type = ProblemType.SOUND,
                text = "No voices",
                title = "Movie",
                metadataId = MetadataId("movie"),
                createdAt = now,
                details = ProblemDetails(
                    user = UserPublic(UserId("ann"), "ann", "Ann"),
                    filePath = "/media/movie.mkv",
                    position = 5.minutes,
                    method = PlaybackMethod.HLS_FULL,
                ),
            )
            server.bodies["/api/problems/all"] = json.encodeToString(ProblemReportsResponse(listOf(report)))
            server.bodies["/api/problems/count"] = """{"open":0}"""
            server.session.writePermissions(setOf(Permission.ManageCollection))
            show { AllReports() }
            waitUntil { root.all("li").size == 1 }
            val row = root
                .all("li")
                .single()
                .textContent
                .orEmpty()
            listOf("Movie", "Open", "No voices", "Ann", "At 5:00 · Transcoded", "/media/movie.mkv").forEach { assertContains(row, it) }

            button("Answer").click()
            waitUntil { root.all("dialog textarea").isNotEmpty() }
            root.all("dialog textarea").single().change(" Replaced it ", "input")
            button("Save and close").click()
            waitUntil {
                "Closed" in root
                    .all("li")
                    .single()
                    .textContent
                    .orEmpty()
            }
            assertContains(
                root
                    .all("li")
                    .single()
                    .textContent
                    .orEmpty(),
                "Answer: Replaced it",
            )
            assertContains(server.requests, "PUT /api/problems/1")
            val change = json.decodeFromString<ProblemAnswerBody>(server.changes.single())
            assertEquals(ProblemAnswerBody("Replaced it", isClosed = true), change)
            assertTrue(root.all("dialog").isEmpty())

            // Without the answer, which somebody else may have changed.
            button("Reopen").click()
            waitUntil {
                "Open" in root
                    .all("li")
                    .single()
                    .textContent
                    .orEmpty()
            }
            assertContains(
                root
                    .all("li")
                    .single()
                    .textContent
                    .orEmpty(),
                "Answer: Replaced it",
            )
            assertEquals(ProblemAnswerBody(isClosed = false), json.decodeFromString<ProblemAnswerBody>(server.changes.last()))
        }

    @Test
    fun viewersOnlySeeTheirOwnReports() =
        runTest {
            val report = ProblemReport(id = 1, title = "Gone", createdAt = now, answer = "Try again", isClosed = true)
            server.bodies["/api/problems"] = json.encodeToString(ProblemReportsResponse(listOf(report)))
            server.session.writePermissions(setOf(Permission.ViewCollection))
            show { OwnReports() }
            waitUntil { root.all("li").size == 1 }
            assertContains(
                root
                    .all("li")
                    .single()
                    .textContent
                    .orEmpty(),
                "Answer: Try again",
            )
            assertTrue(root.all("li a, li button, select").isEmpty())
            assertTrue(server.requests.none { it == "GET /api/problems/all" })
        }

    @Test
    fun newEpisodesLeadToTheirPage() =
        runTest {
            val episodes = listOf(
                NewEpisode(MetadataId("e2"), "Second", MetadataId("show"), "Show", 1, 2, now, isNew = true),
                NewEpisode(MetadataId("e1"), "Pilot", MetadataId("show"), "Show", 1, 1, now),
            )
            var followsWatched: Boolean? = null
            val list = NewEpisodesScreenModel(episodes, onSetFollowsWatched = { followsWatched = it })
            val today = now.toLocalDateTime(TimeZone.UTC).date
            show { CalendarScreen(CalendarScreenModel(list, today = today, view = CalendarView.NEW_EPISODES)) }
            waitUntil { root.all("li").size == 2 }
            assertEquals(listOf(true, false), root.all("li").map { "New" in it.textContent.orEmpty() })
            root.all("li a").first().click()
            assertEquals(listOf("/media/e2"), router.opened)
            root.all("[aria-label=More]").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            root.all("[role=menuitem]").first { it.textContent == "Followed shows" }.click()
            waitUntil { root.all("dialog input[role=switch]").isNotEmpty() }
            root.all("dialog input[role=switch]").single().click()
            assertEquals(false, followsWatched)
        }

    @Test
    fun anAnswerThatWasNotSavedStays() =
        runTest {
            val report = ProblemReport(id = 1, title = "Movie", createdAt = now)
            server.bodies["/api/problems/all"] = json.encodeToString(ProblemReportsResponse(listOf(report)))
            server.bodies["/api/problems/count"] = """{"open":1}"""
            server.session.writePermissions(setOf(Permission.ManageCollection))
            server.refused = setOf("/api/problems/1")
            show { AllReports() }
            waitUntil { root.all("li").size == 1 }
            button("Answer").click()
            waitUntil { root.all("dialog textarea").isNotEmpty() }
            root.all("dialog textarea").single().change("Replaced it", "input")
            button("Save").click()
            waitUntil { "Couldn't change the report" in document.body!!.textContent.orEmpty() && !button("Save").hasAttribute("disabled") }
            assertContains(document.body!!.textContent.orEmpty(), "Couldn't change the report")
            assertEquals("Replaced it", (root.all("dialog textarea").single() as HTMLTextAreaElement).value)

            server.refused = emptySet()
            button("Save").click()
            waitUntil { root.all("dialog").isEmpty() }
            assertTrue(root.all("dialog").isEmpty())
            val change = json.decodeFromString<ProblemAnswerBody>(server.changes.last())
            assertEquals(ProblemAnswerBody("Replaced it", isClosed = false), change)
        }
}
