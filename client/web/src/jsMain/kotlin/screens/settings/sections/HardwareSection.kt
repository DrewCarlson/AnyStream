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
import anystream.components.DialogFrame
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.models.HardwareStep
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareFailure
import anystream.models.api.HardwareStatus
import anystream.presentation.server.CodecRow
import anystream.presentation.server.CodecState
import anystream.presentation.server.acceleratorLabel
import anystream.presentation.server.codecNotes
import anystream.presentation.server.codecRows
import anystream.presentation.server.hardwareCheckLabel
import anystream.presentation.server.hardwareStepsLabel
import anystream.presentation.server.usesCpu
import anystream.screens.DialogSelect
import anystream.screens.settings.SettingsSubheading
import anystream.util.relativeTimeAgo
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.backgroundColor
import org.jetbrains.compose.web.css.fontWeight
import org.jetbrains.compose.web.css.gap
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.css.rgba
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Table
import org.jetbrains.compose.web.dom.Tbody
import org.jetbrains.compose.web.dom.Td
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.Th
import org.jetbrains.compose.web.dom.Thead
import org.jetbrains.compose.web.dom.Tr
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLTextAreaElement
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

private val REFRESH_INTERVAL = 5.seconds
private const val ENABLED = "hardware.enabled"

/** Video accelerators, their capabilities and recent failures. */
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
    // The server configuration is only the reason when the setting is known to be on.
    Devices(hardware, isTurnedOn.value == true, isBusy) {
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
    hardware.summary(isTurnedOn)?.let { summary ->
        P({
            attr("role", "status")
            classes("d-flex", "align-items-center", "gap-2")
        }) {
            if (hardware.usesCpu) {
                BiIcon("bi-cpu")
            }
            Text(summary)
        }
    }
    if (!hardware.isEnabled) return
    hardware.devices.forEach { device -> key(device.id) { DeviceCard(hardware, device) } }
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
        devices.none { it.isWorking } -> "No supported video accelerator found. Your CPU transcodes all videos."
        else -> null
    }

@Composable
private fun DeviceCard(
    hardware: HardwareStatus,
    device: HardwareDeviceStatus,
) {
    var showsProblems by remember(device.id) { mutableStateOf(false) }
    Section({
        classes("rounded-3", "p-3", "mb-3")
        attr("aria-label", device.name)
        style { backgroundColor(rgba(255, 255, 255, 0.04)) }
    }) {
        Div({
            classes("d-flex", "flex-wrap", "align-items-center")
            style { gap(8.px) }
        }) {
            val icon = when (device.isIntegrated) {
                true -> "bi-cpu"
                false -> "bi-gpu-card"
                null -> "bi-camera-video"
            }
            BiIcon(icon, listOf("fs-5", "text-secondary"))
            Span({ style { fontWeight(600) } }) { Text(device.name) }
            if (!device.isWorking) Span({ classes("badge", "text-bg-warning") }) { Text("Not working") }
            if (device.problems.isNotEmpty()) {
                Div({ classes("ms-auto") }) {
                    SettingsButton("Check details (${device.problems.size})", label = "Check details for ${device.name}") {
                        showsProblems = true
                    }
                }
            }
        }
        val state = listOfNotNull(
            device.acceleratorLabel,
            device.conversionsLabel().takeIf { device.isWorking },
            device.load?.let { "${(it * 100).roundToInt()}% busy" },
            device.driver?.let { "driver $it" },
        )
        Div({ classes("as-setting-hint") }) { Text(state.joinToString(" · ")) }
        device.hint?.let { P({ classes("mt-2", "mb-0") }) { Text(it) } }
        if (device.isWorking) {
            val rows = hardware.codecRows(device)
            CodecTable(rows)
            hardware.codecNotes(rows).forEach { note ->
                P({ classes("as-setting-hint", "mb-2") }) { Text(note) }
            }
            val (accelerated, processor) = OTHER_STEPS.partition { it in device.steps }
            if (accelerated.isNotEmpty()) StepLine("Also handles", accelerated)
            if (processor.isNotEmpty()) StepLine("Handled by the CPU", processor)
        }
        if (showsProblems && device.problems.isNotEmpty()) {
            HardwareCheckDialog(device) { showsProblems = false }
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

@Composable
private fun HardwareCheckDialog(
    device: HardwareDeviceStatus,
    onClose: () -> Unit,
) {
    val checks = device.problems.keys.map { it to hardwareCheckLabel(it) }
    var selected by remember(device.id) { mutableStateOf(checks.first().first) }
    val check = selected.takeIf { it in device.problems } ?: checks.first().first
    val output = device.problems.getValue(check)
    var field by remember { mutableStateOf<HTMLTextAreaElement?>(null) }
    var copyResult by remember(check, output) { mutableStateOf<String?>(null) }

    DialogFrame("Hardware check details", onClose, attrs = { classes("as-hardware-dialog") }) {
        Div({ classes("as-dialog-content") }) {
            H2({ classes("mb-1") }) { Text("Hardware check details") }
            Div({ classes("as-setting-hint") }) { Text(device.name) }
            if (checks.size > 1) {
                DialogSelect("Check", checks, check) { selected = it }
            } else {
                H3 { Text(checks.first().second) }
            }
            key(check) {
                TextArea(output) {
                    classes("as-check-output")
                    attr("aria-label", "FFmpeg output")
                    attr("readonly", "")
                    ref { element ->
                        field = element
                        onDispose { field = null }
                    }
                }
            }
            Div({ classes("d-flex", "align-items-center", "flex-wrap", "gap-2") }) {
                SettingsButton("Copy output") {
                    field?.let {
                        it.focus()
                        it.select()
                        copyResult = if (document.execCommand("copy")) "Copied" else "Select and copy the text above."
                    }
                }
                copyResult?.let { result -> Span({ attr("role", "status") }) { Text(result) } }
                Div({ classes("ms-auto") }) { SettingsButton("Close", onClick = onClose) }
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
                    Td { CodecLabel(row.decoding, row.depths) }
                    Td { CodecLabel(row.encoding) }
                }
            }
        }
    }
}

@Composable
private fun CodecLabel(
    state: CodecState,
    depths: String? = null,
) {
    if (depths != null && (state == CodecState.ENABLED || state == CodecState.SUPPORTED)) {
        Text(depths)
        return
    }
    Span({ classes("as-codec-state", "is-${state.name.lowercase()}") }) { Text(state.label) }
    if (depths != null && state == CodecState.DISABLED) Div({ classes("as-setting-hint") }) { Text(depths) }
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
