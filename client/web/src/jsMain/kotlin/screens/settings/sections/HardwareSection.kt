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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.HardwareStep
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareFailure
import anystream.models.api.HardwareStatus
import anystream.presentation.server.hardwareStepsLabel
import anystream.presentation.server.videoCodecLabel
import anystream.screens.settings.SettingsSubheading
import anystream.util.relativeTimeAgo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.backgroundColor
import org.jetbrains.compose.web.css.fontWeight
import org.jetbrains.compose.web.css.gap
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.css.rgba
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Table
import org.jetbrains.compose.web.dom.Tbody
import org.jetbrains.compose.web.dom.Td
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Th
import org.jetbrains.compose.web.dom.Thead
import org.jetbrains.compose.web.dom.Tr
import org.jetbrains.compose.web.dom.Ul
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

private val REFRESH_INTERVAL = 5.seconds
private const val ENABLED = "hardware.enabled"

/** By the name that ffmpeg has for them, the most common first. */
private val CODEC_DESCRIPTIONS = mapOf(
    "h264" to "Most videos",
    "hevc" to "H.265, most 4K videos",
    "av1" to "Newer web videos",
    "vp9" to "Web videos",
    "mpeg2video" to "DVDs and TV recordings",
    "vc1" to "Some older Blu-ray discs",
)

/** The graphics cards, what they can do and what they couldn't. The settings for them are next to it. */
@Composable
internal fun HardwareCards() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val status = rememberLoaded(REFRESH_INTERVAL) { client.admin.getHardware() }
    val isTurnedOn = rememberLoaded(REFRESH_INTERVAL) { client.settings.get(ENABLED).value != "false" }
    var isBusy by remember { mutableStateOf(false) }

    LoadingState(status, "Couldn't load your hardware.")
    val hardware = status.value ?: return
    Devices(hardware, isTurnedOn.value != false, isBusy) {
        if (isBusy) return@Devices
        isBusy = true
        scope.launch {
            try {
                client.admin.detectHardware()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show("Couldn't check your hardware. Try again.", ToastLevel.Error)
            } finally {
                isBusy = false
            }
            status.load()
        }
    }
    if (hardware.failures.isNotEmpty()) FailureList(hardware)
}

@Composable
private fun Devices(
    hardware: HardwareStatus,
    isTurnedOn: Boolean,
    isBusy: Boolean,
    onCheckAgain: () -> Unit,
) {
    hardware.summary(isTurnedOn)?.let { P({ attr("role", "status") }) { Text(it) } }
    hardware.devices.forEach { device -> key(device.id) { DeviceCard(device) } }
    SettingsButton(
        text = if (hardware.isDetecting) "Checking…" else "Check again",
        isEnabled = hardware.isEnabled && !hardware.isDetecting && !isBusy,
        onClick = onCheckAgain,
    )
}

/** Null when the devices tell everything. */
internal fun HardwareStatus.summary(isTurnedOn: Boolean): String? =
    when {
        !isEnabled && isTurnedOn -> "Hardware acceleration is off in the server configuration. Your CPU transcodes all videos."
        !isEnabled -> "Hardware acceleration is off. Your CPU transcodes all videos."
        isDetecting -> "Checking your hardware. This can take a minute, and you can keep watching."
        ffmpegVersion == null -> "FFmpeg didn't start, so videos can't be transcoded. Check the path to FFmpeg."
        devices.none { it.isWorking } -> "No supported graphics hardware found. Your CPU transcodes all videos."
        else -> null
    }

@Composable
private fun DeviceCard(device: HardwareDeviceStatus) {
    var showsProblems by remember { mutableStateOf(false) }
    Section({
        classes("rounded-3", "p-3", "mb-3")
        attr("aria-label", device.name)
        style { backgroundColor(rgba(255, 255, 255, 0.04)) }
    }) {
        Div({
            classes("d-flex", "flex-wrap", "align-items-center")
            style { gap(8.px) }
        }) {
            Span({ style { fontWeight(600) } }) { Text(device.name) }
            if (!device.isWorking) Span({ classes("badge", "text-bg-warning") }) { Text("Not working") }
        }
        val state = listOfNotNull(
            device.conversionsLabel().takeIf { device.isWorking },
            device.load?.let { "${(it * 100).roundToInt()}% busy" },
            device.driver?.let { "driver $it" },
        )
        Div({ classes("as-setting-hint") }) { Text(state.joinToString(" · ")) }
        device.hint?.let { P({ classes("mt-2", "mb-0") }) { Text(it) } }
        if (device.isWorking) {
            CodecTable(device.codecRows())
            val (hardware, processor) = OTHER_STEPS.partition { it in device.steps }
            if (hardware.isNotEmpty()) StepLine("Also handles", hardware)
            if (processor.isNotEmpty()) StepLine("Handled by the CPU", processor)
        }
        if (device.problems.isNotEmpty()) {
            Div({ classes("mt-3") }) {
                SettingsButton(
                    text = if (showsProblems) "Hide unsupported features" else "Unsupported features (${device.problems.size})",
                ) { showsProblems = !showsProblems }
            }
            if (showsProblems) ProblemList(device.problems)
        }
    }
}

