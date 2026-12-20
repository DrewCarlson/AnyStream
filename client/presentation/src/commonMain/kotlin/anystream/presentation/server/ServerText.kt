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

import anystream.models.InviteCode
import anystream.models.Library
import anystream.models.Permission
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSession
import anystream.models.TranscodeDecision
import anystream.models.api.EpisodeResponse
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareStatus
import anystream.models.api.LibraryFoldersView
import anystream.models.api.ManagedUser
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.PlaybackSessions
import anystream.models.api.ServerTask
import anystream.models.completedPercent
import anystream.presentation.account.count
import anystream.presentation.account.timeAgo
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

internal fun PlaybackSessions.toPlaying(): List<PlayingSession> =
    sessions.map { session ->
        val user = users[session.state.userId]
        val lookup = mediaLookups[session.state.metadataId]
        val episode = lookup as? EpisodeResponse
        PlayingSession(
            id = session.id,
            user = user,
            // The server only knows the titles of videos.
            title = if (lookup == null) "Music or audiobook" else episode?.show?.name ?: lookup.title ?: "Unknown title",
            details = listOfNotNull(
                user?.displayName ?: "Unknown user",
                episode?.run { "S${this.episode.seasonNumber} · E${this.episode.number} · $title" },
            ).joinToString(" · "),
            method = session.methodLabel,
            isConverted = session.method == PlaybackMethod.HLS_PARTIAL || session.method == PlaybackMethod.HLS_FULL,
            progress = session.state.takeIf { it.runtime.isPositive() }?.completedPercent,
        )
    }

private val PlaybackSession.methodLabel: String?
    get() = when (method) {
        PlaybackMethod.DIRECT -> "Original"
        PlaybackMethod.HLS_COPY -> "Original, repackaged"
        PlaybackMethod.HLS_PARTIAL, PlaybackMethod.HLS_FULL -> conversionLabel
        null -> null
    }

private val PlaybackSession.conversionLabel: String
    get() {
        val decision = transcode?.transcodeDecision
        val what = when {
            method == PlaybackMethod.HLS_FULL || decision == TranscodeDecision.FULL -> "Converted"
            decision?.shouldTranscodeVideo == true -> "Video converted"
            else -> "Audio converted"
        }
        return when {
            transcode?.videoEncoder == null -> what
            transcode?.isHardwareEncoded == true -> "$what by the graphics hardware"
            else -> "$what by the processor"
        }
    }

/** Why there is no list of devices to look at, or null. */
val HardwareStatus.summary: String?
    get() = when {
        !isEnabled -> "Turned off, the processor converts all videos."
        isDetecting -> "Checking what the graphics hardware can do…"
        ffmpegVersion == null -> "FFmpeg can't be started, so videos can't be converted."
        devices.isEmpty() -> "None was found, the processor converts all videos."
        else -> null
    }

val HardwareDeviceStatus.summary: String
    get() {
        if (!isWorking) return hint ?: "Doesn't work"
        val limit = maxConversions?.let { " of at most $it" }.orEmpty()
        val conversions = when (running) {
            0 -> "Converts nothing now"
            1 -> "Converts 1 video$limit"
            else -> "Converts $running videos$limit"
        }
        return listOfNotNull(conversions, load?.let { "${(it * 100).roundToInt()}% busy" }).joinToString(" · ")
    }

internal fun Library.toServerLibrary(
    /** Null when they aren't known. */
    folders: LibraryFoldersView?,
    now: Instant,
): ServerLibrary {
    val active = folders?.folders?.firstNotNullOfOrNull { it.activeOperation }
    val lastScan = folders?.folders?.mapNotNull { it.lastScanCompletedAt }?.maxOrNull()
    return ServerLibrary(
        id = id,
        name = name,
        status = when {
            folders == null -> null
            folders.folders.isEmpty() -> "No folder yet"
            active != null -> active.progressLabel
            lastScan == null -> "Not scanned yet"
            else -> "Scanned ${lastScan.toTimeAgo(now)}"
        },
        isScanning = active != null,
        problemCount = folders?.folders?.sumOf { it.unmatchedCount + it.brokenCount } ?: 0,
    )
}

