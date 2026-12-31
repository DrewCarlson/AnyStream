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
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import java.io.IOException
import java.nio.file.Path
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class HardwareConversionsTest :
    FunSpec({
        val dir = tempdir().toPath()
        val nvidia = createDetected(VideoEncoder.NVENC, pixelRates = mapOf(VideoTarget.HEVC to 1e9))
        val intel = createDetected(VideoEncoder.QUICK_SYNC, card = "intel")
        val intelVaapi = createDetected(VideoEncoder.VAAPI, card = "intel")
        val hdr = createJob(
            codec = "hevc",
            width = 3840,
            height = 2160,
            bitDepth = 10,
            range = DynamicRange.HDR10,
            limit = VideoLimit(1920, 1080, 60),
            directory = dir,
        )

        class FakeClock : Clock {
            var time = Instant.fromEpochSeconds(0)

            override fun now(): Instant = time
        }

        fun conversions(
            vararg devices: DetectedDevice,
            clock: Clock = Clock.System,
            options: HardwareOptions = HardwareOptions(),
        ) = HardwareConversions(fakeDetector(*devices), clock) { options }

        test("processor graphics and separate cards keep their identity and capabilities when codecs are disabled") {
            integratedGraphics(INTEL, "0000:00:02.0") shouldBe true
            integratedGraphics(INTEL, "0000:03:00.0") shouldBe false
            integratedGraphics(INTEL, null) shouldBe null
            val integrated = intel.copy(device = intel.device.copy(isIntegrated = true))
            val options = HardwareOptions(usesEfficientCodecs = false, decodedCodecs = setOf("h264"))
            val status = conversions(integrated, nvidia, options = options).getStatus()
            status.devices.map { it.isIntegrated } shouldBe listOf(true, false)
            status.devices.last().encoders shouldBe listOf("h264_nvenc", "hevc_nvenc")
            status.efficientCodecsEnabled shouldBe false
            status.enabledDecoders shouldBe setOf("h264")
        }

        test("the card with the least to do is used, and the first one when they are equal") {
            val conversions = conversions(nvidia, intel, intelVaapi)
            val first = conversions.start(createJob())
            first.pipeline.encoder shouldBe VideoEncoder.NVENC
            val second = conversions.start(createJob())
            second.pipeline.encoder shouldBe VideoEncoder.QUICK_SYNC
            conversions.start(createJob()).pipeline.encoder shouldBe VideoEncoder.NVENC
            // Both ways to use the card count.
            conversions.start(createJob()).pipeline.encoder shouldBe VideoEncoder.QUICK_SYNC
            repeat(2) { first.close() }
            conversions.start(createJob()).pipeline.encoder shouldBe VideoEncoder.NVENC
        }

        test("the preferred card is used until it has too many conversions, and software after all others") {
            val conversions = conversions(nvidia, intel, options = HardwareOptions(preferredDevice = "quick_sync card", maxConversions = 1))
            conversions.start(createJob()).pipeline.encoder shouldBe VideoEncoder.QUICK_SYNC
            conversions.start(createJob()).pipeline.encoder shouldBe VideoEncoder.NVENC
            conversions.findEfficientEncoders().shouldBeEmpty()
            conversions.start(createJob()).run {
                pipeline.encoder shouldBe VideoEncoder.SOFTWARE
                deviceId shouldBe null
                avoidFailure("broken") shouldBe false
            }
            // Nothing else can do this.
            conversions.start(createJob(target = VideoTarget.HEVC)).pipeline.encoder shouldBe VideoEncoder.NVENC
        }

        test("each failure takes one step from the hardware until software is left") {
            val conversions = conversions(nvidia, clock = FakeClock())
            val steps = listOf("tonemap_hw failed", "No decoder surfaces left", "The encoder failed").map { message ->
                conversions.start(hdr).run {
                    avoidFailure(message) shouldBe true
                    pipeline.steps
                }
            }
            steps shouldBe listOf(
                setOf(DECODE, SCALE, TONE_MAP, ENCODE),
                setOf(DECODE, SCALE, ENCODE),
                // Pictures aren't moved there only to come back for the colors.
                setOf(ENCODE),
            )
            conversions.start(hdr).pipeline.encoder shouldBe VideoEncoder.SOFTWARE
            conversions.getStatus().run {
                failures shouldHaveSize 3
                failures.last().avoidedSteps shouldBe setOf(TONE_MAP)
                failures.last().reason shouldBe "tonemap_hw failed"
                failures.last().fileName shouldBe "film.mkv"
                devices.single().running shouldBe 0
            }
        }

        test("failures are about one file until another one of the same kind fails, and are forgotten after a while") {
            val clock = FakeClock()
            val conversions = conversions(nvidia, clock = clock)

            suspend fun stepsOf(name: String) =
                conversions
                    .start(hdr.copy(file = Path.of(name)))
                    .apply { close() }
                    .pipeline.steps
            val all = stepsOf("1")
            conversions.start(hdr.copy(file = Path.of("1"))).avoidFailure("tonemap_hw failed")
            stepsOf("1") shouldBe all - TONE_MAP
            stepsOf("3") shouldBe all
            conversions.start(hdr.copy(file = Path.of("2"))).avoidFailure("tonemap_hw failed")
            stepsOf("3") shouldBe all - TONE_MAP
            clock.time += 2.hours
            stepsOf("1") shouldBe all
        }

        test("a busy encoder of a Mac isn't avoided for the file") {
            val conversions = conversions(nvidia)
            conversions.start(createJob())
            conversions.start(createJob()).avoidFailure("Cannot create compression session: -12915") shouldBe true
            conversions
                .getStatus()
                .failures
                .single()
                .avoidedSteps
                .shouldBeEmpty()
        }

        test("nothing is started on a card whose encoder is used by other programs") {
            val clock = FakeClock()
            val conversions = conversions(nvidia, clock = clock)
            conversions.start(hdr).avoidFailure("OpenEncodeSessionEx failed: out of memory (10)") shouldBe true
            conversions
                .getStatus()
                .failures
                .single()
                .avoidedSteps
                .shouldBeEmpty()
            conversions.start(hdr).pipeline.encoder shouldBe VideoEncoder.SOFTWARE
            conversions.findEfficientEncoders().shouldBeEmpty()
            clock.time += 20.minutes
            conversions.start(hdr).pipeline.steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
        }

        test("another card continues after one that hangs") {
            val conversions = conversions(nvidia, intel)
            conversions.start(hdr).avoidFailure("$STALLED_PROBLEM 30s") shouldBe true
            conversions.start(hdr).run {
                pipeline.encoder shouldBe VideoEncoder.QUICK_SYNC
                avoidFailure("$STALLED_PROBLEM 30s") shouldBe true
            }
            conversions.start(hdr).pipeline.encoder shouldBe VideoEncoder.SOFTWARE
        }

        test("only decoding is given up at first when nothing happens at the start, and not for long") {
            val clock = FakeClock()
            val conversions = conversions(nvidia, clock = clock)
            conversions.start(hdr).avoidFailure("$STALLED_START_PROBLEM 8s") shouldBe true
            conversions.start(hdr).run {
                pipeline.steps shouldBe setOf(SCALE, TONE_MAP, ENCODE)
                avoidFailure("$STALLED_START_PROBLEM 8s") shouldBe true
            }
            conversions.start(hdr).pipeline.encoder shouldBe VideoEncoder.SOFTWARE
            clock.time += 11.minutes
            conversions.start(hdr).pipeline.steps shouldBe setOf(DECODE, SCALE, TONE_MAP, ENCODE)
        }

        test("a stream that belongs to a card never goes on in software, and ends when the card can't do it") {
            val conversions = conversions(nvidia, options = HardwareOptions(maxConversions = 1))
            val id = nvidia.device.id
            conversions.start(createJob(file = Path.of("other")))
            conversions.start(createJob(), deviceId = id).run {
                pipeline.encoder shouldBe VideoEncoder.NVENC
                avoidFailure("No decoder surfaces left") shouldBe true
            }
            conversions.start(createJob(), deviceId = id).run {
                pipeline.steps shouldBe setOf(ENCODE)
                avoidFailure("broken") shouldBe false
            }
            conversions.start(createJob(), deviceId = id).pipeline.encoder shouldBe VideoEncoder.NVENC
        }

        test("efficient output changes for the next stream without changing detection") {
            var options = HardwareOptions()
            val hardware = HardwareConversions(fakeDetector(nvidia)) { options }
            hardware.findEfficientEncoders() shouldHaveSize 1
            options = options.copy(usesEfficientCodecs = false)
            hardware.findEfficientEncoders().shouldBeEmpty()
            options = options.copy(usesEfficientCodecs = true)
            hardware.findEfficientEncoders() shouldHaveSize 1
        }

        test("background jobs download small frames and require a compatible Dolby Vision tone mapper") {
            val size = FrameSize(320, 180)
            val hardware = conversions(nvidia)
            val video = createJob("h264", 640, 360).video
            hardware.planFrames(video, size)?.filters shouldBe listOf("scale_hw=640x360:320x180:8", "hwdownload", "format=nv12")
            hardware.planFrames(hdr.video, size)?.toneMapped shouldBe true
            val dolby = hdr.video.copy(dynamicRange = DynamicRange.DOLBY_VISION)
            hardware.planFrames(dolby, size) shouldBe null
            val compatible = nvidia.copy(toneMappedRanges = setOf(DynamicRange.DOLBY_VISION))
            conversions(compatible).planFrames(dolby, size)?.toneMapped shouldBe true
            conversions(compatible, options = HardwareOptions(mapsTones = false)).planFrames(dolby, size) shouldBe null
        }

        test("hardware that is turned off isn't offered after the start") {
            val conversions = conversions(nvidia, options = HardwareOptions(isEnabled = false))
            conversions.detectCapabilities()
            conversions.findEfficientEncoders().shouldBeEmpty()
        }

        test("a card that is too slow for a video isn't used only because it has nothing to do") {
            val slow = createDetected(VideoEncoder.QUICK_SYNC, pixelRates = mapOf(VideoTarget.HEVC to 1920.0 * 1080 * 40))
            val conversions = conversions(slow, nvidia)
            val job = createJob(target = VideoTarget.HEVC, limit = VideoLimit(1920, 1080, 60))
            repeat(2) { conversions.start(job).pipeline.encoder shouldBe VideoEncoder.NVENC }
            conversions.start(job.copy(limit = VideoLimit(640, 360, 60))).pipeline.encoder shouldBe VideoEncoder.QUICK_SYNC
        }

        test("the limit of the driver is learned from its error") {
            val clock = FakeClock()
            val conversions = conversions(nvidia, clock = clock)
            val error = "OpenEncodeSessionEx failed: out of memory (10)"
            repeat(2) { conversions.start(createJob()) }
            conversions.start(createJob()).avoidFailure(error) shouldBe true
            conversions
                .getStatus()
                .devices
                .single()
                .maxConversions shouldBe 2
            conversions.start(createJob()).pipeline.encoder shouldBe VideoEncoder.SOFTWARE
            clock.time += 20.minutes
            conversions.start(createJob()).pipeline.encoder shouldBe VideoEncoder.NVENC
        }

        test("a full disk is no problem of the hardware") {
            val conversions = conversions(nvidia)
            conversions.start(createJob()).avoidFailure("No space left on device") shouldBe false
            conversions.getStatus().failures.shouldBeEmpty()
        }

        test("other codecs stay on hardware that can encode them, as nothing else can continue") {
            val conversions = conversions(intel, nvidia)
            conversions.findEfficientEncoders().map { it.target to it.encoder } shouldBe listOf(VideoTarget.HEVC to VideoEncoder.NVENC)
            val job = createJob(target = VideoTarget.HEVC)
            conversions.start(job, allowHardware = false).run {
                pipeline.steps shouldBe setOf(DECODE, ENCODE)
                avoidFailure("No decoder surfaces left") shouldBe true
            }
            conversions.start(job).avoidFailure("broken") shouldBe false
            conversions.start(job).pipeline.encoder shouldBe VideoEncoder.NVENC
            shouldThrow<IOException> { conversions.start(job, deviceId = intel.device.id) }
        }

        test("administrators turn off the hardware and parts of it") {
            conversions(nvidia, options = HardwareOptions(isEnabled = false)).run {
                start(createJob()).pipeline.encoder shouldBe VideoEncoder.SOFTWARE
                getStatus().isEnabled shouldBe false
                findEfficientEncoders().shouldBeEmpty()
                // Only streams that are running already go on.
                val hevc = createJob(target = VideoTarget.HEVC)
                shouldThrow<IOException> { start(hevc) }
                start(hevc, deviceId = nvidia.device.id).pipeline.encoder shouldBe VideoEncoder.NVENC
            }
            conversions(nvidia, options = HardwareOptions(mapsTones = false)).start(hdr).pipeline.steps shouldBe
                setOf(DECODE, SCALE, ENCODE)
            conversions(nvidia, options = HardwareOptions(decodedCodecs = setOf("hevc"))).run {
                start(createJob()).pipeline.steps shouldBe setOf(ENCODE)
                planFrames(createJob().video, null) shouldBe null
                planFrames(createJob("hevc").video, null)?.inputArguments shouldBe listOf("-device", "NVENC-id", "-decoder", "copied")
            }
        }
    })
