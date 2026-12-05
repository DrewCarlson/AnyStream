/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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
package anystream.service.stream.encoding

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS
import kotlin.time.TimeSource

private val TEST_TIMEOUT = 15.seconds

/** The video that measures the speed. The same second is repeated, as creating it can take longer than encoding it. */
private const val SPEED_TEST_SECONDS = 10
private const val SPEED_TEST_FRAMES = 24 * SPEED_TEST_SECONDS
private val SPEED_TEST_SIZE = FrameSize(1920, 1080)
private val DEVICES = Path.of("/dev/dri")

/**
 * Finds out what the installed ffmpeg and the hardware of this computer can do. ffmpeg also lists
 * encoders of hardware that isn't there, so each one has to encode a short video.
 */
class EncoderDetector(
    private val ffmpeg: Path,
    private val isHardwareEnabled: Boolean = true,
    /** Whether to look for encoders for HEVC and AV1. */
    private val usesEfficientCodecs: Boolean = false,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val mutex = Mutex()
    private var encoders: List<VideoEncoder>? = null

    /** Those that work, empty until [detectEfficientEncoders] is done and when nobody wants them. */
    @Volatile
    var efficientEncoders: List<EfficientEncoder> = emptyList()
        private set

    @Volatile
    private var vaapiDevice: Path? = null

    /** All encoders that work, best first. [VideoEncoder.SOFTWARE] is always included. */
    suspend fun findEncoders(): List<VideoEncoder> =
        mutex.withLock {
            encoders ?: coroutineScope {
                // At the same time, as broken drivers can take until the timeout.
                VideoEncoder.entries
                    .map { it to async { !it.isHardware || (isHardwareEnabled && isWorking(it)) } }
                    .filter { (_, isWorking) -> isWorking.await() }
                    .map { (encoder, _) -> encoder }
            }.also {
                encoders = it
                logger.info("Available video encoders: {}", it.joinToString())
            }
        }

    /**
     * Also measures the speed, so it takes some seconds. Has to be called once at the start, videos are converted to
     * H.264 until it is done.
     */
    suspend fun detectEfficientEncoders() {
        if (!usesEfficientCodecs) return
        val hardware = findEncoders().filter { it.isHardware }
        // One after the other, as they would slow each other down.
        efficientEncoders = VideoTarget.entries.minus(VideoTarget.H264).mapNotNull { target ->
            hardware.firstNotNullOfOrNull { encoder ->
                measureSpeed(encoder, target)?.let { EfficientEncoder(target, encoder, it) }
            }
        }
        val found = efficientEncoders.joinToString { "${it.target} with ${it.encoder} (${it.framesPerSecond} fps in 1080p)" }
        logger.info("Available encoders for efficient codecs: {}", found.ifEmpty { "none" })
    }

    /** Only complete after [findEncoders]. */
    internal fun globalArguments(encoder: VideoEncoder): List<String> = encoder.globalArguments(vaapiDevice)

    private suspend fun isWorking(encoder: VideoEncoder): Boolean {
        if (encoder != VideoEncoder.VAAPI) return encodeTestVideo(encoder, encoder.globalArguments(null))
        vaapiDevice = findRenderDevices().firstOrNull { encodeTestVideo(encoder, encoder.globalArguments(it)) }
        return vaapiDevice != null
    }

    /** Computers with several graphics cards have one for each. */
    private fun findRenderDevices(): List<Path> =
        if (DEVICES.isDirectory()) {
            DEVICES.listDirectoryEntries("renderD*").sortedBy { it.name.removePrefix("renderD").toIntOrNull() }
        } else {
            emptyList()
        }

    private suspend fun encodeTestVideo(
        encoder: VideoEncoder,
        globalArguments: List<String>,
    ): Boolean {
        val arguments = listOf("-f", "lavfi", "-i", "testsrc2=s=640x360:r=24:d=1", "-vf", encoder.inputFilter) +
            encoder.arguments(2_000_000) +
            listOf("-force_key_frames", "expr:gte(t,n_forced)", "-f", "null", "-")
        return runTest(encoder, encoder.name, globalArguments, arguments) != null
    }

    /** The pixels that are encoded in a second, null when [encoder] can't be used for [target]. */
    private suspend fun measureSpeed(
        encoder: VideoEncoder,
        target: VideoTarget,
    ): Double? {
        val source = SPEED_TEST_SIZE.run { "testsrc2=s=${width}x$height:r=24:d=1" }
        val arguments = listOf("-f", "lavfi", "-i", source) +
            listOf("-vf", "loop=loop=${SPEED_TEST_SECONDS - 1}:size=24," + encoder.inputFilter(target)) +
            encoder.arguments(6_000_000, target) +
            listOf("-force_key_frames", "expr:gte(t,n_forced)") +
            // Lists the keyframes.
            listOf("-bsf:v", "noise=drop=not(key)", "-f", "framecrc", "-")
        val start = TimeSource.Monotonic.markNow()
        val output = runTest(encoder, encoder.codecFor(target), globalArguments(encoder), arguments) ?: return null
        val seconds = start.elapsedNow().toDouble(SECONDS)
        // Some versions ignore that a keyframe is needed, and segments can't start without one.
        val keyframes = output.lines().count { it.startsWith("0,") }
        if (keyframes < SPEED_TEST_SECONDS) {
            logger.info("{} can't be used, it only created {} of {} keyframes", encoder.codecFor(target), keyframes, SPEED_TEST_SECONDS)
            return null
        }
        return SPEED_TEST_SIZE.width.toDouble() * SPEED_TEST_SIZE.height * SPEED_TEST_FRAMES / seconds
    }

    private val EfficientEncoder.framesPerSecond: Int
        get() = (pixelRate / (SPEED_TEST_SIZE.width * SPEED_TEST_SIZE.height)).toInt()

    /** What ffmpeg printed, null when it failed. */
    private suspend fun runTest(
        encoder: VideoEncoder,
        name: String,
        globalArguments: List<String>,
        arguments: List<String>,
    ): String? {
        val command = listOf(ffmpeg.toString(), "-nostdin", "-loglevel", "error") + globalArguments + arguments
        return withContext(IO) {
            try {
                // Not read from a pipe, as ffmpeg would wait while nobody reads it.
                val output = createTempFile("encoder", ".log")
                try {
                    val process = ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(output.toFile())
                        .start()
                    val exitCode = try {
                        withTimeoutOrNull(TEST_TIMEOUT) {
                            while (process.isAlive) delay(20.milliseconds)
                            process.exitValue()
                        }
                    } finally {
                        process.destroyForcibly()
                    }
                    if (exitCode != 0) {
                        val reason = if (exitCode == null) "timed out" else output.readText().trim().ifEmpty { "exit code $exitCode" }
                        val level = if (encoder.hasDevice()) Level.INFO else Level.DEBUG
                        logger.atLevel(level).log("{} can't be used {}: {}", name, globalArguments.joinToString(" "), reason)
                    }
                    if (exitCode == 0) output.readText() else null
                } finally {
                    output.deleteIfExists()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                logger.warn("Failed to run ffmpeg", e)
                null
            }
        }
    }

    /** Whether it is worth telling why the encoder doesn't work. */
    private fun VideoEncoder.hasDevice(): Boolean =
        when (this) {
            VideoEncoder.VAAPI, VideoEncoder.QUICK_SYNC -> DEVICES.exists()
            VideoEncoder.NVENC -> Path.of("/dev/nvidia0").exists()
            else -> false
        }
}
