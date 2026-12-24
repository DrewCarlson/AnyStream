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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.Dialog
import anystream.components.Toaster
import anystream.components.ToasterContainer
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.Playlist
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import anystream.playerMediaLinkId
import anystream.playerPlaylist
import anystream.presentation.home.HomePin
import anystream.presentation.media.WatchedChanges
import anystream.presentation.playlist.PlaylistPickerModel
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistScreenPresenter
import anystream.presentation.playlist.PlaylistScreenProps
import anystream.presentation.playlist.PlaylistSharingModel
import anystream.settle
import anystream.startOver
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaylistScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        playerMediaLinkId.value = null
        playerPlaylist.value = null
    }

    private fun titles() = root.all(".as-list-row h2").map { it.textContent }

    @Test
    fun aMovedTitleKeepsTheFocusAndPlayingRemembersThePlaylist() =
        runTest {
            val id = UserListId("list")
            val items = listOf("A", "B", "C").map { PlaylistItem(MetadataId(it), it, mediaLinkId = MediaLinkId("file-$it")) }

            fun playlistIs(items: List<PlaylistItem>) {
                server.bodies["/api/playlists/list"] = json.encodeToString(PlaylistResponse(Playlist(id, "List", items.size), items))
            }
            playlistIs(items)
            val presenter = PlaylistScreenPresenter(server.client)
            val props = PlaylistScreenProps(id, WatchedChanges(server.client, MainScope()))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { PlaylistScreen(presenter.model(props)) } }
            waitUntil { titles().size == 3 }
            settle()

            listOf(1, 0).forEach { place ->
                playlistIs(items.toMutableList().apply { add(place, removeLast()) })
                root.all("[aria-label='More options for C']").single().click()
                waitUntil { root.all("[role=menuitem]").isNotEmpty() }
                root.all("[role=menuitem]").first { it.textContent == "Move up" }.click()
                waitUntil { titles().indexOf("C") == place }
                settle()
                assertEquals(place, titles().indexOf("C"))
                assertEquals("More options for C", document.activeElement?.getAttribute("aria-label"))
            }
            assertEquals(listOf("""{"before":"B"}""", """{"before":"A"}"""), server.changes)

            // From one menu to the next.
            root.all("[aria-label='More options for A']").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            root.all("[aria-label='More options for B']").single().click()
            settle()
            assertEquals("true", root.all("[aria-label='More options for B']").single().getAttribute("aria-expanded"))
            assertTrue(root.all("[role=menuitem]").isNotEmpty())

            root.all("[aria-label='Play B']").single().click()
            assertEquals(MediaLinkId("file-B"), playerMediaLinkId.value)
            assertEquals(id, playerPlaylist.value?.playlistId)
            startOver(MediaLinkId("file-B"))
            assertEquals(null, playerPlaylist.value)
        }

    @Test
    fun aPlaylistIsShownOnHomeInItsMenu() =
        runTest {
            val changes = mutableListOf<Boolean>()
            val model = PlaylistScreenModel.Loaded(
                id = UserListId("list"),
                name = "List",
                cards = emptyList(),
                play = null,
                homePin = HomePin(isPinned = false, onChange = { changes += it }),
            )
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { PlaylistScreen(model) } }
            waitUntil { root.all("[aria-label='More']").isNotEmpty() }
            root.all("[aria-label='More']").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            root.all("[role=menuitem]").single { it.textContent == "Show on home" }.click()
            assertEquals(listOf(true), changes)
        }

    @Test
    fun aSharedPlaylistCanOnlyBeLeft() =
        runTest {
            var left = 0
            val model = PlaylistScreenModel.Loaded(
                id = UserListId("list"),
                name = "List",
                cards = emptyList(),
                play = null,
                sharing = PlaylistSharingModel(isOwn = false, canEdit = false, label = "From Anna", onLeave = { left += 1 }),
            )
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { PlaylistScreen(model) } }
            waitUntil { root.all("[aria-label='More']").isNotEmpty() }
            assertTrue("0 titles · From Anna" in root.textContent.orEmpty())
            root.all("[aria-label='More']").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            assertEquals(listOf("Leave playlist"), root.all("[role=menuitem]").map { it.textContent })
            root.all("[role=menuitem]").single().click()
            waitUntil { root.all("dialog button").isNotEmpty() }
            root.all("dialog button").single { it.textContent == "Leave" }.click()
            assertEquals(1, left)
        }

    @Test
    fun aDialogStaysOpenWhenTextIsSelectedPastItsEdge() =
        runTest {
            var closed = 0
            composition = renderComposable(root) {
                ToasterContainer(remember { Toaster() }) {
                    Dialog("Name", onClose = { closed += 1 }) { Button { Text("Inside") } }
                }
            }
            waitUntil { root.all("dialog button").isNotEmpty() }
            val dialog = root.all("dialog").single()
            val bubbling = EventInit(bubbles = true)
            root.all("dialog button").single().dispatchEvent(Event("mousedown", bubbling))
            dialog.dispatchEvent(Event("mouseup", bubbling))
            dialog.click()
            assertEquals(0, closed)

            dialog.dispatchEvent(Event("mousedown", bubbling))
            settle()
            dialog.click()
            assertEquals(1, closed)
        }

    @Test
    fun aDialogKeepsTheFocusAndGivesItBack() =
        runTest {
            var isOpen by mutableStateOf(false)
            val created = mutableListOf<String>()
            val picker = PlaylistPickerModel(
                playlists = listOf(Playlist(UserListId("a"), "Weekend", 1)),
                onCreate = { created += it },
                onDismiss = { isOpen = false },
            )
            composition = renderComposable(root) {
                Button({
                    id("opener")
                    onClick { isOpen = true }
                }) { Text("Open") }
                ToasterContainer(remember { Toaster() }) { if (isOpen) PlaylistPicker(picker) }
            }
            val opener = document.getElementById("opener") as HTMLElement
            opener.focus()
            opener.click()
            waitUntil { root.all("dialog").isNotEmpty() }
            settle()
            assertTrue(root.all("dialog").single().contains(document.activeElement))
            assertEquals(listOf("Weekend1 title", " New playlist"), root.all(".as-playlist-choice").map { it.textContent })

            root.all("dialog").single().dispatchEvent(Event("cancel"))
            waitUntil { root.all("dialog").isEmpty() }
            settle()
            assertEquals("opener", document.activeElement?.id)

            opener.click()
            waitUntil { root.all("dialog").isNotEmpty() }
            root.all(".as-playlist-choice").last().click()
            waitUntil { root.all("dialog input").isNotEmpty() }
            settle()
            val field = root.all("dialog input").single()
            assertEquals<Any?>(field, document.activeElement)
            field.asDynamic().value = " Later "
            field.dispatchEvent(Event("input", EventInit(bubbles = true)))
            settle()
            root.all("dialog button[type=submit]").single().click()
            waitUntil { created.isNotEmpty() }
            settle()
            assertEquals(listOf("Later"), created)
            assertTrue(root.all("dialog").isEmpty())
            assertEquals("opener", document.activeElement?.id)
        }
}
