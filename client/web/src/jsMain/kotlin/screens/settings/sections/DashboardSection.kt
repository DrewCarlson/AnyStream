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
import anystream.models.api.ServerStats
import anystream.models.toMediaItem
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsStatGrid
import anystream.screens.settings.StatCardData
import org.jetbrains.compose.web.dom.*
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

@Composable
fun DashboardSection() {
    val client = LocalAnyStreamClient.current
    val serverUrl by client.core.serverUrlFlow.collectAsState()
    val updates by client.admin.serverStats.collectAsState()
    val first = rememberLoaded { client.admin.getServerStats() }
    // The updates start with zeros and take a few seconds.
    val stats = updates.takeIf { it.memory.totalBytes > 0 } ?: first.value
    val host = serverUrl?.substringAfter("://")?.trimEnd('/')

    SettingsSection(
        title = "Dashboard",
        subtitle = listOfNotNull(host, stats?.let { formatUptime(it.processUptime) }).joinToString(" · "),
    ) {
        HealthOverview(hasDetails = false)
        SettingsGroup("Playing now") { ActiveStreams() }
        SettingsGroup("System") {
            if (stats == null && first.hasFailed) {
                LoadingState(first, "The state of the server could not be loaded.")
            } else {
                SettingsStatGrid(stats?.let(::statCards), count = 4)
            }
        }
    }
}

private fun statCards(stats: ServerStats): List<StatCardData> =
    listOf(
        StatCardData(
            label = "Processor",
            value = "${stats.cpu.utilizationPercent.roundToInt()}%",
            sub = cpuSubtitle(stats),
        ),
        StatCardData(
            label = "Memory",
            value = "${formatMemory(stats.memory.usedBytes)} of ${formatMemory(stats.memory.totalBytes)}",
            sub = "${formatMemory(stats.memory.processBytes)} by AnyStream",
        ),
        StatCardData(
            label = "Storage",
            value = "${formatBytes(stats.storage.availableBytes)} free",
            sub = "of ${formatBytes(stats.storage.totalBytes)}",
        ),
        StatCardData(
            label = "Network",
            // Sending is what a server for videos mostly does.
            value = "${formatBitrate(stats.network.bytesPerSecondSent)} sent",
            sub = "${formatBitrate(stats.network.bytesPerSecondReceived)} received · ${networkSubtitle(stats.network)}",
        ),
    )

private fun cpuSubtitle(stats: ServerStats): String {
    val cores = stats.cpu.physicalCores
    return listOf(stats.cpu.name, if (cores == 1) "1 core" else "$cores cores").filter { it.isNotBlank() }.joinToString(" · ")
}

private fun networkSubtitle(net: NetworkStats): String {
    if (net.interfaceName.isBlank()) return "Not connected"
    val typeLabel = when (net.linkType) {
        NetworkLinkType.WIFI -> "Wi-Fi"
        NetworkLinkType.ETHERNET -> "Cable"
        NetworkLinkType.LOOPBACK -> "Only this computer"
        NetworkLinkType.UNKNOWN -> net.interfaceName
    }
    return listOf(typeLabel, formatLinkSpeed(net.linkSpeedBps))
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}

internal fun formatBytes(bytes: Long): String = formatSize(bytes, 1000.0)

/** Memory is sold in powers of two, unlike disks. */
private fun formatMemory(bytes: Long): String = formatSize(bytes, 1024.0)

private fun formatSize(
    bytes: Long,
    step: Double,
): String {
    if (bytes <= 0L) return "0 B"
    val units = listOf("B", "KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= step && unitIndex < units.lastIndex) {
        value /= step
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
        bps >= 1_000L -> "${bps / 1_000L} kbps"
        else -> "$bps bps"
    }
}

private fun formatBitrate(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "0 bps"
    val bitsPerSec = bytesPerSec * 8.0
    val (value, unit) = when {
        bitsPerSec >= 1_000_000_000.0 -> bitsPerSec / 1_000_000_000.0 to "Gbps"
        bitsPerSec >= 1_000_000.0 -> bitsPerSec / 1_000_000.0 to "Mbps"
        bitsPerSec >= 1_000.0 -> bitsPerSec / 1_000.0 to "kbps"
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
    if (duration <= 1.minutes) return "Just started"
    val days = duration.inWholeDays
    val hours = duration.inWholeHours % 24
    val minutes = duration.inWholeMinutes % 60
    return when {
        days > 0 -> "Running for $days d $hours h"
        hours > 0 -> "Running for $hours h $minutes min"
        else -> "Running for $minutes min"
    }
}

@Composable
private fun ActiveStreams() {
    val client = LocalAnyStreamClient.current
    val sessions by client.admin.playbackSessions.collectAsState()
    val streams = sessions.sessions.mapNotNull { session ->
        val user = sessions.users[session.state.userId] ?: return@mapNotNull null
        val lookup = sessions.mediaLookups[session.state.metadataId] ?: return@mapNotNull null
        Triple(session, user, lookup)
    }
    if (streams.isEmpty()) {
        P({ classes("as-setting-hint") }) { Text("Nobody is watching") }
        return
    }
    Ul({
        classes("list-unstyled")
        attr("aria-label", "Playing now")
    }) {
        streams.forEach { (session, user, lookup) -> StreamRow(session, user, lookup) }
    }
}

private fun methodLabel(session: PlaybackSession): String {
    return when (session.method) {
        PlaybackMethod.DIRECT -> "Original"
        PlaybackMethod.HLS_COPY -> "Original, repackaged"
        PlaybackMethod.HLS_PARTIAL -> partialLabel(session.transcode?.transcodeDecision)
        PlaybackMethod.HLS_FULL -> "Converted"
        null -> "Unknown"
    }
}

/** Everything can be encoded, too, when another codec is left to try. */
internal fun partialLabel(decision: TranscodeDecision?): String =
    when {
        decision == TranscodeDecision.FULL -> "Converted"
        decision?.shouldTranscodeVideo == true -> "Video converted"
        else -> "Audio converted"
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
    session: PlaybackSession,
    user: UserPublic,
    lookup: MediaLookupResponse,
) {
    val (title, subtitle) = remember(lookup) { streamLabels(lookup) }
    val method = listOfNotNull(methodLabel(session), session.transcode?.let(::encoderLabel)).joinToString(" · ")
    Li({ classes("as-setting-row") }) {
        Avatar(user.displayName, size = 36, color = user.avatarColor)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(title) }
            Div({ classes("as-setting-hint") }) { Text(listOfNotNull(user.displayName, subtitle).joinToString(" · ")) }
        }
        Div({ classes("as-stream-method") }) {
            Div { Text(method) }
            session.transcode?.hardwareSteps?.let(::hardwareStepsLabel)?.let { steps ->
                Div({ classes("as-setting-hint") }) { Text("On the hardware: $steps") }
            }
            if (session.reasons.isNotEmpty()) Div({ classes("as-setting-hint") }) { Text(reasonsLabel(session.reasons)) }
        }
    }
}

private fun streamLabels(lookup: MediaLookupResponse): Pair<String, String?> =
    when (lookup) {
        is MovieResponse -> {
            val item = lookup.toMediaItem()
            item.contentTitle to item.subtitle1
        }

        is EpisodeResponse -> {
            val item = lookup.toMediaItem(concise = true)
            val episode = listOfNotNull(
                item.subtitle1?.replace("Season ", "S"),
                item.subtitle2?.replace("Episode ", "E"),
            ).joinToString(" ")
            item.contentTitle to episode.ifBlank { null }
        }

        else -> {
            "Unknown title" to null
        }
    }
