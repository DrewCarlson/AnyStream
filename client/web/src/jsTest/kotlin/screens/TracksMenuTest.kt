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

import anystream.client.PlayerTracks
import anystream.models.PlaybackSource
import anystream.models.SubtitleTrack
import anystream.models.VideoQuality
import kotlinx.browser.document
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.Element
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList
import kotlin.test.Test
import kotlin.test.assertEquals

class TracksMenuTest {
    private val fullHd = VideoQuality(1080, 8_000_000)
    private val hd = VideoQuality(720, 3_000_000)
    private val source = PlaybackSource(
        url = "url",
        mimeType = "video/mp4",
        qualities = listOf(fullHd, hd),
        originalQuality = VideoQuality(2160, 60_000_000),
    )
    private val chosen = mutableListOf<VideoQuality?>()
    private val chosenSubtitles = mutableListOf<String?>()

    private fun render(
        source: PlaybackSource,
        tracks: PlayerTracks.State = PlayerTracks.State(),
    ): Element {
        val root = document.createElement("div")
        renderComposable(root) {
            TracksMenu(
                tracks = tracks,
                quality = QualityState(source),
                onSelectAudio = {},
                onSelectSubtitles = { chosenSubtitles += it },
                onSelectQuality = { chosen += it },
            )
        }
        return root
    }

    private fun Element.qualities(selector: String = "[role=radio]") =
        querySelectorAll("[aria-label=Quality] $selector").asList().map { it as HTMLElement }

    @Test
    fun offersTheOriginalAndTheQualitiesOfTheFile() {
        val radios = render(source).qualities()
        assertEquals(listOf("Original4K · 60 Mbps", "1080p · 8 Mbps", "720p · 3 Mbps"), radios.map { it.textContent })
        radios.forEach { it.click() }
        assertEquals(listOf(null, fullHd, hd), chosen)
    }

    @Test
    fun marksWhatIsPlayed() {
        val selector = "[aria-checked=true]"
        assertEquals("720p · 3 Mbps", render(source.copy(quality = hd)).qualities(selector).single().textContent)
        assertEquals("Original", render(source.copy(originalQuality = null)).qualities(selector).single().textContent)
    }

    @Test
    fun offersImageSubtitlesThatTheServerCanDraw() {
        val tracks = PlayerTracks.State(subtitles = listOf(SubtitleTrack("image", "hdmv_pgs_subtitle", "eng", isImage = true)))

        fun imageButton(tracks: PlayerTracks.State) =
            render(source, tracks).querySelectorAll("[aria-label=Subtitles] [role=radio]").item(1) as HTMLButtonElement

        val unsupported = imageButton(tracks)
        unsupported.click()
        assertEquals(true, unsupported.disabled)
        assertEquals("EnglishImage subtitles are not supported yet", unsupported.textContent)

        val supported = imageButton(tracks.copy(canBurnSubtitles = true))
        supported.click()
        assertEquals("English", supported.textContent)
        assertEquals(listOf<String?>("image"), chosenSubtitles)
    }

    @Test
    fun hidesTheQualityForOlderServers() {
        assertEquals(null, render(source.copy(qualities = emptyList())).querySelector("[aria-label=Quality]"))
    }
}
