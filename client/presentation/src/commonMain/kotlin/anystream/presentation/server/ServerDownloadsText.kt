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
package anystream.presentation.server

import anystream.client.api.ServerDownloadsException
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.FileTransfer
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadState
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientWarning
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.LibraryFolderCheck
import kotlin.math.roundToInt

private const val BLOCKS_THE_SERVER = "After several failed attempts, qBittorrent blocks the server for a while."
private const val CHECK_CONNECTION = "Check your connection and try again."

/** Clients without an estimate send huge numbers. */
private const val LONGEST_TIME_LEFT = 100L * 24 * 60 * 60

/** The order in which downloads are shown. */
enum class ServerDownloadGroup(
    val label: String,
) {
    PROBLEM("Needs attention"),
    ACTIVE("Downloading"),
    WAITING("Waiting"),
    COMPLETE("Finished"),
}

enum class DownloadControl {
    PAUSE,
    RESUME,
}

val ClientDownloadInfo.group: ServerDownloadGroup
    get() = when (state) {
        ClientDownloadState.LOADING_METADATA,
        ClientDownloadState.DOWNLOADING,
        ClientDownloadState.STALLED,
        ClientDownloadState.CHECKING,
        ClientDownloadState.VERIFYING,
        ClientDownloadState.EXTRACTING,
        ClientDownloadState.MOVING,
        -> ServerDownloadGroup.ACTIVE

        ClientDownloadState.WAITING_FOR_START,
        ClientDownloadState.QUEUED,
        ClientDownloadState.PAUSED,
        ClientDownloadState.UNKNOWN,
        null,
        -> ServerDownloadGroup.WAITING

        ClientDownloadState.SEEDING,
        ClientDownloadState.FINISHED,
        -> ServerDownloadGroup.COMPLETE

        ClientDownloadState.FAILED,
        ClientDownloadState.FILES_MISSING,
        -> ServerDownloadGroup.PROBLEM
    }

val ClientDownloadInfo.stateLabel: String get() = downloadStateLabel(state, protocol)

internal fun downloadStateLabel(
    state: ClientDownloadState?,
    protocol: DownloadProtocol?,
): String =
    when (state) {
        ClientDownloadState.LOADING_METADATA -> if (protocol == DownloadProtocol.USENET) "Getting NZB file" else "Getting file list"
        ClientDownloadState.WAITING_FOR_START -> "Waiting to start"
        ClientDownloadState.QUEUED -> "Queued"
        ClientDownloadState.DOWNLOADING -> "Downloading"
        ClientDownloadState.STALLED -> "Finding sources"
        ClientDownloadState.CHECKING -> "Checking files"
        ClientDownloadState.VERIFYING -> "Verifying"
        ClientDownloadState.EXTRACTING -> "Extracting"
        ClientDownloadState.MOVING -> "Moving files"
        ClientDownloadState.PAUSED -> "Paused"
        ClientDownloadState.SEEDING -> "Seeding"
        ClientDownloadState.FINISHED -> "Finished"
        ClientDownloadState.FAILED -> "Failed"
        ClientDownloadState.FILES_MISSING -> "Missing files"
        ClientDownloadState.UNKNOWN, null -> "Unknown status"
    }

/** How much is there, from 0 to 100. Null before the size is known, and once nothing is missing. */
val ClientDownloadInfo.percentDone: Double?
    get() {
        if (group == ServerDownloadGroup.COMPLETE || sizeBytes <= 0 || leftBytes <= 0) return null
        return ((sizeBytes - leftBytes) * 100.0 / sizeBytes).coerceIn(0.0, 100.0)
    }

/** What can be done with the download at the moment, if its client is able to. */
val ClientDownloadInfo.control: DownloadControl?
    get() = when (state.takeIf { canPause }) {
        ClientDownloadState.LOADING_METADATA,
        ClientDownloadState.QUEUED,
        ClientDownloadState.DOWNLOADING,
        ClientDownloadState.STALLED,
        ClientDownloadState.CHECKING,
        -> DownloadControl.PAUSE

        ClientDownloadState.PAUSED -> DownloadControl.RESUME

        // The server starts its own as soon as it knows their files.
        ClientDownloadState.WAITING_FOR_START -> DownloadControl.RESUME.takeIf { acquisitionId == null }

        else -> null
    }

/**
 * What is known about the download, with its state first.
 *
 * @param clientName null when there is only one client.
 */
fun ClientDownloadInfo.details(
    clientName: String?,
    formatBytes: (Long) -> String,
): List<String> {
    val isDownloading = bytesPerSecond > 0 && group == ServerDownloadGroup.ACTIVE
    val isSeeding = state == ClientDownloadState.SEEDING
    return listOfNotNull(
        stateLabel,
        percentDone?.roundToInt()?.takeIf { it > 0 }?.let { "$it%" },
        sizeBytes.takeIf { it > 0 }?.let(formatBytes),
        if (isDownloading) "${formatBytes(bytesPerSecond)}/s" else null,
        if (isDownloading) secondsLeft?.let(::formatTimeLeft) else null,
        if (isSeeding) ratio?.let { "Ratio ${formatRatio(it)}" } else null,
        if (isSeeding && uploadBytesPerSecond > 0) "Uploading at ${formatBytes(uploadBytesPerSecond)}/s" else null,
        clientName,
    )
}

