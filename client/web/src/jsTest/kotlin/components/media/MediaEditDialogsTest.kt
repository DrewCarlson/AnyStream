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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.EditedField
import anystream.models.api.ImageOption
import anystream.models.api.ImageOptionsResponse
import anystream.models.api.ImageOrigin
import anystream.models.api.MAX_IMAGE_BYTES
import anystream.models.api.MediaEditBody
import anystream.models.api.MediaEditResponse
import anystream.models.api.MediaField
import anystream.models.api.Notification
import anystream.presentation.manage.produceArtwork
import anystream.presentation.manage.produceEditDetails
import anystream.settle
import anystream.state.LocalMediaImageVersions
import anystream.state.MediaImageVersions
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLTextAreaElement
import org.w3c.dom.events.Event
import org.w3c.files.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MediaEditDialogsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val id = MetadataId("movie")
    private var composition: Composition? = null
    private var closed = 0
    private var changed = 0

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(content: @Composable () -> Unit) {
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { content() } }
    }

    private fun showDetails() {
        server.bodies["/api/media/movie/edit"] = json.encodeToString(
            MediaEditResponse(
                mapOf(
                    MediaField.TITLE to EditedField("Memento"),
                    MediaField.OVERVIEW to EditedField("Mine", isLocked = true, original = "Theirs"),
                    MediaField.RELEASE_DATE to EditedField("2000-10-11"),
                ),
            ),
        )
        show { EditDetailsDialog(produceEditDetails(server.client, id, onChange = { changed++ }, onDismiss = { closed++ })) }
    }

    private fun showArtwork(type: MediaType) =
        show { ArtworkDialog(produceArtwork(server.client, id, type, onChange = {}, onDismiss = { closed++ })) }

    private fun input(field: MediaField) = document.getElementById("edit-${field.name}")

    private fun type(
        field: MediaField,
        text: String,
    ) {
        when (val element = input(field)) {
            is HTMLInputElement -> element.value = text
            is HTMLTextAreaElement -> element.value = text
        }
        input(field)!!.dispatchEvent(Event("input", EventInit(bubbles = true)))
    }

    private fun press(text: String) = root.all("button").first { it.textContent == text }.click()

    @Test
    fun onlyWhatWasEditedIsSaved() =
        runTest {
            showDetails()
            waitUntil { input(MediaField.TITLE) != null }
            assertEquals("2000-10-11", (input(MediaField.RELEASE_DATE) as HTMLInputElement).value)
            type(MediaField.TITLE, "Memento 2")
            type(MediaField.RELEASE_DATE, "2001-01-01")
            type(MediaField.RELEASE_DATE, "2000-10-11")
            settle()
            root.all("[aria-label='Undo edit of Overview']").single().click()
            settle()
            assertEquals("Theirs", (input(MediaField.OVERVIEW) as HTMLTextAreaElement).value)
            assertEquals(input(MediaField.OVERVIEW), document.activeElement)
            assertEquals(0, root.all("[aria-label='Undo edit of Overview']").size)

            press("Save")
            waitUntil { closed > 0 }
            assertEquals(
                mapOf(MediaField.TITLE to "Memento 2", MediaField.OVERVIEW to null),
                json.decodeFromString<MediaEditBody>(server.changes.single()).fields,
            )
            assertEquals(1 to 1, changed to closed)
        }

    @Test
    fun anEmptyTitleAndAFailureKeepTheDialogOpen() =
        runTest {
            showDetails()
            waitUntil { input(MediaField.TITLE) != null }
            listOf("", "  ").forEach {
                type(MediaField.TITLE, it)
                settle()
                press("Save")
                settle()
            }
            assertEquals(emptyList(), server.changes)

            server.refused = setOf("/api/media/movie/edit")
            type(MediaField.TITLE, "Memento 2")
            settle()
            press("Save")
            waitUntil { root.all("[role=alert]").isNotEmpty() }
            assertEquals(1, root.all("[role=alert]").size)
            assertEquals("Memento 2", (input(MediaField.TITLE) as HTMLInputElement).value)
            assertEquals(0 to 0, changed to closed)

            server.refused = emptySet()
            press("Save")
            waitUntil { closed > 0 }
            assertEquals(1 to 1, changed to closed)
        }

    @Test
    fun picturesAreChosenUploadedAndGivenBack() =
        runTest {
            server.bodies["/api/media/movie/images"] = json.encodeToString(
                ImageOptionsResponse(
                    types = listOf(ImageType.POSTER, ImageType.BACKDROP),
                    options = listOf(
                        ImageOption(ImageType.POSTER, ImageOrigin.LOCAL, id = "hash", isShown = true),
                        ImageOption(ImageType.POSTER, ImageOrigin.PROVIDER, url = "data:,"),
                    ),
                    chosenTypes = setOf(ImageType.POSTER),
                    isComplete = false,
                ),
            )
            showArtwork(MediaType.MOVIE)
            waitUntil { root.all(".as-artwork-section").size == 2 }
            val (poster, background) = root.all(".as-artwork-section")
            assertEquals(
                listOf("Poster 1 of 2, Local file" to "true", "Poster 2 of 2, Provider" to "false"),
                poster.all("[aria-pressed]").map { it.getAttribute("aria-label") to it.getAttribute("aria-pressed") },
            )
            assertTrue("&image=hash" in poster.all("img").first().getAttribute("src")!!)
            assertTrue("didn't respond" in root.textContent!!)

            poster.all("[aria-pressed=true]").single().click()
            settle()
            assertEquals(emptyList(), server.changes)
            poster.all("[aria-pressed=false]").single().click()
            waitUntil { server.requests.count { it == "GET /api/media/movie/images" } == 2 }
            settle()
            assertEquals("""{"id":null,"url":"data:,"}""", server.changes.single())

            fun choose(content: String) {
                val input = background.all("input[type=file]").single()
                val transfer = js("new DataTransfer()")
                transfer.items.add(File(arrayOf(content), "../poster.jpg"))
                input.asDynamic().files = transfer.files
                input.dispatchEvent(Event("change", EventInit(bubbles = true)))
            }
            choose("a".repeat(MAX_IMAGE_BYTES + 1))
            settle()
            assertTrue("too large" in root.all("[role=status]").single().textContent!!)
            assertEquals(1, server.changes.size)
            choose("picture")
            waitUntil { server.changes.size == 2 }
            settle()
            assertEquals("picture", server.changes.last())
            assertTrue("POST /api/media/movie/images/backdrop" in server.requests)
            assertTrue("too large" !in root.all("[role=status]").single().textContent!!)

            root.all("[aria-label='Choose Background automatically']").single().click()
            settle()
            assertEquals(2, server.changes.size)
            root.all("[aria-label='Choose Poster automatically']").single().click()
            waitUntil { server.changes.size == 3 }
            assertTrue("DELETE /api/media/movie/images/poster" in server.requests)
            assertEquals(0, closed)
        }

    @Test
    fun optionsAreDescribedAndLoadedSmall() =
        runTest {
            val path = "/api/media/movie/images"
            showArtwork(MediaType.MUSIC_ALBUM)
            waitUntil { root.all("button").any { it.textContent == "Try again" } }
            server.bodies[path] = json.encodeToString(
                ImageOptionsResponse(
                    types = listOf(ImageType.POSTER),
                    options = listOf(
                        ImageOption(ImageType.POSTER, ImageOrigin.LOCAL, url = "file:key"),
                        ImageOption(
                            type = ImageType.POSTER,
                            origin = ImageOrigin.PROVIDER,
                            url = "data:,large",
                            thumbnailUrl = "data:,small",
                            width = 600,
                            height = 500,
                            language = "de",
                            credit = "Bob",
                        ),
                    ),
                ),
            )
            press("Try again")
            waitUntil { root.all(".as-artwork-option").size == 2 }
            val (local, provided) = root.all(".as-artwork-option")
            assertEquals("Cover 2 of 2, Provider, German, 600 × 500", provided.getAttribute("aria-label"))
            assertEquals(listOf("German · 600 × 500", "Bob"), provided.all("span").map { it.textContent })
            assertEquals("data:,small", provided.all("img").single().getAttribute("src"))
            assertEquals("Local file", local.textContent)
            assertTrue("&file=key" in local.all("img").single().getAttribute("src")!!)
        }

    @Test
    fun aPictureThatGoesAwayLeavesNoBrokenImage() =
        runTest {
            lateinit var versions: MediaImageVersions
            show {
                versions = LocalMediaImageVersions.current
                MediaArtwork(id, "poster", "Memento", 600)
            }
            waitUntil { root.all("img").isNotEmpty() }
            val first = root.all("img").single()
            versions.apply(Notification.MediaImageChanged(id, ImageType.POSTER, 1))
            waitUntil { root.all("img").none { it == first } }
            root.all("img").firstOrNull()?.dispatchEvent(Event("error"))
            waitUntil { root.all(".as-media-artwork-fallback").size == 1 }
        }
}
