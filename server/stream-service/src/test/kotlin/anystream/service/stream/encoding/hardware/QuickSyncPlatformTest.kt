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
package anystream.service.stream.encoding.hardware

import anystream.models.DynamicRange
import anystream.models.HardwareStep.DECODE
import anystream.models.HardwareStep.ENCODE
import anystream.models.HardwareStep.SCALE
import anystream.models.HardwareStep.TONE_MAP
import anystream.models.VideoLimit
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.ToneMapper
import anystream.service.stream.encoding.VideoTarget
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import java.nio.file.Path

class QuickSyncPlatformTest :
    FunSpec({
        val dir = tempdir().toPath()
        val hd = VideoLimit(1280, 720, 60)
        val film = createJob("hevc", 3840, 2160, bitDepth = 10, range = DynamicRange.HDR10, limit = hd, directory = dir)
        val kept = createJob("hevc", bitDepth = 10, range = DynamicRange.HDR10, target = VideoTarget.HEVC_HDR10, limit = hd)
        val subtitle = ImageSubtitle(2, FrameSize(1920, 1080))

        fun VideoPipeline.filters() = videoFilters + encoderFilters

        context("Linux") {
            val linux = QuickSyncLinuxPlatform({ emptyList() }, kernel = "6.8.0-45-generic")
            val node = RenderNode(Path.of("/dev/dri/renderD128"), INTEL)
            val card = node.toDevice("qsv", "Quick Sync")
            val open = listOf("-init_hw_device", "vaapi=va:/dev/dri/renderD128,driver=iHD", "-filter_hw_device", "va") +
                listOf("-init_hw_device", "qsv=qs@va")
            val decoder = listOf("-hwaccel", "vaapi", "-hwaccel_device", "va", "-hwaccel_output_format", "vaapi")
            val toEncoder = listOf("hwmap=derive_device=qsv", "format=qsv")

            test("only cards of Intel are used") {
                val nodes = listOf(node, RenderNode(Path.of("/dev/dri/renderD129"), AMD), RenderNode(Path.of("/dev/dri/renderD130"), null))
                val devices = QuickSyncLinuxPlatform({ nodes }).findDevices(DeviceRunner(emptyMap()))
                devices.map { it.id to it.isFound } shouldBe listOf("qsv-renderD128" to true, "qsv-renderD130" to false)
            }

            test("pictures are mapped from VAAPI to the encoder") {
                linux.plan(createJob(limit = hd), card).run {
                    inputArguments shouldBe open + decoder
                    filters() shouldBe listOf("scale_vaapi=w=1280:h=720:format=nv12") + toEncoder
                }
                linux.plan(createJob(), card).filters() shouldBe toEncoder
                linux.plan(film, card).run {
                    steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
                    filters().takeLast(2) shouldBe toEncoder
                }
                linux.plan(kept, card).filters() shouldBe
                    listOf(ToneMapper.KEEP_HDR10, "scale_vaapi=w=1280:h=720:format=p010le") + toEncoder
                linux.plan(createJob(subtitle = subtitle), card).run {
                    overlay?.filter shouldBe "overlay_vaapi=repeatlast=0"
                    encoderFilters shouldBe toEncoder
                }
            }

            test("pictures of the software go straight to the encoder") {
                linux.plan(createJob(limit = hd), card, steps = setOf(ENCODE)).run {
                    inputArguments shouldBe open
                    filters() shouldBe listOf("scale=1280:720", "format=nv12")
                }
            }

            test("the encoder isn't opened to only decode") {
                linux.deviceArguments(HardwareContext(card, JELLYFIN_BUILD), setOf(DECODE)) shouldBe open.take(4)
            }

            test("some versions of Linux need a workaround for OpenCL") {
                mapOf(
                    "5.17.9" to false,
                    "5.18.0-rc1" to true,
                    "6.0.17" to true,
                    "6.0.18" to false,
                    "6.1.0-13-amd64" to true,
                    "6.1.4" to false,
                    "6.12.63+deb13" to false,
                    "unknown" to false,
                ).forEach { (kernel, expected) ->
                    val platform = QuickSyncLinuxPlatform({ emptyList() }, kernel)
                    withClue(kernel) {
                        ("-async_depth" in platform.plan(film, card.copy(interfaces = setOf(OPENCL))).encoderArguments) shouldBe expected
                        platform.plan(film, card).encoderArguments shouldNotContain "-async_depth"
                    }
                }
            }
        }

        context("Windows") {
            val windows = QuickSyncWindowsPlatform()
            val card = HardwareDevice("qsv-56a0", "Intel(R) Arc(TM) A770 (Quick Sync)", card = "qsv-56a0", address = "1", maker = INTEL)
            val open = listOf("-init_hw_device", "d3d11va=dx:1", "-init_hw_device", "qsv=qs@dx", "-filter_hw_device", "qs")
            val decoder = listOf("-hwaccel", "qsv", "-hwaccel_device", "qs", "-hwaccel_output_format", "qsv")

            test("cards are found by their number") {
                val runner = DeviceRunner(
                    mapOf(
                        "d3d11va=dx:0 -init_hw_device qsv=qs@dx -init_hw_device opencl" to "",
                        "d3d11va=dx:0 -f" to "[AVHWDeviceContext @ 0x1] Using device 8086:a780 (Intel(R) UHD Graphics 770).\n",
                        "d3d11va=dx:1 -f" to "[AVHWDeviceContext @ 0x1] Using device 10de:2684 (NVIDIA GeForce RTX 4090).\n",
                        "d3d11va=dx:2 -f" to "[AVHWDeviceContext @ 0x1] Using device 8086:56a0 (Intel(R) Arc(TM) A770 Graphics).\n",
                        "d3d11va=dx:3 -f" to "[AVHWDeviceContext @ 0x1] Using device 8086:56a0 (Intel(R) Arc(TM) A770 Graphics).\n",
                        // The default one, which ffmpeg doesn't name.
                        "d3d11va=dx:4 -f" to "Input #0\n",
                    ),
                )
                val devices = windows.findDevices(runner)
                devices.map { it.id to it.address } shouldBe listOf("qsv-a780" to "0", "qsv-56a0" to "2", "qsv-56a0-2" to "3")
                devices.first().name shouldBe "Intel(R) UHD Graphics 770 (Quick Sync)"
                devices.map { it.interfaces } shouldBe listOf(setOf(OPENCL), emptySet(), emptySet())
            }

            test("everything is done with Quick Sync") {
                windows.plan(createJob(limit = hd), card).run {
                    inputArguments shouldBe open + decoder
                    filters() shouldBe listOf("vpp_qsv=w=1280:h=720:format=nv12")
                }
                windows.plan(createJob("mpeg2video", isInterlaced = true), card).filters() shouldBe
                    listOf("vpp_qsv=deinterlace=advanced:rate=frame")
                windows.plan(kept, card).run {
                    filters() shouldBe listOf(ToneMapper.KEEP_HDR10, "vpp_qsv=w=1280:h=720:format=p010le")
                    encoderArguments shouldContainInOrder listOf("-forced_idr", "1", "-tier", "main")
                }
                windows.plan(createJob(subtitle = subtitle), card).overlay shouldBe
                    HardwareOverlay(listOf("format=bgra", "hwupload=extra_hw_frames=64"), "overlay_qsv=repeatlast=0")
                // It loses pictures while there is no subtitle.
                windows.plan(createJob(subtitle = subtitle), card, ORIGINAL_BUILD).run {
                    overlay shouldBe null
                    steps shouldBe setOf(DECODE, ENCODE)
                    inputArguments shouldBe open + listOf("-hwaccel", "d3d11va", "-hwaccel_device", "dx")
                }
            }

            test("HDR is converted with OpenCL or the video processor") {
                val scale = listOf(ToneMapper.KEEP_HDR10, "vpp_qsv=w=1280:h=720:format=p010le")
                windows.plan(film, card).filters() shouldBe scale +
                    listOf("vpp_qsv=procamp=1:brightness=16:async_depth=2", "vpp_qsv=tonemap=1:format=nv12:async_depth=2") +
                    ToneMapper.REMOVE_HDR_METADATA
                windows.plan(film, card.copy(interfaces = setOf(OPENCL))).filters() shouldBe scale +
                    listOf("hwmap=derive_device=opencl:mode=read", OPENCL_HDR10) +
                    listOf("hwmap=derive_device=qsv:mode=write:reverse=1", "format=qsv") + ToneMapper.REMOVE_HDR_METADATA
                // It does nothing without an error when the file has no metadata.
                windows.plan(film, card, ORIGINAL_BUILD).steps shouldNotContain TONE_MAP
                val dolbyVision = createJob("hevc", bitDepth = 10, range = DynamicRange.DOLBY_VISION, directory = dir)
                windows.plan(dolbyVision, card.copy(interfaces = setOf(OPENCL))).steps shouldBe setOf(ENCODE)
            }

            test("pictures that are copied come from a decoder that software can replace") {
                windows.plan(film, card, steps = setOf(DECODE, ENCODE)).inputArguments shouldBe
                    open + listOf("-hwaccel", "d3d11va", "-hwaccel_device", "dx")
            }

            test("pictures of the software are moved to the card once") {
                windows.plan(createJob("vp8", limit = hd), card, isLowPower = true).run {
                    filters() shouldBe listOf("format=nv12", "hwupload=extra_hw_frames=64", "vpp_qsv=w=1280:h=720:format=nv12")
                    encoderArguments shouldContain "-low_power"
                }
            }
        }
    })
