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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.Avatar
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackSession
import anystream.models.TranscodeDecision
import anystream.models.TranscodeSession
import anystream.models.UserPublic
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.NetworkLinkType
import anystream.models.api.NetworkStats
import anystream.models.api.PlaybackSessions
import anystream.models.api.ServerStats
import anystream.models.toMediaItem
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsStatGrid
import anystream.screens.settings.SettingsSubheading
import anystream.screens.settings.StatCardData
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import web.cssom.Display
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

@Composable
fun ServerSection() {
    val client = LocalAnyStreamClient.current
    val serverUrl by client.core.serverUrlFlow.collectAsState()
    val stats by client.admin.serverStats.collectAsState(ServerStats())

    val host = remember(serverUrl) {
        serverUrl
            ?.removePrefix("https://")
            ?.removePrefix("http://")
            ?: "local"
    }
    val uptimeLabel = remember(stats.processUptime) { formatUptime(stats.processUptime) }

    SettingsSection(
        title = "Server health",
        subtitle = "$host · $uptimeLabel",
    ) {
        SettingsStatGrid(statCards(stats))

        SettingsSubheading("Active streams")
        ActiveStreamsTable()

        PlaybackStatistics()
    }
}

private fun statCards(stats: ServerStats): List<StatCardData> =
    listOf(
        StatCardData(
            label = "CPU",
            value = "${stats.cpu.utilizationPercent.roundToInt()}%",
            sub = cpuSubtitle(stats),
        ),
        StatCardData(
            label = "RAM",
            value = "${formatBytes(stats.memory.usedBytes)} / ${formatBytes(stats.memory.totalBytes)}",
            sub = ramSubtitle(stats),
        ),
        StatCardData(
            label = "Storage",
            value = "${formatBytes(stats.storage.totalBytes - stats.storage.availableBytes)} / ${formatBytes(stats.storage.totalBytes)}",
            sub = "${formatBytes(stats.storage.availableBytes)} free",
        ),
        StatCardData(
            label = "Network",
            value = "${formatBitrate(stats.network.bytesPerSecondReceived)} ↓ ${formatBitrate(stats.network.bytesPerSecondSent)} ↑",
            sub = networkSubtitle(stats.network),
        ),
    )

private fun cpuSubtitle(stats: ServerStats): String {
    val name = stats.cpu.name.ifBlank { "CPU" }
    val cores = "${stats.cpu.physicalCores}c / ${stats.cpu.logicalCores}t"
    return "$name · $cores"
}

private fun ramSubtitle(stats: ServerStats): String {
    val total = stats.memory.totalBytes
    if (total <= 0L) return ""
    val usedPct = (stats.memory.usedBytes.toDouble() / total * 100).roundToInt()
    val process = formatBytes(stats.memory.processBytes)
    return "$usedPct% used · $process by AnyStream"
}

private fun networkSubtitle(net: NetworkStats): String {
    if (net.interfaceName.isBlank()) return "offline"
    val speed = formatLinkSpeed(net.linkSpeedBps)
    val typeLabel = when (net.linkType) {
        NetworkLinkType.WIFI -> "Wi-Fi"
        NetworkLinkType.ETHERNET -> "LAN"
        NetworkLinkType.LOOPBACK -> "loopback"
        NetworkLinkType.UNKNOWN -> ""
    }
    return listOf(net.interfaceName, speed, typeLabel)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = listOf("B", "KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    val formatted = when {
        value >= 100 -> value.roundToInt().toString()
        value >= 10 -> ((value * 10).roundToInt() / 10.0).toString()
        else -> ((value * 100).roundToInt() / 100.0).toString()
    }
    return "$formatted ${units[unitIndex]}"
}

private fun formatLinkSpeed(bps: Long): String {
    if (bps <= 0L) return ""
    return when {
        bps >= 1_000_000_000L -> "${bps / 1_000_000_000L} Gbps"
        bps >= 1_000_000L -> "${bps / 1_000_000L} Mbps"
        bps >= 1_000L -> "${bps / 1_000L} Kbps"
        else -> "$bps bps"
    }
}

