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
package anystream.presentation.server

import anystream.client.json
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareStatus
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

private const val HARDWARE = "/api/admin/hardware"

class HardwarePresentationTest :
    FunSpec({
        test("the hardware is checked again until the server is done") {
            val device = HardwareDeviceStatus(
                id = "gpu",
                name = "Graphics card",
                driver = null,
                isWorking = true,
                encoders = listOf("h264_nvenc", "hevc_nvenc"),
                decoders = emptyList(),
                steps = emptySet(),
                problems = emptyMap(),
                running = 1,
                maxConversions = 3,
                load = .4f,
            )

            fun status(isDetecting: Boolean) =
                json.encodeToString(HardwareStatus(isEnabled = true, isDetecting, "8.0", listOf(device), failures = emptyList()))
            val server = FakeServer()
            server.bodies[HARDWARE] = { status(isDetecting = false) }
            server.bodies["$HARDWARE/detect"] = { status(isDetecting = true) }
            val client = server.client()
            present({ hardware(client) }) { models ->
                val loaded = models.awaitModel<HardwareModel> { it.hardware != null }
                loaded.hardware.shouldNotBeNull().run {
                    summary.shouldBeNull()
                    codecRows(devices.single()).last().encoding shouldBe CodecState.SUPPORTED
                    devices.single().acceleratorLabel shouldBe "Video accelerator"
                    devices.single().summary shouldBe "Transcoding 1 video of 3 max · 40% busy"
                }
                loaded.onCheckAgain()
                models.awaitModel<HardwareModel> { it.hardware?.isDetecting == true }
                // It asks until the server is done.
                models.awaitModel<HardwareModel> { it.hardware?.isDetecting == false }
            }
        }

        test("what the server can't tell is loaded again") {
            val server = FakeServer()
            val client = server.client()
            present({ hardware(client) }) { models ->
                val failed = models.awaitModel<HardwareModel> { it.hasFailed }
                failed.hardware.shouldBeNull()
                server.bodies[HARDWARE] = { json.encodeToString(HardwareStatus(false, false, "8.0", emptyList(), emptyList())) }
                failed.onRetry()
                models.awaitModel<HardwareModel> { it.hardware != null && !it.hasFailed }
            }
        }
    })
