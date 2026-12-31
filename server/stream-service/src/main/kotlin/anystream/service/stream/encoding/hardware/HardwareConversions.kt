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
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareFailure
import anystream.models.api.HardwareStatus
import anystream.service.stream.MediaInfo
import anystream.service.stream.encodedFrameRate
import anystream.service.stream.encoding.EfficientEncoder
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import anystream.service.stream.encoding.encodedSize
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.name
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** How long something isn't tried again after it failed. */
private val FAILURE_TIME = 1.hours

/** Hardware can also hang because the computer is busy, which is over soon. */
private val STALL_TIME = 10.minutes

/** Drivers allow a number of conversions that nothing tells, other programs use some of them. */
private val LEARNED_LIMIT_TIME = 10.minutes

/** A single file can be damaged, more of the same kind mean that the hardware can't do it. */
private const val MAX_FAILED_FILES = 2
private const val MAX_FAILURES = 50

/**
 * From nvenc.c, and what VideoToolbox reports when its encoder isn't available now (VTErrors.h). The others have no fixed
 * limit.
 */
private val SESSION_LIMIT_PROBLEMS = listOf("OpenEncodeSessionEx failed", "Cannot create compression session: -12915")
private const val DISK_FULL_PROBLEM = "No space left on device"

/**
 * Chooses the hardware for each video and what it does. When something fails, the next conversion of the file does a
 * bit less on the hardware, until only the processor is left.
 */
