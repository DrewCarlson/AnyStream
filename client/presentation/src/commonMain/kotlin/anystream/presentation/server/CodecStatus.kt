/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareStatus

enum class CodecState(
    val label: String,
) {
    ENABLED("Enabled"),
    DISABLED("Disabled"),
    UNSUPPORTED("Unsupported"),
    FAILED("Check failed"),
    CHECKING("Checking…"),
    SUPPORTED("Supported"),
}

data class CodecRow(
    val name: String,
    val depths: String?,
    val decoding: CodecState,
    val encoding: CodecState,
)

val HardwareStatus.usesCpu: Boolean
    get() = !isEnabled || (!isDetecting && ffmpegVersion != null && devices.none { it.isWorking })

val HardwareDeviceStatus.acceleratorLabel: String
    get() = when (isIntegrated) {
        true -> "Video engine built into the processor"
        false -> "Graphics card"
        null -> "Video accelerator"
    }

private val CODECS = listOf("h264", "hevc", "av1", "vp9", "mpeg2video", "vc1")

/** The check reports capabilities. Only settings decide which of them new streams can use. */
fun HardwareStatus.codecRows(device: HardwareDeviceStatus): List<CodecRow> {
    val decoded = device.decoders.groupBy({ it.substringBefore(' ') }, { it.substringAfter(' ', "") })
    val encoded = device.encoders.map { it.substringBefore('_') }.toSet()
    val failed = device.problems.keys
    val failedDecodes = failed.filter { it.startsWith("Decode ") }.map { it.removePrefix("Decode ").substringBefore(' ') }
    val failedEncodes = listOf("HEVC", "AV1").filter { it in failed }.map { it.lowercase() }
    val formats = decoded.keys + encoded + failedDecodes + failedEncodes

    fun state(
        supported: Boolean,
        enabled: Boolean?,
        checkFailed: Boolean,
    ) = when {
        isDetecting -> CodecState.CHECKING
        !supported && checkFailed -> CodecState.FAILED
        !supported -> CodecState.UNSUPPORTED
        !isEnabled || enabled == false -> CodecState.DISABLED
        enabled == null -> CodecState.SUPPORTED
        else -> CodecState.ENABLED
    }

    return (CODECS + formats).distinct().filter { it in formats }.map { codec ->
        val canEncode = if (codec == "hevc" || codec == "av1") efficientCodecsEnabled else true
        CodecRow(
            name = videoCodecLabel(codec),
            depths = decoded[codec]?.let(::decodedLabel),
            decoding = state(codec in decoded, enabledDecoders?.contains(codec), codec in failedDecodes),
            encoding = state(codec in encoded, canEncode, codec in failedEncodes),
        )
    }
}

fun HardwareStatus.codecNotes(rows: List<CodecRow>): List<String> =
    buildList {
        if (!isEnabled) return@buildList
        val encoders = rows.filter { it.encoding == CodecState.DISABLED }.joinToString(" and ") { it.name }
        if (encoders.isNotEmpty()) add("$encoders encoding requires “Use efficient codecs”.")
        val decoders = rows.filter { it.decoding == CodecState.DISABLED }.joinToString { it.name }
        if (decoders.isNotEmpty()) add("Hardware decoding is off for $decoders.")
    }

/** @param variants empty for the usual one with 8 bits, as the server names them. */
private fun decodedLabel(variants: List<String>): String {
    val depths = listOfNotNull("8".takeIf { "" in variants }, "10".takeIf { "10 bit" in variants })
    return listOfNotNull(
        depths.takeIf { it.isNotEmpty() }?.let { "${it.joinToString(" and ")} bit" },
        "interlaced".takeIf { it in variants },
    ).joinToString()
}

/** Keep FFmpeg's terminology in the report and use the same codec names as the table for its title. */
fun hardwareCheckLabel(check: String): String {
    if (check == "HEVC_HDR10") return "HEVC HDR10 encoding"
    if (check == "HEVC" || check == "AV1") return "$check encoding"
    if (!check.startsWith("Decode ")) return check
    val format = check.removePrefix("Decode ")
    val codec = videoCodecLabel(format.substringBefore(' '))
    val detail = format.substringAfter(' ', "").replace(" bit", "-bit")
    return listOf(codec, detail, "decoding").filter { it.isNotEmpty() }.joinToString(" ")
}
