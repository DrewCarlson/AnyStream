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
import androidx.compose.runtime.collectAsState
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
import anystream.models.Permission
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareFailure
import anystream.models.api.HardwareStatus
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsSubheading
import anystream.screens.settings.SettingsToggleRow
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
private const val PREFERRED_DEVICE = "hardware.preferred_device"
private const val MAX_CONVERSIONS = "hardware.max_conversions"
private const val TONE_MAPPING = "hardware.tone_mapping"
private const val DECODED_CODECS = "hardware.decoded_codecs"
private const val LOW_POWER = "hardware.low_power"
private val SETTINGS = listOf(ENABLED, PREFERRED_DEVICE, MAX_CONVERSIONS, TONE_MAPPING, DECODED_CODECS, LOW_POWER)
private const val ALL_CODECS = "all"

/** By the name that ffmpeg has for them, the most common first. */
private val CODEC_NAMES = mapOf(
    "h264" to "H.264",
    "hevc" to "HEVC",
    "av1" to "AV1",
    "vp9" to "VP9",
    "mpeg2video" to "MPEG-2",
    "vc1" to "VC-1",
)

private val CODEC_DESCRIPTIONS = mapOf(
    "h264" to "Most videos",
    "hevc" to "Also called H.265, most videos in 4K",
    "av1" to "Newer videos from the internet",
    "vp9" to "Videos from the internet",
    "mpeg2video" to "DVDs and television",
    "vc1" to "Some older Blu-rays",
)

/** The hardware that converts videos, for those who configure the server. */
@Composable
fun HardwareSection() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    SettingsSection(
        title = "Graphics hardware",
        subtitle = "Converts videos much faster than the processor, for devices that can't play the original.",
    ) {
        if (!Permission.check(Permission.ConfigureSystem, permissions.orEmpty())) {
            P { Text("You need the permission to configure the server.") }
            return@SettingsSection
        }
        val status = rememberLoaded(REFRESH_INTERVAL) { client.admin.getHardware() }
        val settings = rememberLoaded {
            SETTINGS.associateWith {
                client.settings
                    .get(it)
                    .value
                    .trim('"')
            }
        }
        var isChanging by remember { mutableStateOf(false) }

        fun change(
            failure: String,
            request: suspend () -> Unit,
        ) {
            if (isChanging) return
            isChanging = true
            scope.launch {
                try {
                    request()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    toaster.show(failure, ToastLevel.Error)
                } finally {
                    isChanging = false
                }
                status.load()
                settings.load()
            }
        }

        LoadingState(status, "The state of the hardware could not be loaded.")
        status.value?.let { hardware ->
            hardware.summary(isTurnedOn = settings.value?.get(ENABLED) != "false")?.let { P({ attr("role", "status") }) { Text(it) } }
            hardware.devices.forEach { device -> key(device.id) { DeviceCard(device) } }
            SettingsButton(
                text = if (hardware.isDetecting) "Checking…" else "Check again",
                isEnabled = hardware.isEnabled && !hardware.isDetecting && !isChanging,
            ) { change("The hardware could not be checked") { client.admin.detectHardware() } }
        }
        SettingsGroup("Settings") {
            LoadingState(settings, "The settings could not be loaded.")
            settings.value?.let { values ->
                HardwareSettings(values, status.value?.devices.orEmpty(), isEnabled = !isChanging) { key, value ->
                    change("The setting could not be saved") { client.settings.update(key, value) }
                }
            }
        }
        status.value?.takeIf { it.failures.isNotEmpty() }?.let { FailureList(it) }
    }
}