private fun formatBitrate(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "0 bps"
    val bitsPerSec = bytesPerSec * 8.0
    val (value, unit) = when {
        bitsPerSec >= 1_000_000_000.0 -> bitsPerSec / 1_000_000_000.0 to "Gbps"
        bitsPerSec >= 1_000_000.0 -> bitsPerSec / 1_000_000.0 to "Mbps"
        bitsPerSec >= 1_000.0 -> bitsPerSec / 1_000.0 to "Kbps"
        else -> bitsPerSec to "bps"
    }
    val formatted = when {
        value >= 100 -> value.roundToInt().toString()
        value >= 10 -> ((value * 10).roundToInt() / 10.0).toString()
        else -> ((value * 100).roundToInt() / 100.0).toString()
    }
    return "$formatted $unit"
}

private fun formatUptime(duration: Duration): String {
    if (duration <= 1.minutes) return "just started"
    val totalSeconds = duration.inWholeMilliseconds / 1000
    val days = totalSeconds / 86_400
    val hours = (totalSeconds % 86_400) / 3600
    val minutes = (totalSeconds % 3600) / 60
    return when {
        days > 0 -> "online for ${days}d ${hours}h"
        hours > 0 -> "online for ${hours}h ${minutes}m"
        minutes > 0 -> "online for ${minutes}m"
        else -> "online for ${totalSeconds}s"
    }
}

@Composable
private fun ActiveStreamsTable() {
    val client = LocalAnyStreamClient.current
    val sessions by client.admin.playbackSessions.collectAsState(PlaybackSessions())

    Div({
        classes("border", "rounded-3", "overflow-hidden")
    }) {
        val streams = sessions.sessions
        if (streams.isEmpty()) {
            Div({
                classes("text-center")
                style {
                    padding(24.px)
                    fontSize(13.px)
                    opacity(0.55)
                }
            }) { Text("No active streams") }
        } else {
            streams.forEachIndexed { index, stream ->
                val user = sessions.users[stream.state.userId] ?: return@forEachIndexed
                val lookup = sessions.mediaLookups[stream.state.metadataId] ?: return@forEachIndexed
                StreamRow(
                    user = user,
                    mediaLookup = lookup,
                    methodLabel = methodLabel(stream),
                    reasons = reasonsLabel(stream.reasons),
                    encoder = stream.transcode?.let(::encoderLabel),
                    hardwareSteps = stream.transcode?.hardwareSteps?.let(::hardwareStepsLabel),
                    isEncoding = stream.method == PlaybackMethod.HLS_PARTIAL || stream.method == PlaybackMethod.HLS_FULL,
                    showDivider = index < streams.size - 1,
                )
            }
        }
    }
}

private fun methodLabel(session: PlaybackSession): String {
    return when (session.method) {
        PlaybackMethod.DIRECT -> "Direct"
        PlaybackMethod.HLS_COPY -> "Copy"
        PlaybackMethod.HLS_PARTIAL -> partialLabel(session.transcode?.transcodeDecision)
        PlaybackMethod.HLS_FULL -> "Encoded"
        null -> "Unknown"
    }
}

/** Everything can be encoded, too, when another codec is left to try. */
internal fun partialLabel(decision: TranscodeDecision?): String =
    when {
        decision == TranscodeDecision.FULL -> "Encoded"
        decision?.shouldTranscodeVideo == true -> "Video encoded"
        else -> "Audio encoded"
    }

/** Null when the video isn't encoded. */
internal fun encoderLabel(transcode: TranscodeSession): String? {
    val encoder = transcode.videoEncoder ?: return null
    if (!transcode.isHardwareEncoded) return "Software"
    val name = when (val suffix = encoder.substringAfterLast('_')) {
        "qsv" -> "Quick Sync"
        "videotoolbox" -> "VideoToolbox"
        "rkmpp" -> "Rockchip"
        "vulkan" -> "Vulkan"
        "v4l2m2m" -> "Video4Linux"
        else -> suffix.uppercase()
    }
    val codec = encoder.substringBefore('_').takeIf { it != "h264" }?.uppercase()
    return "Hardware (${listOfNotNull(name, codec).joinToString()})"
}

