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

import anystream.models.HardwareStep.ENCODE
import anystream.models.VideoLimit
import anystream.service.stream.encoding.VideoEncoder
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile

class V4l2PlatformTest :
    FunSpec({
        val dir = tempdir().toPath()
        val boards = dir.resolve("board").createDirectory().also { it.resolve("video11").createFile() }
        val device = HardwareDevice(id = "v4l2", name = "Video4Linux", card = "v4l2", isFound = false)

        /** @param headers how many pictures have them. */
        fun runner(
            headers: Int,
            problem: String? = null,
        ) = FFmpegRunner { arguments ->
            arguments shouldContainInOrder listOf("-c:v", "h264_v4l2m2m", "-bsf:v", "filter_units=pass_types=7")
            FFmpegResult("#tb 0: 1/24\n" + "0, 0, 0, 1, 29, 0x1\n".repeat(headers), problem)
        }

        test("an encoder is only used when every segment gets the headers") {
            V4l2Platform(boards).findDevices(runner(headers = 2)) shouldBe listOf(device)
            V4l2Platform(boards).findDevices(runner(headers = 1)).shouldBeEmpty()
            // The usual test then reports the reason.
            V4l2Platform(boards).findDevices(runner(headers = 0, problem = "Could not find a valid device")) shouldBe listOf(device)
        }

        test("nothing is started without hardware for video") {
            val runner = FFmpegRunner { error("Nothing has to be started") }
            V4l2Platform(dir.resolve("missing")).findDevices(runner).shouldBeEmpty()
            V4l2Platform(dir.resolve("empty").createDirectory()).findDevices(runner).shouldBeEmpty()
        }

        test("everything but encoding is done by the processor") {
            val detected = DetectedDevice(device, VideoEncoder.V4L2, steps = setOf(ENCODE))
            val context = HardwareContext(device, FFmpegBuild("8.1"))
            val job = createJob("hevc", 3840, 2160, limit = VideoLimit(1280, 720, 60))
            planPipeline(job, UsableDevice(detected, V4l2Platform(boards), context, ALL_STEPS)).run {
                inputArguments.shouldBeEmpty()
                videoFilters + encoderFilters shouldBe listOf("scale=1280:720", "format=yuv420p")
                steps shouldBe setOf(ENCODE)
                encoderArguments shouldContainInOrder listOf("-c:v", "h264_v4l2m2m", "-profile:v", "77", "-g", "9999", "-b:v", "3000000")
            }
        }
    })
