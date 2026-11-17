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

private val TEST_TIMEOUT = 15.seconds
private val DEVICES = Path.of("/dev/dri")

/**
 * Finds out what the installed ffmpeg and the hardware of this computer can do. ffmpeg also lists
 * encoders of hardware that isn't there, so each one has to encode a short video.
 */
class EncoderDetector(
    private val ffmpeg: Path,
    private val isHardwareEnabled: Boolean = true,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val mutex = Mutex()
    private var encoders: List<VideoEncoder>? = null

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
        val command = listOf(ffmpeg.toString(), "-nostdin", "-loglevel", "error") +
            globalArguments +
            listOf("-f", "lavfi", "-i", "testsrc2=s=640x360:r=24:d=1", "-vf", encoder.inputFilter) +
            encoder.arguments(2_000_000) +
            listOf("-force_key_frames", "expr:gte(t,n_forced)", "-f", "null", "-")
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
                        logger.atLevel(level).log("{} can't be used {}: {}", encoder, globalArguments.joinToString(" "), reason)
                    }
                    exitCode == 0
                } finally {
                    output.deleteIfExists()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                logger.warn("Failed to run ffmpeg", e)
                false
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
