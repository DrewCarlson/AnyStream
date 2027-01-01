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

import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.encoding.VideoEncoder
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.seconds

class HardwareCheckTest :
    FunSpec({
        val report = mutableListOf<String>()

        fun check(broken: String?): HardwareCheck {
            report.clear()
            val detector = fakeDetector(createDetected(VideoEncoder.VAAPI))
            every { detector.build } returns FFmpegBuild("8.0", encoders = setOf("libx264"))
            val probe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns MediaInfo(setOf("matroska"), 4.seconds, createJob().video, audio = null)
            }
            return HardwareCheck(Path("ffmpeg"), fakeRunner(broken), detector, probe) { line -> report.add(line) }
        }

        test("everything passes when the hardware and the processor work") {
            check(broken = null).run() shouldBe true
            report.last() shouldBe "All transcoding tests passed."
        }

        test("nothing can be compared when the processor fails, which counts as a failure") {
            // Only in the conversions, not when the test videos are created.
            check(broken = "libx264 -profile").run() shouldBe false
            val failures = report.count { it.startsWith("  FAILED CPU") }
            failures shouldBeGreaterThan 0
            report.last() shouldStartWith "$failures transcoding tests failed."
            Path(report.last().substringAfter("Their files are in ")).toFile().deleteRecursively()
        }
    })
