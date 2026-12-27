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
package anystream.service.acquisition

import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.LibraryId
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

internal const val DOWNLOAD_CLIENT_CHECK = "Download client"

private val ATTENTION_TIME = 1.days

/** What the health of the server tells about the client with this [name]. */
internal fun DownloadClientCheck.toHealthChecks(name: String): List<HealthCheck> {
    if (!isWorking) return listOf(HealthCheck(DOWNLOAD_CLIENT_CHECK, HealthStatus.ERROR, describe(problem, name)))
    val notes = warnings.mapNotNull {
        when (it.kind) {
            DownloadClientWarningKind.PAUSED -> "All of its downloads are paused."
            DownloadClientWarningKind.REMOVES_DOWNLOADS -> "It removes finished downloads by itself, which should be turned off."
            DownloadClientWarningKind.CATEGORY_MISSING -> "It doesn't have the category from the settings."
            DownloadClientWarningKind.NOT_UNPACKING -> "It doesn't unpack downloads. Turn that on in SABnzbd under Config > Switches."
            else -> null
        }
    }
    val client = if (notes.isEmpty()) {
        HealthCheck(DOWNLOAD_CLIENT_CHECK, HealthStatus.OK, "$name is working")
    } else {
        HealthCheck(DOWNLOAD_CLIENT_CHECK, HealthStatus.WARNING, "$name: ${notes.joinToString(" ")}")
    }
    return listOf(client, checkFolder(name)) + checkLibraryFolders()
}

/** What has waited for somebody for a while. Empty when there is nothing. */
internal fun checkWaitingDownloads(
    downloads: List<AcquisitionRow>,
    libraryNames: Map<LibraryId, String>,
    now: Instant,
): List<HealthCheck> {
    val waiting = downloads.filter { it.state == AcquisitionState.NEEDS_ATTENTION }
    // It can be solved for all of them at once.
    val (withoutNames, others) = waiting.partition { it.reason == AcquisitionReason.IMPORT_NOT_SET_UP }
    val libraries = withoutNames
        .mapNotNull { it.libraryId }
        .distinct()
        .map { libraryNames[it] ?: "a library" }
        .sorted()
        .map { "Downloads for $it are waiting until you choose how its files are named." }
    val old = others.count { now - (it.completedAt ?: it.createdAt) >= ATTENTION_TIME }
    val attention = when (old) {
        0 -> null
        1 -> "1 download has needed attention for more than a day."
        else -> "$old downloads have needed attention for more than a day."
    }
    return (libraries + listOfNotNull(attention)).map { HealthCheck("Downloads", HealthStatus.WARNING, it) }
}

private fun DownloadClientCheck.checkFolder(name: String): HealthCheck {
    val notes = warnings.mapNotNull {
        when (it.kind) {
            DownloadClientWarningKind.FOLDER_NOT_FOUND -> {
                if (it.path == null) {
                    "$name doesn't tell where it saves downloads."
                } else {
                    "The server can't find ${it.path} of $name. Mount it at the same path, or add a path mapping."
                }
            }

            DownloadClientWarningKind.FOLDER_NOT_READABLE -> {
                "The server can't read ${it.path} of $name. Check the folder's permissions."
            }

            DownloadClientWarningKind.FOLDER_IN_LIBRARY -> {
                "Downloads of $name and the library ${it.path} must not be in the same folder, or unfinished files appear in the library."
            }

            DownloadClientWarningKind.LOW_SPACE -> {
                "$name has little space left for downloads."
            }

            else -> {
                null
            }
        }
    }
    val status = if (notes.isEmpty()) HealthStatus.OK else HealthStatus.WARNING
    return HealthCheck("Download folder", status, notes.joinToString(" ").ifEmpty { serverFolder.orEmpty() })
}

private fun DownloadClientCheck.checkLibraryFolders(): List<HealthCheck> {
    val copied = warnings.filter { it.kind == DownloadClientWarningKind.CANNOT_LINK }.map { it.path }
    return libraryFolders.map { folder ->
        val problem = folder.problem.orEmpty()
        val (status, message) = when {
            folder.path in copied -> HealthStatus.WARNING to "Downloads are copied to ${folder.path} and use their space twice. $problem"
            folder.transfer == null && folder.problem != null -> HealthStatus.ERROR to "Downloads can't get into ${folder.path}. $problem"
            else -> HealthStatus.OK to folder.path
        }
        HealthCheck("Downloads into the library", status, message.trim())
    }
}

private fun describe(
    problem: ClientDownloadsProblem?,
    name: String,
): String =
    when (problem) {
        ClientDownloadsProblem.UNREACHABLE -> "The server can't connect to $name. Check that it's running, and its address."
        ClientDownloadsProblem.LOGIN_REFUSED -> "$name refused the login. Check it in the settings, and test it there."
        ClientDownloadsProblem.KEY_TOO_LIMITED -> "The key of $name can only add downloads. Use its API key instead."
        ClientDownloadsProblem.VERSION_TOO_OLD -> "This version of $name is too old."
        else -> "$name sent an unexpected answer. Check that its address is right."
    }
