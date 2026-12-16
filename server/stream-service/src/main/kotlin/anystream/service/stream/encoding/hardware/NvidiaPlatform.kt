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
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.VideoEncoder
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.name

private const val DEVICE = "cu"
private const val ID_PREFIX = "nvenc-"

/** Broken drivers wait forever. */
private const val TIMEOUT_SECONDS = 5L

/** As nvenc.c writes them. CUDA puts the fastest card first, nvidia-smi has another order. */
private val LISTED_DEVICE = Regex("""\[ GPU #(\d+) - < (.+) > has Compute SM""")

/** The option ends with an error after the devices were written. */
private val LIST_DEVICES = listOf("-loglevel", "info", "-f", "lavfi", "-i", "testsrc2=s=640x360:d=1", "-frames:v", "1") +
    listOf("-c:v", "h264_nvenc", "-gpu", "list", "-f", "null", "-")

private val BUSY_UNIT = Regex("""(?m)^\s*(?:Encoder|Decoder)\s*:\s*(\d+) %""")

/** The curve of the software for a peak of 4000 nits, which the filter wants divided by 10. */
private const val PQ_CURVE = "tonemap=mobius:peak=400"

/** Runs nvidia-smi, which comes with the driver. Null when it fails. */
internal fun interface NvidiaSmi {
    suspend fun run(arguments: List<String>): String?
}

/** A card as nvidia-smi describes it. */
private class NvidiaCard(
    val uuid: String,
    val busId: String,
    val driver: String,
    val name: String,
)

/**
 * NVDEC, CUDA and NVENC. The filter for HDR only exists in the FFmpeg of Jellyfin, the others are in every FFmpeg that was
 * built with a compiler for CUDA.
 */
