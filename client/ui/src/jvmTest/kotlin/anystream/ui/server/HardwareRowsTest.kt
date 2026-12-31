/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.server

import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareStatus
import anystream.presentation.server.HardwareModel
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain

class HardwareRowsTest :
    FunSpec({
        val device = HardwareDeviceStatus(
            id = "qsv",
            name = "Intel (Quick Sync)",
            driver = null,
            isWorking = true,
            encoders = listOf("h264_qsv", "hevc_qsv"),
            decoders = listOf("h264", "h264 interlaced", "hevc", "hevc 10 bit", "vp9", "mpeg2video", "vc1"),
            steps = emptySet(),
            problems = mapOf("Decode h264 10 bit" to "Unsupported format"),
            running = 0,
            maxConversions = null,
            load = null,
            isIntegrated = true,
        )
        val hardware = HardwareStatus(
            isEnabled = true,
            isDetecting = false,
            ffmpegVersion = "8",
            devices = listOf(device),
            failures = emptyList(),
            efficientCodecsEnabled = false,
            enabledDecoders = setOf("h264", "hevc", "mpeg2video", "vc1"),
        )

        test("a narrow screen shows supported formats even when disabled") {
            ScreenFixture(
                width = 340,
                height = 720,
                isTelevision = false,
                hasTabs = false,
                screens = mapOf("hardware" to { HardwareRows(HardwareModel(hardware)) }),
            ).use { screen ->
                screen.names shouldContain "Disabled"
                screen.names shouldContain "Unsupported"
                screen.names shouldContain "8 and 10 bit"
                screen.names shouldContain "Hardware decoding is off for VP9."
                screen.click("Check details (1)")
                screen.names shouldContain "H.264 10-bit decoding"
                screen.names shouldContain "Unsupported format"
                screen.click("Close")
            }
        }
    })
