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
import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SettingView
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLInputElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Clock

private const val PATH = "/api/admin/hardware"

class HardwareSectionTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null
    private val card = device(
        name = "NVIDIA card",
        encoders = listOf("h264_nvenc", "hevc_nvenc"),
        decoders = listOf("h264", "h264 interlaced", "hevc", "hevc 10 bit", "vp9 10 bit"),
        steps = setOf(HardwareStep.DECODE, HardwareStep.SCALE, HardwareStep.ENCODE),
        problems = mapOf("Draw subtitles" to "No such filter"),
    )
    private val broken = device(name = "Intel card", isWorking = false, hint = "The server may not use it.")

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun device(
        name: String,
        encoders: List<String> = emptyList(),
        decoders: List<String> = emptyList(),
        steps: Set<HardwareStep> = emptySet(),
        problems: Map<String, String> = emptyMap(),
        isWorking: Boolean = true,
        hint: String? = null,
    ) = HardwareDeviceStatus(
        id = name,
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
    ) = HardwareStatus(
        isEnabled = isEnabled,
        isDetecting = isDetecting,
        ffmpegVersion = ffmpegVersion,
        devices = devices,
        failures = listOf(failure(setOf(HardwareStep.TONE_MAP))),
    )

    private fun failure(avoided: Set<HardwareStep>) =
        HardwareFailure(Clock.System.now(), card.id, "film.mkv", card.steps, avoided, "tonemap failed")

    private fun check(block: suspend () -> Unit): TestResult =
        runTest {
            server.session.writePermissions(setOf(Permission.ConfigureSystem))
            server.bodies[PATH] = json.encodeToString(status())
            mapOf(
                "enabled" to "true",
                "preferred_device" to "",
                "max_conversions" to "0",
                "tone_mapping" to "true",
                "decoded_codecs" to "all",
                "low_power" to "auto",
            ).forEach { (key, value) ->
                server.bodies["/api/settings/hardware.$key"] =
                    json.encodeToString(SettingView("hardware.$key", value, "", "", "", "", "", "", null, 0))
            }
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { HardwareSection() } }
            waitUntil { "film.mkv" in text() && "Use the graphics hardware" in text() }
            block()
        }

    private fun text() = root.textContent.orEmpty()

    private fun button(text: String) = root.all("button").first { it.textContent == text } as HTMLButtonElement

    @Test
    fun devicesTellWhatTheyDo() =
        check {
            assertContains(text(), "Converts 2 videos of at most 8 · 25% busy")
            assertContains(text(), "Also does: scaling")
            assertContains(text(), "Left to the processor: deinterlacing, HDR to SDR, drawing subtitles")
            assertContains(text(), "The server may not use it.")
            assertContains(text(), "Not done by this hardware for now: HDR to SDR")
            assertFalse("No such filter" in text())
            button("What doesn't work (1)").click()
            waitUntil { "No such filter" in text() }
            assertContains(text(), "No such filter")
        }

    @Test
    fun theHardwareIsCheckedAgain() =
        check {
            server.results["$PATH/detect"] = json.encodeToString(status(isDetecting = true))
            server.bodies[PATH] = json.encodeToString(status(isDetecting = true))
            button("Check again").click()
            waitUntil { "Checking…" in text() }
            assertContains(server.requests, "POST $PATH/detect")
            assertContains(text(), "Finding out what the hardware can do")
        }

    @Test
    fun aFormatIsTurnedOff() =
        check {
            val hevc = root.all("label").first { it.textContent.orEmpty().startsWith("HEVC") }
            (hevc.all("input").single() as HTMLInputElement).click()
            waitUntil { server.changes.isNotEmpty() }
            assertEquals(
                SettingUpdateRequest("h264,av1,vp9,mpeg2video,vc1"),
                json.decodeFromString<SettingUpdateRequest>(server.changes.single()),
            )
        }

    @Test
    fun formatsAreListedByCodec() {
        assertEquals(
            listOf(
                CodecRow("H.264", "8 bit, interlaced", isEncoded = true),
                CodecRow("HEVC", "8 and 10 bit", isEncoded = true),
                CodecRow("VP9", "10 bit", isEncoded = false),
            ),
            card.codecRows(),
        )
    }

    @Test
    fun theChosenFormatsAreStored() {
        assertEquals("all", formatCodecs(parseCodecs("all")))
        assertEquals("h264,av1", formatCodecs(parseCodecs("AV1, h264")))
        assertEquals("", formatCodecs(parseCodecs("")))
    }

    @Test
    fun theSummaryTellsWhyTheProcessorConverts() {
        assertEquals(null, status().summary(isTurnedOn = true))
        assertContains(status(devices = listOf(broken)).summary(isTurnedOn = true).orEmpty(), "no hardware was found")
        assertContains(status(isEnabled = false).summary(isTurnedOn = true).orEmpty(), "configuration of the server")
        assertContains(status(isEnabled = false).summary(isTurnedOn = false).orEmpty(), "turned off below")
        assertContains(status(ffmpegVersion = null).summary(isTurnedOn = true).orEmpty(), "FFmpeg can't be started")
        assertEquals("The hardware had too many videos at once", failure(emptySet()).consequence())
    }
}
