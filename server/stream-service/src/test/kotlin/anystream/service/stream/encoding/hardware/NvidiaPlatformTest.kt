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
import anystream.models.HardwareStep
import anystream.models.HardwareStep.DECODE
import anystream.models.HardwareStep.DEINTERLACE
import anystream.models.HardwareStep.ENCODE
import anystream.models.HardwareStep.OVERLAY
import anystream.models.HardwareStep.SCALE
import anystream.models.HardwareStep.TONE_MAP
import anystream.models.VideoLimit
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.ToneMapper
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe

private val STOCK_FILTERS = setOf("scale_cuda", "bwdif_cuda", "yadif_cuda", "overlay_cuda")
private val STOCK = FFmpegBuild("8.0", filters = STOCK_FILTERS)
private val JELLYFIN = FFmpegBuild(
    version = "8.1.3-Jellyfin",
    filters = STOCK_FILTERS + "tonemap_cuda",
    filterHelp = mapOf("overlay_cuda" to "overlay_cuda AVOptions:\n   alpha_format      <int>        ..FV....... alpha format\n"),
)

private val DEVICE_ARGUMENTS = listOf("-init_hw_device", "cuda=cu:1", "-filter_hw_device", "cu")
private val DECODER_ARGUMENTS =
    listOf("-hwaccel", "cuda", "-hwaccel_device", "cu", "-hwaccel_output_format", "cuda", "-threads", "1")

private fun tonemap(curve: String) = "tonemap_cuda=format=nv12:p=bt709:t=bt709:m=bt709:r=tv:tonemap_mode=max:$curve"

private const val CARDS = """GPU-aaaa, 00000000:01:00.0, 570.86.16, NVIDIA GeForce GTX 1080
GPU-bbbb, 00000000:41:00.0, 570.86.16, NVIDIA GeForce RTX 4090
GPU-cccc, 00000000:42:00.0, 570.86.16, NVIDIA GeForce RTX 4090
"""

