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
package anystream.service.stream.encoding

import anystream.service.stream.encoding.hardware.DecoderFormat
import anystream.service.stream.encoding.hardware.DetectedDevice
import anystream.service.stream.encoding.hardware.DeviceTests
import anystream.service.stream.encoding.hardware.FFmpegBuild
import anystream.service.stream.encoding.hardware.FFmpegProcessRunner
import anystream.service.stream.encoding.hardware.FFmpegRunner
import anystream.service.stream.encoding.hardware.HARDWARE_PLATFORMS
import anystream.service.stream.encoding.hardware.HardwarePlatform
import anystream.service.stream.encoding.hardware.TIMED_OUT_PROBLEM
import anystream.service.stream.encoding.hardware.createSamples
import anystream.service.stream.encoding.hardware.readBuild
import anystream.util.ignoreFailure
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val FULL_HD_PIXELS = 1920.0 * 1080

/** What was found, which is also what is kept for the next start of the server. */
@Serializable
private class Detection(
    val build: FFmpegBuild? = null,
    val devices: List<DetectedDevice> = emptyList(),
    val hasEfficientCodecs: Boolean = false,
)

/**
 * Finds out what the installed ffmpeg and the hardware of this computer can do. ffmpeg also lists what needs hardware
 * that isn't there, so everything is tried with a short video.
 */