internal fun reasonsLabel(reasons: Set<PlaybackReason>): String =
    reasons
        .joinToString { reason ->
            when (reason) {
                PlaybackReason.CONTAINER -> "file format"
                PlaybackReason.VIDEO_CODEC -> "video codec"
                PlaybackReason.VIDEO_PROFILE -> "video profile"
                PlaybackReason.VIDEO_LEVEL -> "video level"
                PlaybackReason.VIDEO_BIT_DEPTH -> "color depth"
                PlaybackReason.VIDEO_SIZE -> "resolution or frame rate"
                PlaybackReason.VIDEO_DYNAMIC_RANGE -> "HDR"
                PlaybackReason.VIDEO_TAG -> "video format tag"
                PlaybackReason.VIDEO_INTERLACED -> "interlaced video"
                PlaybackReason.VIDEO_ROTATION -> "rotated video"
                PlaybackReason.AUDIO_CODEC -> "audio codec"
                PlaybackReason.AUDIO_PROFILE -> "audio profile"
                PlaybackReason.AUDIO_CHANNELS -> "audio channels"
                PlaybackReason.AUDIO_TRACK -> "chosen audio track"
                PlaybackReason.AUDIO_MODE -> "night mode"
                PlaybackReason.KEYFRAMES -> "too few keyframes"
                PlaybackReason.QUALITY -> "quality chosen by the user"
                PlaybackReason.BANDWIDTH_LIMIT -> "bandwidth limit"
                PlaybackReason.SUBTITLES -> "image subtitles"
                PlaybackReason.STREAMED_SUBTITLES -> "subtitles for another device"
                PlaybackReason.PLAYER_FAILED -> "playback failed before"
            }
        }.replaceFirstChar(Char::uppercase)

@Composable
private fun StreamRow(
    user: UserPublic,
    mediaLookup: MediaLookupResponse,
    methodLabel: String,
    reasons: String,
    encoder: String?,
    hardwareSteps: String?,
    isEncoding: Boolean,
    showDivider: Boolean,
) {
    val (title, subtitle) = remember(mediaLookup) { streamLabels(mediaLookup, user.displayName) }

    Div({
        classes("align-items-center")
        if (showDivider) classes("border-bottom")
        style {
            display(DisplayStyle.Grid)
            gap(14.px)
            gridTemplateColumns("36px 1fr 140px 120px 32px")
            padding(14.px)
            fontSize(13.px)
        }
    }) {
        Avatar(user.displayName, size = 32)
        Div {
            Div({ style { fontWeight(600) } }) { Text(title) }
            Div({
                style {
                    fontSize(11.px)
                    opacity(0.55)
                }
            }) { Text(subtitle) }
        }
        Pill(tone = PillTone.Muted) { Text("Streaming") }
        Div({ style { fontSize(11.px) } }) {
            Div({ style { color(Color(if (isEncoding) "#ffb347" else "#7cf2a0")) } }) { Text(methodLabel) }
            encoder?.let { Div { Text(it) } }
            hardwareSteps?.let { Div({ style { opacity(0.72) } }) { Text("On the hardware: $it") } }
            if (reasons.isNotEmpty()) {
                Div({ style { opacity(0.55) } }) { Text(reasons) }
            }
        }
        A(attrs = { classes("as-iconbtn") }) {
            I({ classes("bi", "bi-three-dots") })
        }
    }
}

private fun streamLabels(
    lookup: MediaLookupResponse,
    fallback: String,
): Pair<String, String> =
    when (lookup) {
        is MovieResponse -> {
            val item = lookup.toMediaItem()
            item.contentTitle to (item.subtitle1 ?: fallback)
        }

        is EpisodeResponse -> {
            val item = lookup.toMediaItem(concise = true)
            val sub = listOfNotNull(
                item.subtitle1?.replace("Season ", "S"),
                item.subtitle2?.replace("Episode ", "E"),
            ).joinToString(" · ").ifBlank { fallback }
            item.contentTitle to sub
        }

        else -> {
            "Unknown" to fallback
        }
    }

enum class PillTone { Muted }

@Composable
fun Pill(
    tone: PillTone = PillTone.Muted,
    content: @Composable () -> Unit,
) {
    Span({
        classes("d-inline-flex", "align-items-center", "border", "rounded-pill")
        style {
            paddingLeft(10.px)
            paddingRight(10.px)
            paddingTop(4.px)
            paddingBottom(4.px)
            fontSize(11.px)
            when (tone) {
                PillTone.Muted -> {
                    backgroundColor(rgba(255, 255, 255, 0.04))
                    opacity(0.85)
                }
            }
        }
    }) { content() }
}