private val OperationSummaryView.progressLabel: String
    get() = if (discoveryComplete && filesTotal > 0) "$filesProcessed of $filesTotal files" else "Checking folders"

internal fun OperationSummaryView.toRecentScan(now: Instant): RecentScan {
    val changes = listOfNotNull(
        "$itemsAdded added".takeIf { itemsAdded > 0 },
        "$itemsUpdated updated".takeIf { itemsUpdated > 0 },
        "$itemsRemoved removed".takeIf { itemsRemoved > 0 },
    ).ifEmpty { listOf("Nothing new") }
    val result = when (state) {
        OperationStateView.Running -> listOf(progressLabel)
        OperationStateView.Failed -> listOf("Failed")
        OperationStateView.Cancelled -> listOf("Cancelled") + changes
        OperationStateView.Completed, OperationStateView.Partial -> changes
    }
    return RecentScan(
        id = rootJobId,
        title = libraryName ?: targetPath,
        result = (result + (completedAt ?: startedAt).toTimeAgo(now).replaceFirstChar(Char::uppercase)).joinToString(" · "),
        problem = when {
            state == OperationStateView.Failed -> lastError
            itemsFailed > 0 -> "${count(itemsFailed.toLong(), "file")} with problems"
            else -> null
        },
    )
}

/** What it does, or when it did it the last time and does it again. */
fun ServerTask.status(now: Instant): String {
    if (isRunning) return listOfNotNull("Running", detail).joinToString(" · ")
    val last = lastStartedAt?.let { "Last run ${it.toTimeAgo(now)}" }
    val next = nextStartAt?.let { start ->
        val left = start - now
        when {
            left < 1.hours -> "Next run within an hour"
            left < 1.days -> "Next run in ${count(left.inWholeHours, "hour")}"
            else -> "Next run in ${count(left.inWholeDays, "day")}"
        }
    }
    return listOfNotNull(last, next).joinToString(" · ").ifEmpty { "Hasn't run since the server started" }
}

internal fun ManagedUser.toServerUser(
    all: List<ManagedUser>,
    now: Instant,
): ServerUser {
    val owner = managedBy?.let { id -> all.firstOrNull { it.user.id == id } }
    val role = when {
        managedBy != null -> "Profile of ${owner?.user?.displayName ?: "another user"}"
        Permission.Global in permissions -> "Administrator"
        Permission.ConfigureSystem in permissions -> "Manages the server"
        Permission.ManageCollection in permissions -> "Manages the libraries"
        else -> null
    }
    val login = if (managedBy == null) lastLoginAt?.let { "Signed in ${it.toTimeAgo(now)}" } ?: "Never signed in" else null
    return ServerUser(user.id, user, listOfNotNull("Disabled".takeIf { isDisabled }, role, login).joinToString(" · "))
}

internal fun InviteCode.toServerInvite(
    serverUrl: String,
    users: List<ManagedUser>,
    now: Instant,
): ServerInvite {
    val expiry = expiresAt?.let { end ->
        val left = end - now
        when {
            left.isNegative() -> "Expired"
            left < 1.days -> "Expires within a day"
            else -> "Expires in ${count(left.inWholeDays, "day")}"
        }
    }
    val creator = users.firstOrNull { it.user.id == createdByUserId }?.user?.displayName
    return ServerInvite(
        code = secret,
        url = "$serverUrl/signup?inviteCode=$secret",
        details = listOfNotNull(creator?.let { "By $it" }, expiry).joinToString(" · ").ifEmpty { "Doesn't expire" },
    )
}

private fun Long.toTimeAgo(now: Instant): String = Instant.fromEpochMilliseconds(this).toTimeAgo(now)

private fun Instant.toTimeAgo(now: Instant): String = timeAgo(now - this).replaceFirstChar(Char::lowercase)