internal fun formatRatio(ratio: Double): String {
    val hundredths = (ratio * 100).roundToInt()
    val decimals = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
    return listOf("${hundredths / 100}", decimals).filter { it.isNotEmpty() }.joinToString(".")
}

/** Null when the client can't tell. */
internal fun formatTimeLeft(seconds: Long): String? {
    if (seconds !in 1..<LONGEST_TIME_LEFT) return null
    val days = seconds / 86_400
    val hours = seconds / 3600 % 24
    val minutes = seconds / 60 % 60
    return when {
        days > 0 -> "$days d $hours h left"
        hours > 0 -> "$hours h $minutes min left"
        minutes > 0 -> "$minutes min left"
        else -> "$seconds s left"
    }
}

val DownloadClientType.label: String
    get() = when (this) {
        DownloadClientType.QBITTORRENT -> "qBittorrent"
        DownloadClientType.SABNZBD -> "SABnzbd"
    }

/** Whether it stays until somebody changes something. */
val ClientDownloadsProblem.needsChange: Boolean
    get() = when (this) {
        ClientDownloadsProblem.NOT_CONFIGURED,
        ClientDownloadsProblem.LOGIN_REFUSED,
        ClientDownloadsProblem.KEY_TOO_LIMITED,
        ClientDownloadsProblem.VERSION_TOO_OLD,
        -> true

        else -> false
    }

/** Of a client with the name [client]. Null is a problem that only newer servers know. */
fun ClientDownloadsProblem?.title(client: String = "the download client"): String {
    val atStart = client.replaceFirstChar { if (client.startsWith("the ")) it.uppercaseChar() else it }
    return when (this) {
        ClientDownloadsProblem.NOT_CONFIGURED -> {
            "No download client is set up for this"
        }

        ClientDownloadsProblem.UNREACHABLE -> {
            "Couldn't connect to $client"
        }

        ClientDownloadsProblem.LOGIN_REFUSED -> {
            "$atStart rejected the login"
        }

        ClientDownloadsProblem.KEY_TOO_LIMITED -> {
            "The API key can only add downloads"
        }

        ClientDownloadsProblem.VERSION_TOO_OLD -> {
            "This version of $client is too old"
        }

        ClientDownloadsProblem.UNEXPECTED_ANSWER -> {
            "$atStart sent an unexpected response"
        }

        ClientDownloadsProblem.INVALID_SOURCE -> {
            "This isn't a magnet link, torrent or NZB file"
        }

        ClientDownloadsProblem.NOT_LOADED -> {
            "The server couldn't load this address. It has to be public. You can also download the file and add it here"
        }

        ClientDownloadsProblem.FILE_TOO_LARGE -> {
            "This file is too large. Choose one up to 32 MB"
        }

        ClientDownloadsProblem.ALREADY_ADDED -> {
            "This download has already been added"
        }

        ClientDownloadsProblem.REFUSED -> {
            "$atStart didn't accept this"
        }

        ClientDownloadsProblem.NOT_FOUND -> {
            "This download no longer exists"
        }

        ClientDownloadsProblem.FILES_SHARED -> {
            "Another torrent uses the same files. You can still remove this download and keep the files."
        }

        ClientDownloadsProblem.FILES_NOT_DELETED -> {
            "The server couldn't delete the files, so the download was kept"
        }

        ClientDownloadsProblem.NOT_SUPPORTED -> {
            "$atStart can't do this"
        }

        null -> {
            "$atStart isn't working"
        }
    }
}

/** Who reads an [advice]. */
enum class AdviceReader {
    /** Somebody who can change the settings, on another page. */
    ADMINISTRATOR,

    /** Somebody who is looking at the settings of the client. */
    SETTINGS,

    /** Somebody who can't change them. */
    USER,
}

/** What to do about it, null when the title says it all. */
fun ClientDownloadsProblem.advice(
    type: DownloadClientType?,
    reader: AdviceReader,
): String? =
    when (reader) {
        AdviceReader.ADMINISTRATOR -> advice(type)
        AdviceReader.SETTINGS -> settingsAdvice(type) ?: advice(type)
        AdviceReader.USER -> userAdvice
    }

private fun ClientDownloadsProblem.settingsAdvice(type: DownloadClientType?): String? =
    when {
        this != ClientDownloadsProblem.LOGIN_REFUSED -> null
        type == DownloadClientType.SABNZBD -> "Check the API key. It's in SABnzbd under Config > General."
        type == DownloadClientType.QBITTORRENT -> "Check the login details. $BLOCKS_THE_SERVER"
        else -> "Check the login details."
    }

