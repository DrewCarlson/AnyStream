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
package anystream.screens

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.AnyStreamClient
import anystream.client.SessionDataStore
import anystream.waitUntil
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

private const val TORRENT =
    """{"added_on":0,"amount_left":5,"auto_tmm":false,"availability":0,"category":"","completed":5,"completion_on":0,""" +
        """"content_path":"","dl_limit":0,"dlspeed":0,"downloaded":0,"downloaded_session":0,"eta":0,"f_l_piece_prio":false,""" +
        """"force_start":false,"hash":"abc","last_activity":0,"magnet_uri":"","max_ratio":0,"max_seeding_time":0,"name":"Movie",""" +
        """"num_complete":0,"num_incomplete":0,"num_leechs":0,"num_seeds":0,"priority":0,"progress":0.5,"ratio":0,"ratio_limit":0,""" +
        """"save_path":"","seeding_time":0,"seeding_time_limit":0,"seen_complete":0,"seq_dl":false,"size":10,"state":"stoppedDL",""" +
        """"super_seeding":false,"tags":"","time_active":0,"total_size":10,"tracker":"","up_limit":0,"uploaded":0,""" +
        """"uploaded_session":0,"upspeed":0}"""

class DownloadsScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(client: AnyStreamClient = server.client) {
        composition = renderComposable(root) { FakeApp(client, FakeRouter()) { DownloadsScreen() } }
    }

    private fun text() = root.textContent.orEmpty()

    private fun button(name: String) = root.all("button").single { it.textContent?.trim() == name || it.getAttribute("aria-label") == name }

    private suspend fun choose(entry: String) {
        button("More options for Movie").click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").single { it.textContent?.trim() == entry }.click()
        waitUntil { root.all("dialog").isNotEmpty() }
    }

    @Test
    fun aFailureCanBeTriedAgain() =
        runTest {
            show()
            waitUntil { "Couldn't load your downloads" in text() }
            assertContains(text(), "Couldn't load your downloads")

            server.bodies["/api/torrents"] = "[]"
            button("Try again").click()
            waitUntil { "No downloads yet" in text() }
            assertContains(text(), "No downloads yet")
        }

    @Test
    fun theReasonIsShownInsteadOfAnEmptyList() =
        runTest {
            val engine = MockEngine {
                respond("""{"problem":"LOGIN_REFUSED"}""", HttpStatusCode.ServiceUnavailable, headersOf("Content-Type", "application/json"))
            }
            val dataStore = object : SessionDataStore {
                override fun read(key: String): String? = null

                override fun write(
                    key: String,
                    value: String,
                ) = Unit

                override fun remove(key: String) = Unit
            }
            show(AnyStreamClient("https://test.invalid", HttpClient(engine), server.session, dataStore))
            waitUntil { "rejected the login" in text() }
            assertContains(text(), "rejected the login")
            assertEquals(false, "No downloads yet" in text())
        }

    @Test
    fun aMagnetLinkIsAdded() =
        runTest {
            server.bodies["/api/torrents"] = "[]"
            show()
            waitUntil { "No downloads yet" in text() }
            button("Add download").click()
            waitUntil { root.all("dialog input").isNotEmpty() }
            val field = root.all("dialog input").single()
            field.asDynamic().value = "magnet:?xt=urn:btih:abc"
            field.dispatchEvent(Event("input", EventInit(bubbles = true)))
            waitUntil { !button("Add").hasAttribute("disabled") }
            button("Add").click()
            waitUntil { root.all("dialog").isEmpty() }
            assertContains(server.requests, "POST /api/torrents")
            assertContains(server.changes.single(), "magnet:?xt=urn:btih:abc")
        }

    @Test
    fun aDownloadIsResumedAndRemoved() =
        runTest {
            server.bodies["/api/torrents"] = "[$TORRENT]"
            server.bodies["/api/torrents/abc/files"] =
                """[{"index":0,"name":"Movie.mkv","size":10,"progress":0.5,"priority":1,"piece_range":[0,1],"availability":1}]"""
            show()
            waitUntil { "Movie" in text() }
            button("Resume Movie").click()
            waitUntil { "POST /api/torrents/abc/resume" in server.requests }
            assertContains(server.requests, "POST /api/torrents/abc/resume")

            choose("Show files")
            waitUntil { "Movie.mkv" in text() }
            assertContains(text(), "Movie.mkv")
            button("Close").click()
            waitUntil { root.all("dialog").isEmpty() }

            choose("Remove")
            root.all("dialog button").single { it.textContent == "Remove" }.click()
            waitUntil { "DELETE /api/torrents/abc" in server.requests }
            assertContains(server.requests, "DELETE /api/torrents/abc")
        }
}
