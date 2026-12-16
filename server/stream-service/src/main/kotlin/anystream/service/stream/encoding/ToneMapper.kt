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

import anystream.models.DynamicRange
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.writeText
import kotlin.math.exp
import kotlin.math.pow

/** The brightness of paper and similar surfaces in HDR video, in nits. */
private const val REFERENCE_WHITE = 203.0

/** The brightest highlights that are still distinguished, relative to [REFERENCE_WHITE]. */
private const val PEAK = 4000 / REFERENCE_WHITE

/** Everything darker keeps its brightness, relative to [REFERENCE_WHITE]. */
private const val KNEE = 0.3

/** Points per side, more make no visible difference. */
private const val TABLE_SIZE = 33

private typealias Matrix = List<DoubleArray>

private val BT2020_TO_BT709: Matrix = listOf(
    doubleArrayOf(1.660491, -0.587641, -0.072850),
    doubleArrayOf(-0.124550, 1.132900, -0.008349),
    doubleArrayOf(-0.018151, -0.100579, 1.118730),
)
private val BT2020_LUMA = doubleArrayOf(0.2627, 0.6780, 0.0593)
private val BT709_LUMA = doubleArrayOf(0.2126, 0.7152, 0.0722)

/** Dolby's IPT with 2% crosstalk, to PQ encoded cone responses. */
private val IPT_TO_LMS: Matrix = listOf(
    doubleArrayOf(1.0, 0.097569, 0.205226),
    doubleArrayOf(1.0, -0.113876, 0.133217),
    doubleArrayOf(1.0, 0.032615, -0.676887),
)
private const val CROSSTALK = 0.02
private val LMS_TO_BT2020: Matrix = listOf(
    doubleArrayOf(3.064419, -2.165977, 0.101558),
    doubleArrayOf(-0.656121, 1.785541, -0.129437),
    doubleArrayOf(0.017363, -0.047252, 1.030043),
)

/**
 * Shows HDR video on other screens. The conversion is a table for ffmpeg's lut3d filter, which looks the
 * same in every build. The other filters depend on the version, optional libraries and the mastering data
 * of the file, and most of them turn white into grey.
 */
internal object ToneMapper {
    private val tables = listOf(DynamicRange.HDR10, DynamicRange.HLG, DynamicRange.DOLBY_VISION)
        .associateWith { lazy { createTable(it) } }

    /** Has to be the first filter, as the others reject video that is tagged as IPT. */
    fun createInputFilter(range: DynamicRange): String? =
        when (range) {
            DynamicRange.SDR -> null
            DynamicRange.DOLBY_VISION -> "setparams=colorspace=bt2020nc:range=pc"
            else -> "setparams=colorspace=bt2020nc"
        }

    /** For hardware, which has to know everything about the colors. The metadata of Dolby Vision replaces what is set here. */
    fun createHardwareFilter(range: DynamicRange): String? =
        when (range) {
            DynamicRange.HDR10, DynamicRange.DOLBY_VISION -> KEEP_HDR10
            DynamicRange.HLG -> "setparams=color_primaries=bt2020:color_trc=arib-std-b67:colorspace=bt2020nc"
            DynamicRange.SDR -> null
        }

    /** Encoders would write it into the SDR video. */
    val REMOVE_HDR_METADATA = listOf(
        "sidedata=mode=delete:type=MASTERING_DISPLAY_METADATA",
        "sidedata=mode=delete:type=CONTENT_LIGHT_LEVEL",
    )

    /** For HDR10 that isn't converted, not every encoder gets these from the file. */
    const val KEEP_HDR10 = "setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc"

    /** The filters that turn video with this [range] into SDR, using a file that is written to [directory]. */
    fun createFilters(
        range: DynamicRange,
        directory: Path,
    ): List<String> {
        val table = tables[range] ?: return emptyList()
        val file = directory.resolve("${range.name.lowercase()}.cube").apply { writeText(table.value) }
        return listOf(
            "scale=in_color_matrix=bt2020:out_range=pc",
            "format=gbrp10le",
            "lut3d=file=${file.toString().escapeForFilter()}",
            "scale=out_color_matrix=bt709:out_range=tv",
            "format=yuv420p",
            "setparams=color_primaries=bt709:color_trc=bt709:colorspace=bt709:range=tv",
        ) + REMOVE_HDR_METADATA
    }