class EncoderDetector internal constructor(
    private val runner: FFmpegRunner,
    private val platforms: List<HardwarePlatform>,
    internal val isHardwareEnabled: Boolean,
    /** Whether to look for encoders for HEVC and AV1. */
    private val usesEfficientCodecs: Boolean,
    /** Where the results are kept, as the tests take a while. */
    private val cacheFile: Path?,
) {
    constructor(
        ffmpeg: Path,
        isHardwareEnabled: Boolean = true,
        usesEfficientCodecs: Boolean = false,
        cacheFile: Path? = null,
    ) : this(FFmpegProcessRunner(ffmpeg), HARDWARE_PLATFORMS, isHardwareEnabled, usesEfficientCodecs, cacheFile)

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val mutex = Mutex()
    private val isTesting = AtomicBoolean()

    @Volatile
    private var detection: Detection? = null

    internal val isDetecting: Boolean get() = isTesting.get()

    /** Null before [findDevices] and without ffmpeg. */
    internal val build: FFmpegBuild? get() = detection?.build

    internal val hasDetected: Boolean get() = detection != null

    /** Empty before [findDevices]. */
    internal val detectedDevices: List<DetectedDevice> get() = detection?.devices.orEmpty()

    internal fun findPlatform(encoder: VideoEncoder): HardwarePlatform? = platforms.find { it.encoder == encoder }

    /** All that were tried, best first. They only encode to H.264 until [detectCapabilities] is done. */
    internal suspend fun findDevices(): List<DetectedDevice> {
        detection?.let { return it.devices }
        return mutex.withLock { detection ?: detectEncoders(readCache()).also { detection = it } }.devices
    }

    /** All encoders that work, best first. [VideoEncoder.SOFTWARE] is always included. */
    suspend fun findEncoders(): List<VideoEncoder> =
        findDevices().filter { it.isWorking }.map { it.encoder }.distinct() + VideoEncoder.SOFTWARE

    /** Finds out everything else, which can take a minute. Has to be called once at the start. */
    suspend fun detectCapabilities() {
        if (!isTesting.compareAndSet(false, true)) return
        try {
            findDevices()
            val current = detection ?: return
            val complete = testCapabilities(current)
            if (complete !== current) {
                detection = complete
                writeCache(complete)
            }
        } finally {
            isTesting.set(false)
        }
    }

    /** Forgets the results and tests everything again, unless that is being done. */
    suspend fun detectAgain() {
        if (!isTesting.compareAndSet(false, true)) return
        try {
            // Videos are converted with the old results meanwhile.
            val complete = testCapabilities(detectEncoders(cached = null))
            detection = complete
            writeCache(complete)
        } finally {
            isTesting.set(false)
        }
    }

    /** @param cached the results that are used for hardware that works, didn't change and wasn't too slow for a test. */
    private suspend fun detectEncoders(cached: Detection?): Detection {
        if (!isHardwareEnabled) return Detection()
        val build = runner.readBuild(platforms.flatMap { it.inspectedFilters }.toSet()) ?: return Detection()
        val known = cached
            ?.takeIf { it.build == build && it.hasEfficientCodecs == usesEfficientCodecs }
            ?.devices
            .orEmpty()
            .filter { device -> device.problems.values.none { TIMED_OUT_PROBLEM in it } }

        suspend fun test(tried: List<HardwarePlatform>): List<DetectedDevice> =
            coroutineScope {
                // At the same time, as broken drivers can take until the timeout.
                tried
                    .flatMap { platform -> platform.findDevices(runner).map { platform to it } }
                    .map { (platform, device) ->
                        async {
                            known.find { it.isWorking && it.encoder == platform.encoder && it.device == device && device.driver != null }
                                ?: DeviceTests(runner, build, platform).testEncoder(device).also { it.logProblems() }
                        }
                    }.awaitAll()
            }
        val (generic, special) = platforms.filter { it.encoder.codec in build.encoders }.partition { it.isGeneric }
        val found = test(special)
        val devices = if (found.any { it.isWorking }) found else found + test(generic)
        logger.info("Available video encoders: {}", (devices.filter { it.isWorking }.map { it.describe() } + "SOFTWARE").joinToString())
        return Detection(build, devices, usesEfficientCodecs)
    }

    private fun DetectedDevice.describe(): String = "$encoder on ${device.name}"

    private fun DetectedDevice.logProblems() {
        // Nobody wants to know why hardware doesn't work that isn't there.
        if (device.isFound || isWorking) problems.forEach { (name, problem) -> logger.info("{}, {}: {}", device.name, name, problem) }
    }

    /** Returns [current] itself when there is nothing left to test. */
    private suspend fun testCapabilities(current: Detection): Detection {
        val build = current.build ?: return current
        val untested = current.devices.filter { it.isWorking && !it.isComplete }
        if (untested.isEmpty()) return current
        val withSteps = withSamples(build) { samples ->
            coroutineScope {
                untested
                    .groupBy { it.device.card }
                    .values
                    // Tests on the same card would slow each other down.
                    .map { devices -> async { devices.map { createTests(build, it)?.testSteps(it, samples) ?: it } } }
                    .awaitAll()
                    .flatten()
            }
        }
        // One after the other, as the speed is measured.
        val withTargets = if (usesEfficientCodecs) withSteps.map { createTests(build, it)?.testTargets(it) ?: it } else withSteps
        val tested = withTargets.map { it.copy(isComplete = true) }.associateBy { it.device.id }
        tested.values.forEach { device ->
            device.logProblems()
            logger.info("{} supports {}, decodes {}{}", device.describe(), device.steps, device.decoders, device.describeTargets())
        }
        return Detection(build, current.devices.map { tested[it.device.id] ?: it }, usesEfficientCodecs)
    }

    private fun createTests(
        build: FFmpegBuild,
        device: DetectedDevice,
    ): DeviceTests? = findPlatform(device.encoder)?.let { DeviceTests(runner, build, it) }

    private fun DetectedDevice.describeTargets(): String =
        pixelRates.entries.joinToString("") { (target, rate) -> ", encodes $target with ${(rate / FULL_HD_PIXELS).toInt()} fps in 1080p" }

    private suspend fun <T> withSamples(
        build: FFmpegBuild,
        block: suspend (Map<DecoderFormat, Path>) -> T,
    ): T {
        val directory = withContext(IO) { createTempDirectory("hardware") }
        return try {
            block(runner.createSamples(build, directory))
        } finally {
            ignoreFailure { directory.deleteRecursively() }
        }
    }

    private suspend fun readCache(): Detection? =
        withContext(IO) {
            try {
                cacheFile?.takeIf(Path::exists)?.let { Json.decodeFromString<Detection>(it.readText()) }
            } catch (e: IOException) {
                logger.warn("Failed to read what the hardware can do", e)
                null
            } catch (_: SerializationException) {
                // Written by another version.
                null
            }
        }

    private suspend fun writeCache(detection: Detection) =
        withContext(IO) {
            try {
                cacheFile?.createParentDirectories()?.writeText(Json.encodeToString(detection))
            } catch (e: IOException) {
                logger.warn("Failed to keep what the hardware can do", e)
            }
        }
}