internal class NvidiaPlatform(
    private val nvidiaSmi: NvidiaSmi = NvidiaSmi(::runNvidiaSmi),
) : HardwarePlatform {
    override val encoder: VideoEncoder = VideoEncoder.NVENC

    override val decodedCodecs: Set<String> = DECODED_CODECS

    override val inspectedFilters: Set<String> = setOf("overlay_cuda")

    override suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice> {
        val cards = readCards()
        val listed = LISTED_DEVICE.findAll(ffmpeg.run(LIST_DEVICES).output).map { it.groupValues[1] to it.groupValues[2] }.toList()
        if (listed.isEmpty()) {
            // The test of the encoder tells what is missing.
            val isFound = cards.isNotEmpty() || Path.of("/dev/nvidia0").exists()
            return listOf(HardwareDevice("nvenc", "NVIDIA (NVENC)", "nvenc", driver = cards.firstOrNull()?.driver, isFound = isFound))
        }
        val remaining = cards.toMutableList()
        return listed.map { (index, name) ->
            // Only cards of the same model can be mixed up, which are equally good.
            val card = remaining.find { it.name == name }?.also(remaining::remove)
            val id = ID_PREFIX + (card?.uuid ?: index)
            HardwareDevice(
                id = id,
                name = if (listed.size > 1) "$name (NVENC, GPU $index)" else "$name (NVENC)",
                card = card?.let { findRenderNode(it.busId) } ?: id,
                address = index,
                driver = card?.driver,
            )
        }
    }

    private suspend fun readCards(): List<NvidiaCard> =
        nvidiaSmi
            .run(listOf("--query-gpu=uuid,pci.bus_id,driver_version,name", "--format=csv,noheader"))
            .orEmpty()
            .lines()
            .map { it.split(",", limit = 4).map(String::trim) }
            .filter { it.size == 4 }
            .map { (uuid, busId, driver, name) -> NvidiaCard(uuid, busId, driver, name) }

    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> {
        val device = listOfNotNull("cuda=$DEVICE", context.device.address).joinToString(":")
        return listOf("-init_hw_device", device, "-filter_hw_device", DEVICE)
    }

    override fun decoderArguments(
        context: HardwareContext,
        codec: String,
        keepsSurfaces: Boolean,
    ): List<String> {
        val decoder = listOf("-hwaccel", "cuda", "-hwaccel_device", DEVICE)
        // Each thread needs another surface of the decoder, which can have 32. They don't make it faster.
        return decoder + if (keepsSurfaces) {
            listOf("-hwaccel_output_format", "cuda", "-threads", "1")
        } else {
            // For the software, which takes over when the file isn't supported.
            listOf("-threads", "4")
        }
    }

    override fun deinterlaceFilters(context: HardwareContext): List<String>? =
        listOf("bwdif_cuda", "yadif_cuda")
            .firstOrNull(context.ffmpeg::hasFilter)
            ?.let { listOf("$it=mode=send_frame:deint=interlaced") }

    override fun scaleFilters(
        context: HardwareContext,
        from: FrameSize,
        to: FrameSize,
        bitDepth: Int,
    ): HardwareFilters? {
        if (!context.ffmpeg.hasFilter("scale_cuda")) return null
        return HardwareFilters(listOf("scale_cuda=w=${to.width}:h=${to.height}:format=${surfaceFormat(bitDepth)}"), bitDepth)
    }

    override fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? {
        if (!context.ffmpeg.hasFilter("tonemap_cuda")) return null
        val curve = when (range) {
            DynamicRange.SDR -> return null

            // The base layer is complete, and the software ignores the rest, too.
            DynamicRange.HDR10 -> "$PQ_CURVE:apply_dovi=0"

            DynamicRange.HLG -> "$HLG_CURVE:apply_dovi=0"

            DynamicRange.DOLBY_VISION -> PQ_CURVE
        }
        return listOf("tonemap_cuda=format=nv12:p=bt709:t=bt709:m=bt709:r=tv:tonemap_mode=max:$curve")
    }

    override fun overlay(context: HardwareContext): HardwareOverlay? {
        if (!context.ffmpeg.hasFilter("overlay_cuda")) return null
        // Without a matrix, the colors would be converted like those of old television.
        val subtitleFilters = listOf("scale=out_color_matrix=bt709:out_range=tv", "format=yuva420p", "hwupload")
        val filter = "overlay_cuda=repeatlast=0"
        // Jellyfin added this option together with transparent pictures on nv12. Others need the same planes in both.
        if (context.ffmpeg.hasOption("overlay_cuda", "alpha_format")) return HardwareOverlay(subtitleFilters, filter)
        if (!context.ffmpeg.hasFilter("scale_cuda")) return null
        return HardwareOverlay(
            subtitleFilters = subtitleFilters,
            filter = "$filter,scale_cuda=format=nv12",
            videoFilters = listOf("scale_cuda=format=yuv420p"),
        )
    }

    /** Of the busier one of both units, as conversions rarely need the rest of the card. */
    override suspend fun readLoad(device: HardwareDevice): Float? {
        val uuid = device.id.removePrefix(ID_PREFIX).takeIf { it.startsWith("GPU-") } ?: return null
        val report = nvidiaSmi.run(listOf("-q", "-d", "UTILIZATION", "-i", uuid)) ?: return null
        return BUSY_UNIT.findAll(report).maxOfOrNull { it.groupValues[1].toInt() / 100f }
    }
}

/** @param busId like 00000000:01:00.0, where Linux has four digits less in front. */
private fun findRenderNode(busId: String): String? =
    findRenderNodes()
        .find { node ->
            val address = runCatching { Path.of("/sys/class/drm/${node.path.name}/device").toRealPath().name }.getOrNull()
            address != null && busId.endsWith(address, ignoreCase = true)
        }?.path
        ?.toString()

private suspend fun runNvidiaSmi(arguments: List<String>): String? =
    withContext(IO) {
        try {
            val process = ProcessBuilder(listOf("nvidia-smi") + arguments).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            try {
                val isDone = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (isDone && process.exitValue() == 0) process.inputStream.bufferedReader().readText() else null
            } finally {
                process.destroyForcibly()
            }
        } catch (_: IOException) {
            // Most computers don't have it.
            null
        }
    }
