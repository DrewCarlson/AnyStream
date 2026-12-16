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

import anystream.models.HardwareStep
import anystream.service.stream.encoding.VideoEncoder
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries

private const val TEST_SECONDS = 2

/**
 * The encoders of small boards, whose drivers all have the same interface in Linux. Only encodes: every decoder there has its
 * own format, and the filters of these boards aren't part of ffmpeg.
 *
 * @param devices where cameras and other hardware for video are listed, too.
 */
internal class V4l2Platform(
    private val devices: Path = Path.of("/dev"),
) : HardwarePlatform {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val encoder = VideoEncoder.V4L2

    override suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice> {
        if (!devices.isDirectory() || devices.listDirectoryEntries("video*").isEmpty()) return emptyList()
        if (writesHeadersOnce(ffmpeg)) {
            logger.info("The video encoder of this board isn't used, as its videos could only be played from the start")
            return emptyList()
        }
        return listOf(HardwareDevice(id = "v4l2", name = "Video4Linux", card = "v4l2", isFound = false))
    }

    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> = emptyList()

    /**
     * Players need the headers in every segment. The Raspberry Pi 4 can repeat them, but ffmpeg doesn't ask for it and has no
     * other way to get them. False when nothing can be encoded, the reason for that is found later.
     */
    private suspend fun writesHeadersOnce(ffmpeg: FFmpegRunner): Boolean {
        val source = "testsrc2=s=640x360:r=24:d=$TEST_SECONDS"
        val arguments = listOf("-f", "lavfi", "-i", source, "-vf", encoder.inputFilter) +
            encoder.arguments(2_000_000) +
            listOf("-force_key_frames", "expr:gte(t,n_forced)") +
            // Lists the pictures that have a sequence parameter set.
            listOf("-bsf:v", "filter_units=pass_types=7", "-f", "framecrc", "-")
        val result = ffmpeg.run(arguments)
        return result.problem == null && result.output.lines().count { it.startsWith("0,") } < TEST_SECONDS
    }
}