/** Null when the devices tell everything. */
internal fun HardwareStatus.summary(isTurnedOn: Boolean): String? =
    when {
        !isEnabled && isTurnedOn -> "The processor converts all videos, as the configuration of the server turns off the hardware."
        !isEnabled -> "The processor converts all videos, as the hardware is turned off below."
        isDetecting -> "Finding out what the hardware can do. This takes up to a minute, videos can be played meanwhile."
        ffmpegVersion == null -> "FFmpeg can't be started, so nothing can be converted."
        devices.none { it.isWorking } -> "The processor converts all videos, as no hardware was found that can do it."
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
            if (!device.isWorking) Span({ classes("badge", "text-bg-warning") }) { Text("Doesn't work") }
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
            if (hardware.isNotEmpty()) StepLine("Also does", hardware)
            if (processor.isNotEmpty()) StepLine("Left to the processor", processor)
        }
        if (device.problems.isNotEmpty()) {
            Div({ classes("mt-3") }) {
                SettingsButton(
                    text = if (showsProblems) "Hide what doesn't work" else "What doesn't work (${device.problems.size})",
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
        Text(steps.joinToString { it.label })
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
                listOf("Format", "Decodes", "Converts to").forEach { title ->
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
    return (CODEC_NAMES.keys + decoded.keys).filter { it in decoded || it in encoded }.map { codec ->
        CodecRow(CODEC_NAMES[codec] ?: codec, decoded[codec]?.let(::decodedLabel), codec in encoded)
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
    val limit = maxConversions?.let { " of at most $it" }.orEmpty()
    return when (running) {
        0 -> "Converts nothing now"
        1 -> "Converts 1 video$limit"
        else -> "Converts $running videos$limit"
    }
}

/** Null when the processor does everything. */
internal fun hardwareStepsLabel(steps: Set<HardwareStep>): String? =
    steps
        .sorted()
        .joinToString { it.label }
        .ifEmpty { null }

private val HardwareStep.label: String
    get() = when (this) {
        HardwareStep.DECODE -> "decoding"
        HardwareStep.DEINTERLACE -> "deinterlacing"
        HardwareStep.SCALE -> "scaling"
        HardwareStep.TONE_MAP -> "HDR to SDR"
        HardwareStep.OVERLAY -> "drawing subtitles"
        HardwareStep.ENCODE -> "encoding"
    }

@Composable
private fun HardwareSettings(
    values: Map<String, String>,
    devices: List<HardwareDeviceStatus>,
    isEnabled: Boolean,
    onChange: (key: String, value: String) -> Unit,
) {
    val isOn = values[ENABLED] != "false"
    SettingsToggleRow(
        label = "Use the graphics hardware",
        description = "Changes apply to the next video",
        checked = isOn,
        isEnabled = isEnabled,
    ) { onChange(ENABLED, "$it") }
    if (!isOn) return
    val working = devices.filter { it.isWorking }
    if (working.size > 1) {
        val preferred = values.getValue(PREFERRED_DEVICE)
        SelectRow(
            label = "Use first",
            description = "The others take over when it has too much to do",
            options = withCurrent(listOf("" to "The one with the least to do") + working.map { it.id to it.name }, preferred),
            selected = preferred,
            isEnabled = isEnabled,
        ) { onChange(PREFERRED_DEVICE, it) }
    }
    val limit = values.getValue(MAX_CONVERSIONS)
    SelectRow(
        label = "Videos at once on each graphics card",
        description = "The processor converts what is more than that",
        options = withCurrent(listOf("0" to "No limit") + listOf(1, 2, 3, 4, 6, 8, 12).map { "$it" to "$it" }, limit),
        selected = limit,
        isEnabled = isEnabled,
    ) { onChange(MAX_CONVERSIONS, it) }
    SettingsToggleRow(
        label = "Convert HDR with the hardware",
        description = "Turn it off when colors look wrong, the processor takes longer but is more exact",
        checked = values[TONE_MAPPING] != "false",
        isEnabled = isEnabled,
    ) { onChange(TONE_MAPPING, "$it") }
    if (working.any { device -> device.encoders.any { it.endsWith("_qsv") || it.endsWith("_vaapi") } }) {
        SelectRow(
            label = "Low power mode of Intel",
            description = "Another part of the chip, some models only have this one",
            options = listOf("auto" to "Where it is needed", "on" to "Always", "off" to "Never"),
            selected = values.getValue(LOW_POWER),
            isEnabled = isEnabled,
        ) { onChange(LOW_POWER, it) }
    }
    val decodable = CODEC_NAMES.keys.filter { codec -> working.any { device -> device.decoders.any { it.substringBefore(' ') == codec } } }
    if (decodable.isEmpty()) return
    SettingsSubheading("Formats that the hardware decodes")
    P({ classes("as-setting-hint") }) { Text("Turn off a format that causes errors or a broken picture.") }
    val chosen = parseCodecs(values.getValue(DECODED_CODECS))
    decodable.forEach { codec ->
        SettingsToggleRow(
            label = CODEC_NAMES.getValue(codec),
            description = CODEC_DESCRIPTIONS.getValue(codec),
            checked = codec in chosen,
            isEnabled = isEnabled,
        ) { isChosen -> onChange(DECODED_CODECS, formatCodecs(if (isChosen) chosen + codec else chosen - codec)) }
    }
}

internal fun parseCodecs(value: String): Set<String> =
    if (value.equals(ALL_CODECS, ignoreCase = true)) {
        CODEC_NAMES.keys
    } else {
        value
            .lowercase()
            .split(',')
            .map(String::trim)
            .toSet()
    }

internal fun formatCodecs(codecs: Set<String>): String =
    CODEC_NAMES.keys.filter { it in codecs }.let { if (it.size == CODEC_NAMES.size) ALL_CODECS else it.joinToString(",") }

@Composable
private fun FailureList(status: HardwareStatus) {
    SettingsSubheading("Recent failures")
    P({ classes("as-setting-hint") }) {
        Text("These videos went on with less help of the hardware. It is tried again within an hour, or when you check the hardware.")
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
    val steps = hardwareStepsLabel(avoidedSteps) ?: return "The hardware had too many videos at once"
    return "Not done by this hardware for now: $steps"
}
