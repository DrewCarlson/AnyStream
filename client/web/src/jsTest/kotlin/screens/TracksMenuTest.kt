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
import anystream.models.PlaybackLimits
import anystream.models.PlaybackSource
import anystream.models.SubtitleTrack
import anystream.models.VideoQuality
import anystream.presentation.player.PLAYBACK_SPEEDS
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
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
    private var finds = 0
    private var automaticChoices = 0
    private val nightModes = mutableListOf<Boolean>()
    private val chosenSubtitles = mutableListOf<String?>()
    private val chosenSpeeds = mutableListOf<Float>()
    private val chosenSleepTimes = mutableListOf<SleepTime?>()

    private fun render(
        source: PlaybackSource,
        tracks: PlayerTracks.State = PlayerTracks.State(),
        isNightModeOn: Boolean? = null,
        speed: Float = 1f,
        sleep: SleepTimer.State? = null,
    ): Element {
        val root = document.createElement("div")
        renderComposable(root) {
            TracksMenu(
                tracks = tracks,
                quality = QualityState(source),
                isNightModeOn = isNightModeOn,
                speed = speed,
                sleep = sleep,
                onSelectAudio = {},
                onSelectSubtitles = { chosenSubtitles += it },
                onSelectQuality = { chosen += it },
                onSelectAutomaticQuality = { automaticChoices += 1 },
                onNightModeChange = { nightModes += it },
                onSelectSpeed = { chosenSpeeds += it },
                onSelectSleep = { chosenSleepTimes += it },
                onFindSubtitles = { finds++ },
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
    fun explainsWhyTheOriginalCannotBeChosen() {
        val limits = PlaybackLimits(maxBitrate = 8_000_000)
        val limited = render(source.copy(quality = fullHd, limits = limits))
        assertEquals(listOf("1080p · 8 Mbps", "720p · 3 Mbps"), limited.qualities().map { it.textContent })
        assertEquals("1080p · 8 Mbps", limited.qualities("[aria-checked=true]").single().textContent)
        assertEquals("Your account can use at most 8 Mbps, so the original can't be chosen.", limited.note())

        val unconverted = render(source.copy(qualities = emptyList(), limits = PlaybackLimits(allowsEncoding = false)))
        assertEquals(listOf("Original4K · 60 Mbps"), unconverted.qualities().map { it.textContent })
        assertEquals("Your account can only play the original quality.", unconverted.note())
        assertEquals(null, render(source).note())
    }

    /** What screen readers tell about the qualities. */
    private fun Element.note(): String? =
        querySelector("[aria-label=Quality]")
            ?.getAttribute("aria-describedby")
            ?.let { querySelector("#$it") }
            ?.textContent

    @Test
    fun marksWhatIsPlayed() {
        val selector = "[aria-checked=true]"
        assertEquals("720p · 3 Mbps", render(source.copy(quality = hd)).qualities(selector).single().textContent)
        assertEquals("Original", render(source.copy(originalQuality = null)).qualities(selector).single().textContent)
    }

    @Test
    fun offersAutomaticQualityUpToTheMaximum() {
        val adaptive = source.copy(canAdaptQuality = true, quality = hd)
        val radios = render(adaptive).qualities()
        assertEquals("AutomaticFollows your connection, up to 720p · 3 Mbps", radios.first().textContent)
        assertEquals(listOf("false", "false", "false", "true"), radios.map { it.getAttribute("aria-checked") })
        radios.first().click()
        assertEquals(1, automaticChoices)

        val checked = render(adaptive.copy(adaptsQuality = true)).qualities("[aria-checked=true]")
        assertEquals(radios.first().textContent, checked.single().textContent)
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
    fun turnsNightModeOnAndOff() {
        fun checkbox(isOn: Boolean?) = render(source, isNightModeOn = isOn).querySelector("[role=checkbox]") as HTMLElement?
        assertEquals(null, checkbox(null))
        listOf(true, false).forEach { isOn ->
            val button = checkbox(isOn)
            assertEquals(isOn.toString(), button?.getAttribute("aria-checked"))
            button?.click()
        }
        assertEquals(listOf(false, true), nightModes)
    }

    @Test
    fun offersTheSpeedAndTheSleepTimer() {
        val menu = render(source, speed = 1.5f, sleep = SleepTimer.State(SleepTime.MINUTES_30, minutesLeft = 12))
        assertEquals(
            listOf("1.5×", "30 minutesPauses in 12 min"),
            menu.querySelectorAll(":not([aria-label=Quality]) > [aria-checked=true]").asList().map { it.textContent },
        )
        menu.querySelectorAll("[aria-label=Speed] button").asList().forEach { (it as HTMLElement).click() }
        assertEquals(PLAYBACK_SPEEDS.map { it.first }, chosenSpeeds)
        menu.querySelectorAll("[aria-label='Sleep timer'] button").asList().forEach { (it as HTMLElement).click() }
        assertEquals(listOf(null) + SleepTime.entries, chosenSleepTimes)
    }

    @Test
    fun hidesTracksThatAreUnknown() {
        assertEquals(null, render(source).querySelector("[aria-label=Audio]"))
    }

    @Test
    fun hidesTheQualityForOlderServers() {
        assertEquals(null, render(source.copy(qualities = emptyList())).querySelector("[aria-label=Quality]"))
    }

    @Test
    fun findsSubtitlesOnlyWithThePermission() {
        val tracks = PlayerTracks.State(subtitles = listOf(SubtitleTrack("one", "subrip", "eng")))

        fun buttons(tracks: PlayerTracks.State) =
            render(source, tracks).querySelectorAll("[aria-label=Subtitles] button").asList().map { it as HTMLElement }
        assertEquals(listOf("Off", "English"), buttons(tracks).map { it.textContent })
        val find = buttons(tracks.copy(canFindSubtitles = true)).last()
        assertEquals("Find subtitles…", find.textContent)
        assertEquals(null, find.getAttribute("role"))
        find.click()
        assertEquals(1, finds)
    }
}