    private fun createTable(range: DynamicRange): String =
        buildString {
            appendLine("LUT_3D_SIZE $TABLE_SIZE")
            val steps = List(TABLE_SIZE) { it / (TABLE_SIZE - 1.0) }
            for (blue in steps) {
                for (green in steps) {
                    for (red in steps) {
                        val light = toLight(range, doubleArrayOf(red, green, blue))
                        appendLine(toSdr(light).joinToString(" ") { "%.5f".format(Locale.ROOT, it) })
                    }
                }
            }
        }

    /** Linear BT.2020 light, where 1 is [REFERENCE_WHITE]. */
    private fun toLight(
        range: DynamicRange,
        signal: DoubleArray,
    ): DoubleArray =
        when (range) {
            DynamicRange.HLG -> {
                val scene = signal.map(::decodeHlg).toDoubleArray()
                // As shown by a display with 1000 nits.
                val gain = 1000 / REFERENCE_WHITE * dot(BT2020_LUMA, scene).pow(0.2)
                scene.scale(gain)
            }

            DynamicRange.DOLBY_VISION -> {
                toLightFromIpt(signal)
            }

            else -> {
                signal.map(::decodePq).toDoubleArray()
            }
        }

    /**
     * Profile 5 stores IPT instead of YCbCr. The dynamic metadata that refines each scene isn't applied, as
     * ffmpeg can't do so without a GPU, so the brightness of some scenes is slightly off.
     */
    private fun toLightFromIpt(signal: DoubleArray): DoubleArray {
        // Undo the conversion to RGB that ffmpeg did.
        val intensity = dot(BT2020_LUMA, signal)
        val (red, _, blue) = signal
        val ipt = doubleArrayOf(intensity, (blue - intensity) / 1.8814, (red - intensity) / 1.4746)
        val mixed = IPT_TO_LMS.multiply(ipt).map(::decodePq)
        val lms = mixed.map { (it - CROSSTALK * mixed.sum()) / (1 - 3 * CROSSTALK) }.toDoubleArray()
        return LMS_TO_BT2020.multiply(lms)
    }

    private fun toSdr(light: DoubleArray): DoubleArray {
        val color = BT2020_TO_BT709.multiply(light)
        val luma = dot(BT709_LUMA, color)
        if (luma <= 0) return DoubleArray(3)
        // Colors that SDR doesn't have lose saturation instead of changing their hue.
        val lowest = color.min()
        val saturation = if (lowest < 0) luma / (luma - lowest) else 1.0
        val visible = color.map { luma + (it - luma) * saturation }.toDoubleArray()
        val brightest = visible.max()
        return visible
            .scale(compress(brightest).coerceAtMost(1.0) / brightest)
            .map { it.coerceIn(0.0, 1.0).pow(1 / 2.4) }
            .toDoubleArray()
    }

    /** The Möbius curve, a straight line up to [KNEE] that then bends to reach 1 at [PEAK]. */
    private fun compress(value: Double): Double {
        if (value <= KNEE) return value
        val a = -KNEE * KNEE * (PEAK - 1) / (KNEE * KNEE - 2 * KNEE + PEAK)
        val b = (KNEE * KNEE - 2 * KNEE * PEAK + PEAK) / (PEAK - 1)
        return (b * b + 2 * b * KNEE + KNEE * KNEE) / (b - a) * (value + a) / (value + b)
    }

    private fun decodePq(signal: Double): Double {
        val power = signal.coerceIn(0.0, 1.0).pow(1 / 78.84375)
        val light = (power - 0.8359375).coerceAtLeast(0.0) / (18.8515625 - 18.6875 * power)
        return light.pow(1 / 0.1593017578125) * 10_000 / REFERENCE_WHITE
    }

    private fun decodeHlg(signal: Double): Double =
        if (signal <= 0.5) signal * signal / 3 else (exp((signal - 0.55991073) / 0.17883277) + 0.28466892) / 12

    private fun dot(
        a: DoubleArray,
        b: DoubleArray,
    ): Double = a.indices.sumOf { a[it] * b[it] }

    private fun Matrix.multiply(vector: DoubleArray): DoubleArray = DoubleArray(3) { dot(this[it], vector) }

    private fun DoubleArray.scale(factor: Double): DoubleArray = DoubleArray(size) { this[it] * factor }
}

/** Options and the list of filters are parsed one after the other, and both remove one level of escaping. */
internal fun String.escapeForFilter(): String =
    replace("""[\\':]""".toRegex(), """\\$0""")
        .replace("""[\\'\[\],;]""".toRegex(), """\\$0""")