class HardwareConversions(
    private val detector: EncoderDetector,
    private val clock: Clock = Clock.System,
    val allowsEfficientCodecs: Boolean = true,
    private val readOptions: suspend () -> HardwareOptions = { HardwareOptions() },
) {
    /** What videos have in common that fail for the same reason. */
    private data class JobKind(
        val codec: String,
        val profile: String?,
        val bitDepth: Int?,
        val width: Int?,
        val height: Int?,
        val isInterlaced: Boolean,
        val target: VideoTarget,
    ) {
        constructor(job: VideoJob) : this(
            codec = job.video.codec,
            profile = job.video.profile,
            bitDepth = job.video.bitDepth,
            width = job.video.width,
            height = job.video.height,
            isInterlaced = job.video.isInterlaced,
            target = job.target,
        )
    }

    private class Failure(
        val file: Path,
        val kind: JobKind,
        val deviceId: String,
        val steps: Set<HardwareStep>,
        val suspects: Set<HardwareStep>,
        val reason: String,
        val time: Instant,
        /** How long the [suspects] are avoided. */
        val duration: Duration,
    )

    private class LearnedLimit(
        val conversions: Int,
        val time: Instant,
    )

    /** What was known when a conversion started. */
    private class Choice(
        val job: VideoJob,
        val devices: List<DetectedDevice>,
        val options: HardwareOptions,
        /** The only one that may be used. */
        val deviceId: String?,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Guards all of the following. */
    private val lock = Any()

    /** The number of conversions by [HardwareDevice.card]. */
    private val running = mutableMapOf<String, Int>()
    private val learnedLimits = mutableMapOf<String, LearnedLimit>()

    /** Oldest first. */
    private val failures = ArrayDeque<Failure>()

    /** Those that can be used now for each target other than H.264, best first. */
    suspend fun findEfficientEncoders(): List<EfficientEncoder> {
        if (!allowsEfficientCodecs) return emptyList()
        val devices = detector.detectedDevices
        if (devices.all { it.pixelRates.isEmpty() }) return emptyList()
        val options = readOptions()
        if (!options.isEnabled || !options.usesEfficientCodecs) return emptyList()
        return synchronized(lock) {
            devices.filter { hasCapacity(it.device.card, options) }.flatMap { device ->
                device.pixelRates.map { (target, pixelRate) -> EfficientEncoder(target, device.encoder, pixelRate) }
            }
        }
    }

    /** False when the configuration of the server turns it off, whatever the settings say. */
    val isAllowed: Boolean get() = detector.isHardwareEnabled

    /** The names of the devices that work by their id. Null while the server doesn't know them yet. */
    val workingDevices: Map<String, String>?
        get() = if (!detector.hasDetected) {
            null
        } else {
            detector.detectedDevices.filter { it.isWorking }.associate {
                it.device.id to
                    it.device.name
            }
        }

    /**
     * Choose how [job] is converted.
     *
     * @param allowHardware false when only the processor may encode to H.264.
     * @param deviceId the only device that may be used, any when it is null. Software doesn't replace it.
     * @throws IOException when nothing can encode to the target.
     */
    internal suspend fun start(
        job: VideoJob,
        allowHardware: Boolean = true,
        deviceId: String? = null,
    ): Conversion {
        val needsHardware = job.target != VideoTarget.H264 || deviceId != null
        if (!allowHardware && !needsHardware) return Conversion(planPipeline(job))
        val options = readOptions()
        // A stream that belongs to a device goes on after the hardware was turned off, as nothing else can continue it.
        val devices = if (options.isEnabled || deviceId != null) detector.findDevices() else emptyList()
        val choice = Choice(job, devices, options, deviceId)
        val device = synchronized(lock) {
            val usable = findUsable(choice)
            val found = usable.firstOrNull { hasCapacity(it.card, options) }
                ?: if (needsHardware) usable.firstOrNull() ?: findLastResort(choice) else null
            found?.also { running.merge(it.card, 1, Int::plus) }
        }
        if (device == null) {
            if (needsHardware) throw IOException("No hardware can encode to ${job.target}")
            return Conversion(planPipeline(job))
        }
        val isClosed = AtomicBoolean()

        fun close() {
            if (isClosed.compareAndSet(false, true)) synchronized(lock) { running.merge(device.card, -1, Int::plus) }
        }
        return try {
            val pipeline = planPipeline(job, device)
            Conversion(
                pipeline = pipeline,
                deviceId = device.id,
                onClose = ::close,
                onFailure = { message -> synchronized(lock) { remember(choice, device, pipeline, message) } },
            )
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** Decode keyframes for previews and film credits, downloading only the smaller pictures when possible. */
    internal suspend fun planFrames(
        video: MediaInfo.VideoTrack,
        size: FrameSize?,
    ): FramePipeline? {
        val options = readOptions()
        if (!options.isEnabled || video.codec !in options.decodedCodecs) return null
        return detector
            .findDevices()
            .sortedByDescending { it.device.isPreferred(options) }
            .firstNotNullOfOrNull { detected ->
                val device = detected.createUsable(detected.steps, options)
                device?.planFrames(video, size, options.mapsTones)
            }
    }

    private val UsableDevice.id: String get() = detected.device.id
    private val UsableDevice.card: String get() = detected.device.card

    /** Best first, without looking at how many conversions the cards may have. */
    private fun findUsable(choice: Choice): List<UsableDevice> {
        val options = choice.options
        return findSupporting(choice)
            .mapNotNull { it.createUsable(findSteps(it, choice), options) }
            // Keeps the order of the detector for all that are the same.
            .sortedWith(
                compareBy<UsableDevice>(
                    { !it.detected.isFastEnough(choice.job) },
                    { !it.detected.device.isPreferred(options) },
                    { running[it.card] ?: 0 },
                ),
            )
    }

    /** The speed for H.264 isn't measured. */
    private fun DetectedDevice.isFastEnough(job: VideoJob): Boolean {
        val pixelRate = pixelRates[job.target] ?: return true
        return EfficientEncoder(job.target, encoder, pixelRate)
            .isFastEnough(job.video.encodedSize(job.limit), job.video.encodedFrameRate(job.limit))
    }

    /** Software can't continue, so there is nothing to lose. */
    private fun findLastResort(choice: Choice): UsableDevice? =
        findSupporting(choice).firstNotNullOfOrNull { it.createUsable(setOf(HardwareStep.ENCODE), choice.options) }

    private fun findSupporting(choice: Choice): List<DetectedDevice> =
        choice.devices.filter { it.supports(choice.job.target) && (choice.deviceId == null || it.device.id == choice.deviceId) }

    private fun HardwareDevice.isPreferred(options: HardwareOptions): Boolean =
        options.preferredDevice.let { it.equals(id, ignoreCase = true) || it.equals(name, ignoreCase = true) }

    /** What [device] does for this video, without what is turned off and what failed lately. */
    private fun findSteps(
        device: DetectedDevice,
        choice: Choice,
    ): Set<HardwareStep> {
        val job = choice.job
        failures.removeAll { clock.now() - it.time > it.duration }
        val kind = JobKind(job)
        val similar = failures.filter { it.deviceId == device.device.id && it.kind == kind }
        return device.steps.filterTo(mutableSetOf()) { step ->
            val files = similar.filter { step in it.suspects }.map { it.file }.toSet()
            val isAllowed = when (step) {
                HardwareStep.DECODE -> job.video.codec in choice.options.decodedCodecs
                HardwareStep.TONE_MAP -> choice.options.mapsTones
                else -> true
            }
            isAllowed && job.file !in files && files.size < MAX_FAILED_FILES
        }
    }

    /** Null without the step that all others need. */
    private fun DetectedDevice.createUsable(
        steps: Set<HardwareStep>,
        options: HardwareOptions,
    ): UsableDevice? {
        val platform = detector.findPlatform(encoder) ?: return null
        val build = detector.build ?: return null
        if (HardwareStep.ENCODE !in steps) return null
        val isLowPower = platform.hasLowPowerMode && when (options.lowPower) {
            LowPowerMode.AUTO -> needsLowPower
            LowPowerMode.ON -> true
            LowPowerMode.OFF -> false
        }
        return UsableDevice(this, platform, HardwareContext(device, build, isLowPower), steps)
    }

    private fun findLimit(
        card: String,
        options: HardwareOptions,
    ): Int? {
        val learned = learnedLimits[card]?.takeIf { clock.now() - it.time <= LEARNED_LIMIT_TIME }?.conversions
        return listOfNotNull(options.maxConversions.takeIf { it > 0 }, learned).minOrNull()
    }

    private fun hasCapacity(
        card: String,
        options: HardwareOptions,
    ): Boolean = findLimit(card, options)?.let { (running[card] ?: 0) < it } != false

    /** Returns whether the next conversion of the file is done in another way. The failed one doesn't count as running anymore. */
    private fun remember(
        choice: Choice,
        device: UsableDevice,
        pipeline: VideoPipeline,
        message: String,
    ): Boolean {
        if (DISK_FULL_PROBLEM in message) return false
        val others = running[device.card] ?: 0
        // Also without any others, as programs like OBS use the same encoders.
        val isLimit = SESSION_LIMIT_PROBLEMS.any { it in message }
        if (isLimit) learnedLimits[device.card] = LearnedLimit(others, clock.now())
        val suspects = if (isLimit) emptySet() else pipeline.findSuspects(message)
        val job = choice.job
        failures += Failure(
            file = job.file,
            kind = JobKind(job),
            deviceId = device.id,
            steps = pipeline.steps,
            suspects = suspects,
            reason = message.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty(),
            time = clock.now(),
            duration = if (STALLED_PROBLEM in message || STALLED_START_PROBLEM in message) STALL_TIME else FAILURE_TIME,
        )
        while (failures.size > MAX_FAILURES) failures.removeFirst()
        logger.info("{} failed with {} for {}: {}", device.detected.device.name, pipeline.steps, job.file.fileName, message)
        // Software can continue with H.264, unless the stream belongs to the device.
        return (job.target == VideoTarget.H264 && choice.deviceId == null) || (!isLimit && findUsable(choice).isNotEmpty())
    }

    /** For administrators. */
    suspend fun getStatus(): HardwareStatus {
        val options = readOptions()
        val devices = detector.findDevices()
        val loads = devices
            .mapNotNull { found -> detector.findPlatform(found.encoder)?.readLoad(found.device)?.let { found.device.card to it } }
            .toMap()
        return synchronized(lock) {
            HardwareStatus(
                isEnabled = options.isEnabled && detector.isHardwareEnabled,
                isDetecting = detector.isDetecting,
                efficientCodecsEnabled = allowsEfficientCodecs && options.usesEfficientCodecs,
                enabledDecoders = options.decodedCodecs,
                ffmpegVersion = detector.build?.version,
                devices = devices.filter { it.isWorking || it.device.isFound }.map { it.toStatus(loads[it.device.card], options) },
                failures = failures.asReversed().map { failure ->
                    HardwareFailure(
                        time = failure.time,
                        deviceId = failure.deviceId,
                        fileName = failure.file.name,
                        steps = failure.steps,
                        avoidedSteps = failure.suspects,
                        reason = failure.reason,
                    )
                },
            )
        }
    }

    private fun DetectedDevice.toStatus(
        load: Float?,
        options: HardwareOptions,
    ) = HardwareDeviceStatus(
        id = device.id,
        name = device.name,
        isIntegrated = when (encoder) {
            VideoEncoder.NVENC -> false
            VideoEncoder.ROCKCHIP -> true
            VideoEncoder.VIDEO_TOOLBOX -> true.takeIf { device.name.startsWith("Apple M") }
            else -> device.isIntegrated
        },
        driver = device.driver,
        isWorking = isWorking,
        encoders = VideoTarget.entries
            .filter(::supports)
            .map(encoder::codecFor)
            .distinct(),
        decoders = decoders.map { it.toString() },
        steps = steps,
        problems = problems,
        running = running[device.card] ?: 0,
        maxConversions = findLimit(device.card, options),
        load = load,
        hint = findHint(),
    )

    /** Find out what the hardware can do. Has to be called once at the start. */
    suspend fun detectCapabilities() = detector.detectCapabilities()

    /** Find out again what the hardware can do, and forget what failed. */
    suspend fun detectAgain() {
        synchronized(lock) {
            failures.clear()
            learnedLimits.clear()
        }
        detector.detectAgain()
    }
}

/** A video that is converted now. Has to be ended with [close], which does nothing the second time. */
internal class Conversion(
    val pipeline: VideoPipeline,
    /** Null for software. */
    val deviceId: String? = null,
    private val onClose: () -> Unit = {},
    private val onFailure: (String) -> Boolean = { false },
) {
    fun close() = onClose()

    /**
     * Remember that ffmpeg failed with [message], and close this.
     *
     * @return whether the next conversion of the file is done in another way.
     */
    fun avoidFailure(message: String): Boolean {
        close()
        return onFailure(message)
    }
}
