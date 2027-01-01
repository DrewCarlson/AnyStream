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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.HardwareStep
import anystream.models.Permission
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareFailure
import anystream.models.api.HardwareStatus
import anystream.presentation.server.CodecRow
import anystream.presentation.server.CodecState
import anystream.presentation.server.codecNotes
import anystream.presentation.server.codecRows
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.HTMLTextAreaElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Clock

private const val PATH = "/api/admin/hardware"

class HardwareCardsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null
    private val card = device(
        name = "NVIDIA card",
        isIntegrated = false,
        encoders = listOf("h264_nvenc", "hevc_nvenc"),
        decoders = listOf("h264", "h264 interlaced", "hevc", "hevc 10 bit", "vp9 10 bit"),
        steps = setOf(HardwareStep.DECODE, HardwareStep.SCALE, HardwareStep.ENCODE),
        problems = mapOf("Draw subtitles" to "No such filter", "Decode h264 10 bit" to "line one\nline two"),
    )
    private val broken = device(name = "Intel chip", isIntegrated = true, isWorking = false, hint = "The server may not use it.")

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun device(
        name: String,
        isIntegrated: Boolean? = null,
        encoders: List<String> = emptyList(),
        decoders: List<String> = emptyList(),
        steps: Set<HardwareStep> = emptySet(),
        problems: Map<String, String> = emptyMap(),
        isWorking: Boolean = true,
        hint: String? = null,
    ) = HardwareDeviceStatus(
        id = name,
        isIntegrated = isIntegrated,
        name = name,
        driver = null,
        isWorking = isWorking,
        encoders = encoders,
        decoders = decoders,
        steps = steps,
        problems = problems,
        running = 2,
        maxConversions = 8,
        load = 0.25f,
        hint = hint,
    )

    private fun status(
        devices: List<HardwareDeviceStatus> = listOf(card, broken),
        isEnabled: Boolean = true,
        isDetecting: Boolean = false,
        ffmpegVersion: String? = "8.1",
        efficient: Boolean = true,
        decoders: Set<String> = setOf("h264", "hevc", "vp9"),
    ) = HardwareStatus(
        isEnabled = isEnabled,
        isDetecting = isDetecting,
        efficientCodecsEnabled = efficient,
        enabledDecoders = decoders,
        ffmpegVersion = ffmpegVersion,
        devices = devices,
        failures = listOf(failure(setOf(HardwareStep.TONE_MAP))),
    )

    private fun failure(avoided: Set<HardwareStep>) =
        HardwareFailure(Clock.System.now(), card.id, "film.mkv", card.steps, avoided, "tonemap failed")

    private fun check(block: suspend () -> Unit): TestResult =
        runTest {
            server.session.writePermissions(setOf(Permission.ConfigureSystem))
            server.bodies[PATH] = json.encodeToString(status(efficient = false))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { HardwareCards() } }
            waitUntil { "film.mkv" in text() }
            block()
        }

    private fun text() = root.textContent.orEmpty()

    private fun button(text: String) = root.all("button").first { it.textContent == text } as HTMLButtonElement

    @Test
    fun devicesTellWhatTheyDo() =
        check {
            assertContains(text(), "Transcoding 2 videos of 8 max · 25% busy")
            assertContains(text(), "HEVC encoding requires “Use efficient codecs”.")
            assertEquals(1, root.all(".bi-cpu").size)
            assertEquals(1, root.all(".bi-gpu-card").size)
            assertContains(text(), "Video engine built into the processor")
            assertContains(text(), "Graphics card")
            assertContains(text(), "Also handles: Scaling")
            assertContains(text(), "Handled by the CPU: Deinterlacing, tone mapping, subtitles")
            assertContains(text(), "The server may not use it.")
            assertContains(text(), "Turned off for now: Tone mapping")
            assertFalse("No such filter" in text())
            button("Check details (2)").click()
            waitUntil { root.querySelector("dialog textarea") != null }
            val output = root.querySelector("dialog textarea") as HTMLTextAreaElement
            assertEquals("No such filter", output.value)
            assertContains(text(), "Draw subtitles")
            val select = root.querySelector("dialog select") as HTMLSelectElement
            select.selectedIndex = 1
            select.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { (root.querySelector("dialog textarea") as? HTMLTextAreaElement)?.value == "line one\nline two" }
            button("Close").click()
            waitUntil { root.querySelector("dialog") == null }
            button("Check details (2)").click()
            waitUntil { (root.querySelector("dialog textarea") as? HTMLTextAreaElement)?.value == "No such filter" }
        }

    @Test
    fun theHardwareIsCheckedAgain() =
        check {
            server.results["$PATH/detect"] = json.encodeToString(status(isDetecting = true))
            server.bodies[PATH] = json.encodeToString(status(isDetecting = true))
            button("Check again").click()
            waitUntil { "Checking…" in text() }
            assertContains(server.requests, "POST $PATH/detect")
            assertContains(text(), "Checking your hardware")
        }

    @Test
    fun theServerConfigurationIsNotBlamedWhileTheSettingIsUnknown() =
        runTest {
            server.session.writePermissions(setOf(Permission.ConfigureSystem))
            server.bodies[PATH] = json.encodeToString(status(isEnabled = false))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { HardwareCards() } }
            waitUntil { "Hardware acceleration is off" in text() && "GET /api/settings/hardware.enabled" in server.requests }
            assertContains(text(), "Hardware acceleration is off. Your CPU transcodes all videos.")
            assertFalse("server configuration" in text())
        }

    @Test
    fun formatsAreListedByCodec() {
        assertEquals(
            listOf(
                CodecRow("H.264", "8 bit, interlaced", CodecState.ENABLED, CodecState.ENABLED),
                CodecRow("HEVC", "8 and 10 bit", CodecState.ENABLED, CodecState.ENABLED),
                CodecRow("VP9", "10 bit", CodecState.ENABLED, CodecState.UNSUPPORTED),
            ),
            status().codecRows(card),
        )
    }

    @Test
    fun disabledCodecsKeepTheirCapabilities() {
        val hardware = status(efficient = false, decoders = setOf("h264"))
        val rows = hardware.codecRows(card)
        assertEquals(CodecRow("HEVC", "8 and 10 bit", CodecState.DISABLED, CodecState.DISABLED), rows[1])
        assertEquals(CodecState.UNSUPPORTED, rows[2].encoding)
        assertContains(hardware.codecNotes(rows).first(), "Use efficient codecs")
        assertEquals(CodecState.CHECKING, status(isDetecting = true).codecRows(card).first().encoding)
    }

    @Test
    fun theSummaryTellsWhyTheCpuTranscodes() {
        assertEquals(null, status().summary(isTurnedOn = true))
        assertContains(status(devices = listOf(broken)).summary(isTurnedOn = true).orEmpty(), "No supported video accelerator found")
        assertContains(status(isEnabled = false).summary(isTurnedOn = true).orEmpty(), "server configuration")
        assertContains(status(isEnabled = false).summary(isTurnedOn = false).orEmpty(), "Hardware acceleration is off.")
        assertContains(status(ffmpegVersion = null).summary(isTurnedOn = true).orEmpty(), "FFmpeg didn't start")
        assertEquals("The hardware was transcoding too many videos", failure(emptySet()).consequence())
    }
}
