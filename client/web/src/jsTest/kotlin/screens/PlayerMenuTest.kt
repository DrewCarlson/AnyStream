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
import anystream.models.AudioTrack
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.PlaybackLimits
import anystream.models.PlaybackSource
import anystream.models.SubtitleTrack
import anystream.models.VideoQuality
import anystream.presentation.player.BURNED_SUBTITLES
import anystream.presentation.player.PLAYBACK_SPEEDS
import anystream.presentation.player.REMEMBERED_TRACKS_NOTE
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import kotlinx.browser.document
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.Element
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PlayerMenuTest {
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
    private val chosenDelays = mutableListOf<Duration>()
    private val chosenSpeeds = mutableListOf<Float>()
    private val chosenSleepTimes = mutableListOf<SleepTime?>()
    private val chosenChapters = mutableListOf<MediaMarker>()
    private val openedMenus = mutableListOf<PlayerMenu>()
    private var keysShown = 0
    private var problems = 0
    private var canCopyLink = false
    private var copies = 0

    private fun render(
        menu: PlayerMenu,
        source: PlaybackSource = this.source,
        tracks: PlayerTracks.State = PlayerTracks.State(),
        isNightModeOn: Boolean? = null,
        speed: Float = 1f,
        sleep: SleepTimer.State? = null,
        chapters: List<MediaMarker> = emptyList(),
    ): Element {
        val root = document.createElement("div")
        renderComposable(root) {
            PlayerMenuPanel(
                menu = menu,
                onMenuChange = { openedMenus += it },
                tracks = tracks,
                quality = QualityState(source),
                isNightModeOn = isNightModeOn,
                speed = speed,
                sleep = sleep,
                chapters = chapters,
                currentChapter = chapters.firstOrNull(),
                onSelectAudio = {},
                onSelectSubtitles = { chosenSubtitles += it },
                onSelectQuality = { chosen += it },
                onSelectAutomaticQuality = { automaticChoices += 1 },
                onNightModeChange = { nightModes += it },
                onSubtitleDelayChange = { chosenDelays += it },
                onSelectSpeed = { chosenSpeeds += it },
                onSelectSleep = { chosenSleepTimes += it },
                onSelectChapter = { chosenChapters += it },
                onFindSubtitles = { finds++ },
                onShowKeys = { keysShown++ },
                onReportProblem = { problems++ },
                onCopyLink = if (canCopyLink) ({ copies++ }) else null,
            )
        }
        return root
    }

    private fun Element.qualities(selector: String = "[role=radio]") =
        querySelectorAll("[aria-label=Quality] $selector").asList().map { it as HTMLElement }

    @Test
    fun offersTheOriginalAndTheQualitiesOfTheFile() {
        val radios = render(PlayerMenu.QUALITY, source).qualities()
        assertEquals(listOf("Original4K · 60 Mbps", "1080p · 8 Mbps", "720p · 3 Mbps"), radios.map { it.textContent })
        radios.forEach { it.click() }
        assertEquals(listOf(null, fullHd, hd), chosen)
    }

    @Test
    fun explainsWhyTheOriginalCannotBeChosen() {
        val limits = PlaybackLimits(maxBitrate = 8_000_000)
        val limited = render(PlayerMenu.QUALITY, source.copy(quality = fullHd, limits = limits))
        assertEquals(listOf("1080p · 8 Mbps", "720p · 3 Mbps"), limited.qualities().map { it.textContent })
        assertEquals("1080p · 8 Mbps", limited.qualities("[aria-checked=true]").single().textContent)
        assertEquals("Your account is limited to 8 Mbps, so original quality isn't available.", limited.note())

        val unconverted = render(PlayerMenu.QUALITY, source.copy(qualities = emptyList(), limits = PlaybackLimits(allowsEncoding = false)))
        assertEquals(listOf("Original4K · 60 Mbps"), unconverted.qualities().map { it.textContent })
        assertEquals("Your account can only play original quality.", unconverted.note())
        assertEquals(null, render(PlayerMenu.QUALITY, source).note())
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
        assertEquals("720p · 3 Mbps", render(PlayerMenu.QUALITY, source.copy(quality = hd)).qualities(selector).single().textContent)
        assertEquals("Original", render(PlayerMenu.QUALITY, source.copy(originalQuality = null)).qualities(selector).single().textContent)
    }

    @Test
    fun offersAutomaticQualityUpToTheMaximum() {
        val adaptive = source.copy(canAdaptQuality = true, quality = hd)
        val radios = render(PlayerMenu.QUALITY, adaptive).qualities()
        assertEquals("AutomaticAdapts to your connection, up to 720p · 3 Mbps", radios.first().textContent)
        assertEquals(listOf("false", "false", "false", "true"), radios.map { it.getAttribute("aria-checked") })
        radios.first().click()
        assertEquals(1, automaticChoices)

        val checked = render(PlayerMenu.QUALITY, adaptive.copy(adaptsQuality = true)).qualities("[aria-checked=true]")
        assertEquals(radios.first().textContent, checked.single().textContent)
    }

    @Test
    fun offersImageSubtitlesThatTheServerCanDraw() {
        val tracks = PlayerTracks.State(subtitles = listOf(SubtitleTrack("image", "hdmv_pgs_subtitle", "eng", isImage = true)))

        fun imageButton(tracks: PlayerTracks.State) =
            render(PlayerMenu.TRACKS, tracks = tracks).querySelectorAll("[aria-label=Subtitles] [role=radio]").item(1) as HTMLButtonElement

        val unsupported = imageButton(tracks)
        unsupported.click()
        assertEquals(true, unsupported.disabled)
        assertEquals("EnglishImage-based subtitles aren't supported yet", unsupported.textContent)

        val supported = imageButton(tracks.copy(canBurnSubtitles = true))
        supported.click()
        assertEquals("English", supported.textContent)
        assertEquals(listOf<String?>("image"), chosenSubtitles)
    }

    @Test
    fun movesTextSubtitles() {
        val tracks = PlayerTracks.State(
            subtitles = listOf(
                SubtitleTrack("text", "subrip", "eng", url = "url"),
                SubtitleTrack("image", "hdmv_pgs_subtitle", "eng", isImage = true),
            ),
            canBurnSubtitles = true,
            subtitleDelay = 300.milliseconds,
        )

        fun timing(track: String?) =
            render(PlayerMenu.TRACKS, tracks = tracks.copy(subtitleTrack = track))
                .querySelector("[aria-label='Subtitle timing']")

        val menu = timing("text")!!
        assertContains(menu.textContent.orEmpty(), "0.3 s later")
        menu.querySelectorAll("button").asList().forEach { (it as HTMLElement).click() }
        assertEquals(listOf(ZERO, (-700).milliseconds, 200.milliseconds, 400.milliseconds, 1.3.seconds), chosenDelays)

        assertEquals(null, timing(null))
        assertEquals(null, timing("image"))
        assertContains(render(PlayerMenu.TRACKS, tracks = tracks.copy(subtitleTrack = "image")).textContent.orEmpty(), BURNED_SUBTITLES)
    }

    @Test
    fun turnsNightModeOnAndOff() {
        fun checkbox(isOn: Boolean?) = render(PlayerMenu.SETTINGS, isNightModeOn = isOn).querySelector("[role=checkbox]") as HTMLElement?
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
        fun buttons(menu: PlayerMenu) =
            render(menu, speed = 1.5f, sleep = SleepTimer.State(SleepTime.MINUTES_30, minutesLeft = 12))
                .querySelectorAll("[role=radio]")
                .asList()
                .map { it as HTMLElement }

        fun List<HTMLElement>.checked() = single { it.getAttribute("aria-checked") == "true" }.textContent

        val speeds = buttons(PlayerMenu.SPEED)
        assertEquals("1.5×", speeds.checked())
        speeds.forEach { it.click() }
        assertEquals(PLAYBACK_SPEEDS.map { it.first }, chosenSpeeds)

        val times = buttons(PlayerMenu.SLEEP)
        assertEquals("30 minutesPauses in 12 min", times.checked())
        times.forEach { it.click() }
        assertEquals(listOf(null) + SleepTime.entries, chosenSleepTimes)
    }

    @Test
    fun onlyTitlesWithAPageHaveALinkToTheMoment() {
        fun button() = render(PlayerMenu.SETTINGS).querySelectorAll("button").asList().find { it.textContent == "Copy link to this moment" }
        assertEquals(null, button())
        canCopyLink = true
        (button() as HTMLElement).click()
        assertEquals(1, copies)
    }

    @Test
    fun tellsThatTheChoiceOfTracksIsRemembered() {
        val single = PlayerTracks.State(audio = listOf(AudioTrack(0, "aac")))
        val tracks = PlayerTracks.State(audio = listOf(AudioTrack(0, "aac"), AudioTrack(1, "ac3")))
        assertFalse(REMEMBERED_TRACKS_NOTE in render(PlayerMenu.TRACKS, tracks = single).textContent.orEmpty())
        assertContains(render(PlayerMenu.TRACKS, tracks = tracks).textContent.orEmpty(), REMEMBERED_TRACKS_NOTE)
    }

    @Test
    fun theSettingsLeadToEverythingElse() {
        val chapters = listOf(
            MediaMarker(MediaMarkerType.CHAPTER, ZERO, 60.seconds, title = "Start"),
            MediaMarker(MediaMarkerType.CHAPTER, 60.seconds, 90.seconds),
        )
        val tracks = PlayerTracks.State(subtitles = listOf(SubtitleTrack("one", "subrip", "eng")), subtitleTrack = "one")
        val buttons = render(PlayerMenu.SETTINGS, tracks = tracks, chapters = chapters)
            .querySelectorAll("button")
            .asList()
            .map { it as HTMLElement }
        assertEquals(
            listOf(
                "Audio and subtitlesEnglish",
                "QualityOriginal",
                "Speed" + PLAYBACK_SPEEDS.first { it.first == 1f }.second,
                "ChaptersStart",
                "Sleep timerOff",
                "Keyboard shortcuts",
                "Report a problem",
            ),
            buttons.map { it.textContent },
        )
        buttons.forEach { it.click() }
        assertEquals(PlayerMenu.entries - PlayerMenu.SETTINGS, openedMenus)
        assertEquals(1, keysShown)
        assertEquals(1, problems)

        val radios = render(PlayerMenu.CHAPTERS, chapters = chapters).querySelectorAll("[role=radio]").asList()
        assertEquals(listOf("Start0:00", "Chapter 21:00"), radios.map { it.textContent })
        (radios.last() as HTMLElement).click()
        assertEquals(chapters.takeLast(1), chosenChapters)
    }

    @Test
    fun thePagesLeadBackToTheSettings() {
        val button = render(PlayerMenu.SPEED).querySelector("[aria-label='Back to settings']") as HTMLElement
        button.click()
        assertEquals(listOf(PlayerMenu.SETTINGS), openedMenus)
    }

    @Test
    fun hidesTracksThatAreUnknown() {
        assertEquals(null, render(PlayerMenu.TRACKS).querySelector("[aria-label=Audio]"))
    }

    @Test
    fun hidesTheQualityForOlderServers() {
        assertEquals(null, render(PlayerMenu.QUALITY, source.copy(qualities = emptyList())).querySelector("[aria-label=Quality]"))
        val settings = render(PlayerMenu.SETTINGS, source.copy(qualities = emptyList()))
        assertFalse("Quality" in settings.textContent.orEmpty())
    }

    @Test
    fun findsSubtitlesOnlyWithThePermission() {
        val tracks = PlayerTracks.State(subtitles = listOf(SubtitleTrack("one", "subrip", "eng")))

        fun buttons(tracks: PlayerTracks.State) =
            render(PlayerMenu.TRACKS, tracks = tracks).querySelectorAll("[aria-label=Subtitles] button").asList().map { it as HTMLElement }
        assertEquals(listOf("Off", "English"), buttons(tracks).map { it.textContent })
        val find = buttons(tracks.copy(canFindSubtitles = true)).last()
        assertEquals("Find subtitles…", find.textContent)
        assertEquals(null, find.getAttribute("role"))
        find.click()
        assertEquals(1, finds)
    }

    @Test
    fun findsSubtitlesForAVideoWithoutTracks() {
        val buttons = render(PlayerMenu.TRACKS, tracks = PlayerTracks.State(canFindSubtitles = true))
            .querySelectorAll("button")
            .asList()
            .map { it as HTMLElement }
        buttons.single { it.textContent == "Find subtitles…" }.click()
        assertEquals(1, finds)
        assertContains(render(PlayerMenu.TRACKS).textContent.orEmpty(), "This video has no audio or subtitle options.")
    }
}