private val ClientDownloadsProblem.userAdvice: String?
    get() = when (this) {
        ClientDownloadsProblem.NOT_CONFIGURED -> "Ask a server administrator to add one."

        ClientDownloadsProblem.UNREACHABLE -> "Ask a server administrator to make sure it's running."

        ClientDownloadsProblem.LOGIN_REFUSED,
        ClientDownloadsProblem.KEY_TOO_LIMITED,
        -> "Ask a server administrator to correct the login."

        ClientDownloadsProblem.VERSION_TOO_OLD -> "Ask a server administrator to update it."

        ClientDownloadsProblem.UNEXPECTED_ANSWER -> "Ask a server administrator to check the address."

        else -> null
    }

private fun ClientDownloadsProblem.advice(type: DownloadClientType?): String? =
    when (this) {
        ClientDownloadsProblem.NOT_CONFIGURED -> {
            "Add one in the download settings."
        }

        ClientDownloadsProblem.UNREACHABLE -> {
            "Make sure it's running and the address is correct."
        }

        ClientDownloadsProblem.LOGIN_REFUSED -> {
            when (type) {
                DownloadClientType.QBITTORRENT -> {
                    "Correct the login in the download settings, then test it there. $BLOCKS_THE_SERVER"
                }

                DownloadClientType.SABNZBD -> {
                    "Enter the API key again in the download settings. It's in SABnzbd under Config > General."
                }

                null -> {
                    "Correct the login in the download settings, then test it there."
                }
            }
        }

        ClientDownloadsProblem.KEY_TOO_LIMITED -> {
            "Use the API key instead of the NZB key. Both are in SABnzbd under Config > General."
        }

        ClientDownloadsProblem.VERSION_TOO_OLD -> {
            if (type == DownloadClientType.QBITTORRENT) "Update to qBittorrent 5.0 or later." else "Install the latest version."
        }

        ClientDownloadsProblem.UNEXPECTED_ANSWER -> {
            "Check the address. Another program might be using it."
        }

        else -> {
            null
        }
    }

/** Why something with the downloads of the server didn't work, for the line below what it was. */
fun Throwable.downloadsExplanation(client: String = "the download client"): String =
    if (this is ServerDownloadsException) "${problem.title(client)}." else CHECK_CONNECTION

/** What the client with the name [client] told about itself, when it's working. */
fun DownloadClientCheck.summary(
    client: String,
    formatBytes: (Long) -> String,
): String {
    val folder = folder
    val place = when {
        folder == null -> null
        serverFolder == null || serverFolder == folder -> "Saves to $folder"
        else -> "Saves to $folder, which is $serverFolder on this server"
    }
    return listOfNotNull(
        listOfNotNull("Connected to $client", version).joinToString(" "),
        place,
        freeBytes?.let { "${formatBytes(it)} free" },
    ).joinToString(" · ")
}

/** Null for warnings that only newer servers know and that say nothing. */
fun DownloadClientWarning.text(
    client: String,
    category: String,
): String? {
    val folder = path?.let { "the folder $it" } ?: "the download folder"
    return when (kind) {
        DownloadClientWarningKind.REMOVES_DOWNLOADS -> {
            "$client removes finished downloads by itself. They could be gone before they're in your library, so turn that off in $client."
        }

        DownloadClientWarningKind.CATEGORY_MISSING -> {
            "$client has no category \"$category\". Add it there, or enter another one under Advanced."
        }

        DownloadClientWarningKind.FOLDER_NOT_FOUND -> {
            "This server can't find $folder. If $client runs on another computer or in a container, add a path mapping under Advanced."
        }

        DownloadClientWarningKind.FOLDER_NOT_READABLE -> {
            "This server isn't allowed to read $folder. Check its permissions."
        }

        DownloadClientWarningKind.FOLDER_IN_LIBRARY -> {
            "Downloads and a library share $folder. Use separate folders, or unfinished downloads could show up in your library."
        }

        DownloadClientWarningKind.CANNOT_LINK -> {
            // Usually it's only one of several library folders.
            val target = path ?: "your library"
            val reason = message ?: "To avoid that, keep it on the same drive as the downloads."
            "Files have to be copied to $target and take up space twice while they're seeding. $reason"
        }

        DownloadClientWarningKind.LOW_SPACE -> {
            "There's little space left for downloads."
        }

        DownloadClientWarningKind.NOT_UNPACKING -> {
            "$client doesn't unpack downloads. Turn that on in SABnzbd under Config > Switches."
        }

        DownloadClientWarningKind.PAUSED -> {
            "$client is paused, so nothing is downloaded until you resume it there."
        }

        DownloadClientWarningKind.MESSAGE, null -> {
            message
        }
    }
}

/** How files get from the downloads into this folder, or why they can't. */
val LibraryFolderCheck.transferText: String
    get() = when (transfer) {
        FileTransfer.LINK -> "Files are linked and take up no extra space"
        FileTransfer.COPY -> "Files are copied"
        FileTransfer.MOVE -> "Files are moved"
        null -> problem ?: "Not known until the first download"
    }

/** What keeps downloads out of the libraries, a line for each folder. */
val DownloadClientCheck.folderProblems: List<String>
    get() = libraryFolders.filter { it.transfer == null }.mapNotNull { folder -> folder.problem?.let { "${folder.path}: $it" } }
