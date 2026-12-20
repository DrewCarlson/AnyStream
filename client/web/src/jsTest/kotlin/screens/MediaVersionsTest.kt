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
import anystream.client.json
import anystream.models.BonusFile
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.ExtraType
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.Scene
import anystream.playerMediaLinkId
import anystream.playerStartOver
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class MediaVersionsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val epoch = Instant.fromEpochSeconds(0)
    private val movie = Movie(
        id = MetadataId("movie"),
        title = "Movie",
        overview = "",
        tmdbId = 1,
        imdbId = null,
        runtime = 100.minutes,
        releaseDate = null,
        createdAt = epoch,
        contentRating = null,
    )
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        playerMediaLinkId.value = null
        playerStartOver.value = null
    }

    private fun file(
        id: String,
        edition: String? = null,
    ) = MediaLink(
        id = MediaLinkId(id),
        metadataId = movie.id,
        directoryId = DirectoryId("movies"),
        filePath = "/movies/$id.mkv",
        descriptor = Descriptor.VIDEO,
        mediaKind = MediaKind.MOVIE,
        type = MediaLinkType.LOCAL,
        lifecycleState = "READY",
        createdAt = epoch,
        updatedAt = epoch,
        edition = edition,
    )

    private fun position(minutes: Int) =
        PlaybackState(PlaybackStateId("a"), MediaLinkId("4k"), movie.id, UserId("user"), minutes.minutes, 100.minutes, epoch, epoch)

    private suspend fun open(response: MovieResponse) {
        server.bodies["/api/media/movie"] = json.encodeToString<MediaLookupResponse>(response)
        val presenter = MediaScreenPresenter(server.client)
        val props = MediaScreenProps(movie.id, WatchedChanges(server.client, MainScope()))
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { MediaScreen(presenter.model(props)) } }
        waitUntil { root.querySelector(".as-media-play") != null }
        settle()
    }

    private fun play() = root.all(".as-media-play").single()

    @Test
    fun editionsAreGroupedAndContinueAtTheirOwnPosition() =
        runTest {
            open(
                MovieResponse(
                    movie,
                    mediaLinks = listOf(file("4k"), file("hd"), file("long", "Extended Cut")),
                    playbackState = position(40),
                    filePositions = mapOf(MediaLinkId("4k") to position(40), MediaLinkId("hd") to position(40)),
                ),
            )
            assertEquals(listOf("Standard", "Extended Cut"), root.all(".as-media-version optgroup").map { it.getAttribute("label") })
            assertEquals("Resume", play().textContent)

            val select = root.querySelector(".as-media-version select") as HTMLSelectElement
            assertEquals("4k", select.value)

            suspend fun choose(id: String) {
                select.value = id
                select.dispatchEvent(Event("change", EventInit(bubbles = true)))
                settle()
            }
            choose("hd")
            assertEquals("Resume", play().textContent)
            choose("long")
            assertEquals("Play", play().textContent)
            play().click()
            assertEquals(MediaLinkId("long"), playerMediaLinkId.value)
        }

    @Test
    fun extrasArePlayedFromTheTitle() =
        runTest {
            val trailer = BonusFile(MediaLinkId("trailer"), "Trailer 2", ExtraType.TRAILER, 2.minutes)
            open(MovieResponse(movie, mediaLinks = listOf(file("4k")), bonusFiles = listOf(trailer)))
            val button = root.all(".as-media-extra").single()
            assertEquals("Trailer 2 Trailer · 2 min", button.textContent)
            button.click()
            assertEquals(trailer.mediaLinkId, playerMediaLinkId.value)
        }

    @Test
    fun scenesPlayTheirFileFromThere() =
        runTest {
            val scenes = listOf(Scene("Start", 0.minutes, "/api/image/0.jpg"), Scene("Chapter 2", 5.minutes, "/api/image/1.jpg"))
            server.bodies["/api/medialink/4k/scenes"] = json.encodeToString(scenes)
            open(MovieResponse(movie, mediaLinks = listOf(file("4k"))))
            waitUntil { root.all(".as-media-scene").size == 2 }
            val scene = root.all(".as-media-scene").last()
            assertEquals("Chapter 25:00", scene.textContent)
            scene.click()
            assertEquals(MediaLinkId("4k"), playerMediaLinkId.value)
            assertEquals(5.minutes, playerStartOver.value?.position)
        }

    @Test
    fun aMovieWithoutExtrasHasNoSectionForThem() =
        runTest {
            open(MovieResponse(movie, mediaLinks = listOf(file("4k"))))
            assertEquals(emptyList(), root.all("h2").filter { it.textContent == "Extras" })
            assertEquals(emptyList(), root.all(".as-media-version"))
        }
}