private val OTHER_STEPS = HardwareStep.entries - HardwareStep.DECODE - HardwareStep.ENCODE

@Composable
private fun StepLine(
    label: String,
    steps: List<HardwareStep>,
) {
    Div({ classes("small") }) {
        Span({ classes("text-secondary") }) { Text("$label: ") }
        Text(hardwareStepsLabel(steps.toSet()).orEmpty())
    }
}

/** What FFmpeg reported, for those who look for the cause. */
@Composable
private fun ProblemList(problems: Map<String, String>) {
    Ul({ classes("list-unstyled", "mt-2", "mb-0") }) {
        problems.forEach { (name, problem) ->
            Li({ classes("small", "mb-2") }) {
                Div { Text(name) }
                Div({
                    classes("text-secondary")
                    style {
                        property("overflow-wrap", "anywhere")
                        property("white-space", "pre-line")
                    }
                }) { Text(problem) }
            }
        }
    }
}

@Composable
private fun CodecTable(rows: List<CodecRow>) {
    Table({ classes("table", "table-sm", "as-codec-table", "mt-3") }) {
        Thead {
            Tr {
                listOf("Codec", "Decoding", "Encoding").forEach { title ->
                    Th({
                        classes("as-setting-hint")
                        attr("scope", "col")
                    }) { Text(title) }
                }
            }
        }
        Tbody {
            rows.forEach { row ->
                Tr {
                    Th({ attr("scope", "row") }) { Text(row.name) }
                    Td { Text(row.decodes ?: "No") }
                    Td { Text(if (row.isEncoded) "Yes" else "No") }
                }
            }
        }
    }
}

internal data class CodecRow(
    val name: String,
    /** With how many bits, null when it can't be decoded. */
    val decodes: String?,
    val isEncoded: Boolean,
)

internal fun HardwareDeviceStatus.codecRows(): List<CodecRow> {
    val decoded = decoders.groupBy({ it.substringBefore(' ') }, { it.substringAfter(' ', missingDelimiterValue = "") })
    val encoded = encoders.map { it.substringBefore('_') }.toSet()
    return (CODEC_DESCRIPTIONS.keys + decoded.keys).filter { it in decoded || it in encoded }.map { codec ->
        CodecRow(videoCodecLabel(codec), decoded[codec]?.let(::decodedLabel), codec in encoded)
    }
}

/** @param variants empty for the usual one with 8 bits, as the server names them. */
private fun decodedLabel(variants: List<String>): String {
    val depths = listOfNotNull("8".takeIf { "" in variants }, "10".takeIf { "10 bit" in variants })
    return listOfNotNull(
        depths.takeIf { it.isNotEmpty() }?.let { "${it.joinToString(" and ")} bit" },
        "interlaced".takeIf { it in variants },
    ).joinToString()
}

private fun HardwareDeviceStatus.conversionsLabel(): String {
    val limit = maxConversions?.let { " of $it max" }.orEmpty()
    return when (running) {
        0 -> "Ready"
        1 -> "Transcoding 1 video$limit"
        else -> "Transcoding $running videos$limit"
    }
}

@Composable
private fun FailureList(status: HardwareStatus) {
    SettingsSubheading("Recent failures")
    P({ classes("as-setting-hint") }) {
        Text("Playback continued with less hardware acceleration. The server tries again within an hour, or when you check your hardware.")
    }
    Ul({
        classes("list-unstyled", "mb-3")
        attr("aria-label", "Recent failures")
    }) {
        status.failures.forEach { failure ->
            val device = status.devices.find { it.id == failure.deviceId }?.name ?: failure.deviceId
            SettingsRow(
                title = failure.fileName,
                details = listOf("${relativeTimeAgo(failure.time.toEpochMilliseconds())} · $device", failure.consequence()),
                problem = failure.reason,
            )
        }
    }
}

internal fun HardwareFailure.consequence(): String {
    val steps = hardwareStepsLabel(avoidedSteps) ?: return "The hardware was transcoding too many videos"
    return "Turned off for now: $steps"
}