class NvidiaPlatformTest :
    FunSpec({
        val dir = tempdir().toPath()
        val hd = VideoLimit(1280, 720, 60)

        fun plan(
            job: VideoJob,
            build: FFmpegBuild = JELLYFIN,
            steps: Set<HardwareStep> = ALL_STEPS,
        ): VideoPipeline {
            val codecs = DECODED_CODECS.map { DecoderFormat(it) }
            val detected = createDetected(VideoEncoder.NVENC).copy(
                decoders = (codecs + codecs.map { it.copy(bitDepth = 10) } + codecs.map { it.copy(isInterlaced = true) }).toSet(),
                toneMappedRanges = DynamicRange.entries.toSet() - DynamicRange.SDR,
            )
            val context = HardwareContext(detected.device.copy(address = "1"), build)
            return planPipeline(job, UsableDevice(detected, NvidiaPlatform { null }, context, steps))
        }

        fun VideoPipeline.filters() = videoFilters + encoderFilters

        fun createHdr(
            range: DynamicRange,
            target: VideoTarget = VideoTarget.H264,
        ) = createJob("hevc", 3840, 2160, bitDepth = 10, range = range, target = target, limit = hd, directory = dir)

        test("every codec is decoded, scaled and encoded on the card") {
            DECODED_CODECS.forEach { codec ->
                withClue(codec) {
                    plan(createJob(codec, limit = hd)).run {
                        inputArguments shouldBe DEVICE_ARGUMENTS + DECODER_ARGUMENTS
                        filters() shouldBe listOf("scale_cuda=w=1280:h=720:format=nv12")
                        steps shouldBe setOf(DECODE, SCALE, ENCODE)
                    }
                }
            }
            plan(createJob("vp9", bitDepth = 10)).filters() shouldBe listOf("scale_cuda=w=1920:h=1080:format=nv12")
        }

        test("a file that the card can't decode is uploaded") {
            plan(createJob("mpeg4", limit = hd)).run {
                inputArguments shouldBe DEVICE_ARGUMENTS
                filters() shouldBe listOf("format=nv12", "hwupload", "scale_cuda=w=1280:h=720:format=nv12")
            }
        }

        test("large video is still decoded by the card when nothing else is") {
            val build = FFmpegBuild("8.0")
            plan(createJob("hevc", 3840, 2160, limit = hd), build).run {
                inputArguments shouldBe DEVICE_ARGUMENTS + listOf("-hwaccel", "cuda", "-hwaccel_device", "cu", "-threads", "4")
                filters() shouldBe listOf("scale=1280:720", "format=yuv420p")
                steps shouldBe setOf(DECODE, ENCODE)
            }
        }

        test("interlaced video is deinterlaced before anything else") {
            val job = createJob("mpeg2video", isInterlaced = true, limit = hd)
            plan(job).run {
                filters() shouldBe listOf("bwdif_cuda=mode=send_frame:deint=interlaced", "scale_cuda=w=1280:h=720:format=nv12")
                steps shouldBe setOf(DECODE, DEINTERLACE, SCALE, ENCODE)
            }
            plan(job, FFmpegBuild("6.0", filters = setOf("yadif_cuda", "scale_cuda"))).filters().first() shouldBe
                "yadif_cuda=mode=send_frame:deint=interlaced"
        }

        test("HDR is converted on the card after it was scaled") {
            val scale = "scale_cuda=w=1280:h=720:format=p010le"
            plan(createHdr(DynamicRange.HDR10)).run {
                filters() shouldBe listOf(ToneMapper.KEEP_HDR10, scale, tonemap("tonemap=mobius:peak=400:apply_dovi=0")) +
                    ToneMapper.REMOVE_HDR_METADATA
                steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
            }
            plan(createHdr(DynamicRange.HLG)).filters() shouldContainInOrder
                listOf(scale, tonemap("tonemap=reinhard:param=0.714:peak=29.1:apply_dovi=0"))
            // Its colors are only described by the metadata.
            plan(createHdr(DynamicRange.DOLBY_VISION)).filters() shouldBe
                listOf(ToneMapper.KEEP_HDR10, scale, tonemap("tonemap=mobius:peak=400")) + ToneMapper.REMOVE_HDR_METADATA
        }

        test("without the filter of Jellyfin, HDR is converted by the processor in the smaller size") {
            plan(createHdr(DynamicRange.HDR10), STOCK).run {
                filters() shouldBe listOf("setparams=colorspace=bt2020nc", "scale_cuda=w=1280:h=720:format=p010le", "hwdownload") +
                    "format=p010le" + ToneMapper.createFilters(DynamicRange.HDR10, dir) + "format=yuv420p"
                steps shouldBe setOf(DECODE, SCALE, ENCODE)
            }
            plan(createHdr(DynamicRange.DOLBY_VISION), STOCK).steps shouldBe setOf(ENCODE)
        }

        test("HDR10 stays HDR10 in HEVC") {
            plan(createHdr(DynamicRange.HDR10, VideoTarget.HEVC_HDR10)).run {
                filters() shouldBe listOf(ToneMapper.KEEP_HDR10, "scale_cuda=w=1280:h=720:format=p010le")
                encoderArguments shouldContainInOrder listOf("-c:v", "hevc_nvenc", "-profile:v", "main10", "-tag:v", "hvc1", "-bf", "0")
            }
        }

        test("subtitles are drawn on the card, with other planes in the stock FFmpeg") {
            val job = createJob(limit = hd, subtitle = ImageSubtitle(2, FrameSize(1920, 1080)))
            val scale = "scale_cuda=w=1280:h=720:format=nv12"
            val subtitleFilters = listOf("scale=out_color_matrix=bt709:out_range=tv", "format=yuva420p", "hwupload")
            plan(job).run {
                filters() shouldBe listOf(scale)
                overlay shouldBe HardwareOverlay(subtitleFilters, "overlay_cuda=repeatlast=0")
                steps shouldBe setOf(DECODE, SCALE, OVERLAY, ENCODE)
            }
            plan(job, STOCK).run {
                filters() shouldBe listOf(scale, "scale_cuda=format=yuv420p")
                overlay?.subtitleFilters shouldBe subtitleFilters
                overlay?.filter shouldBe "overlay_cuda=repeatlast=0,scale_cuda=format=nv12"
            }
        }

        test("segments start with an IDR frame in every codec, and nowhere else") {
            VideoTarget.entries.forEach { target ->
                val range = target.dynamicRange
                val job = createJob("hevc", bitDepth = target.bitDepth, range = range, target = target)
                withClue(target) {
                    plan(job).encoderArguments.run {
                        this shouldContainInOrder listOf("-c:v", "${target.codec}_nvenc")
                        this shouldContainInOrder listOf("-g", "9999")
                        this shouldContainInOrder listOf("-forced-idr", "1", "-no-scenecut", "1")
                    }
                }
            }
        }

        test("cards have the number of CUDA and the name of the driver") {
            val listing =
                """
                [h264_nvenc @ 0x5581] [ GPU #0 - < NVIDIA GeForce RTX 4090 > has Compute SM 8.9 ]
                [h264_nvenc @ 0x5581] supports NVENC
                [h264_nvenc @ 0x5581] [ GPU #1 - < NVIDIA GeForce RTX 4090 > has Compute SM 8.9 ]
                [h264_nvenc @ 0x5581] supports NVENC
                [h264_nvenc @ 0x5581] [ GPU #2 - < NVIDIA GeForce GTX 1080 > has Compute SM 6.1 ]
                [h264_nvenc @ 0x5581] supports NVENC
                """.trimIndent()
            val runner = FFmpegRunner { FFmpegResult(listing, "Error while opening encoder") }
            val devices = NvidiaPlatform { CARDS }.findDevices(runner)
            devices.map { it.id to it.address } shouldBe
                listOf("nvenc-GPU-bbbb" to "0", "nvenc-GPU-cccc" to "1", "nvenc-GPU-aaaa" to "2")
            devices.map { it.driver }.distinct() shouldBe listOf("570.86.16")
            devices.last().name shouldBe "NVIDIA GeForce GTX 1080 (NVENC, GPU 2)"

            // Containers can lack the tool.
            NvidiaPlatform { null }.findDevices(runner).map { it.id } shouldBe listOf("nvenc-0", "nvenc-1", "nvenc-2")
        }

        test("the encoder is tested without a listed card, and its problem is only logged when there is one") {
            val runner = FFmpegRunner { FFmpegResult("", "Cannot load libnvidia-encode.so.1") }
            val device = NvidiaPlatform { CARDS }.findDevices(runner).single()
            device.isFound shouldBe true
            device.address shouldBe null
            NvidiaPlatform().deviceArguments(HardwareContext(device, STOCK), ALL_STEPS) shouldBe
                listOf("-init_hw_device", "cuda=cu", "-filter_hw_device", "cu")
        }

        test("the load is the one of the busier video unit") {
            val report =
                """
                GPU 00000000:01:00.0
                    Utilization
                        GPU                               : 90 %
                        Memory                            : 12 %
                        Encoder                           : 45 %
                        Decoder                           : 60 %
                        JPEG                              : 0 %
                """.trimIndent()
            val device = createDevice(VideoEncoder.NVENC).copy(id = "nvenc-GPU-aaaa")
            NvidiaPlatform { report.takeIf { _ -> "GPU-aaaa" in it } }.readLoad(device) shouldBe 0.6f
            NvidiaPlatform { null }.readLoad(device) shouldBe null
            NvidiaPlatform { report }.readLoad(device.copy(id = "nvenc-0")) shouldBe null
        }
    })
