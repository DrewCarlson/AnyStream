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
import anystream.models.AutomationMode
import anystream.models.AutomationStateRow
import anystream.models.LibraryId
import anystream.models.ProviderProblem
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.ReleaseProviderInfo
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

internal const val DOWNLOAD_CLIENT_CHECK = "Download client"
private const val DOWNLOAD_FOLDER_CHECK = "Download folder"

private val ATTENTION_TIME = 1.days

/**
 * What the health of the server tells about clients, by their names. Several of them often have the same folders, whose
 * problems are only told once.
 *
 * @param unusableFolders those of libraries for which something else tells already why nothing gets into them.
 */
internal fun checkDownloadClients(
    clients: List<Pair<String, DownloadClientCheck>>,
    unusableFolders: Set<String> = emptySet(),
): List<HealthCheck> {
    val working = clients.filter { (_, check) -> check.isWorking }
    val libraryFolders = working.flatMap { (_, check) -> check.checkLibraryFolders() }.filter { it.path !in unusableFolders }
    return clients.map { (name, check) -> check.checkClient(name) } +
        checkDownloadFolders(working) +
        libraryFolders.withoutRepeats()
}

private fun DownloadClientCheck.checkClient(name: String): HealthCheck {
    if (!isWorking) return HealthCheck(DOWNLOAD_CLIENT_CHECK, HealthStatus.ERROR, describe(problem, name))
    val notes = warnings.mapNotNull {
        when (it.kind) {
            DownloadClientWarningKind.PAUSED -> "All of its downloads are paused."
            DownloadClientWarningKind.REMOVES_DOWNLOADS -> "It removes finished downloads by itself, which should be turned off."
            DownloadClientWarningKind.CATEGORY_MISSING -> "It doesn't have the category from the settings."
            DownloadClientWarningKind.NOT_UNPACKING -> "It doesn't unpack downloads. Turn that on in SABnzbd under Config > Switches."
            else -> null
        }
    }
    return if (notes.isEmpty()) {
        HealthCheck(DOWNLOAD_CLIENT_CHECK, HealthStatus.OK, "$name is working")
    } else {
        HealthCheck(DOWNLOAD_CLIENT_CHECK, HealthStatus.WARNING, "$name: ${notes.joinToString(" ")}")
    }
}

/** What has waited for somebody for a while. Empty when there is nothing. */
internal fun checkWaitingDownloads(
    downloads: List<AcquisitionRow>,
    libraryNames: Map<LibraryId, String>,
    now: Instant,
): List<HealthCheck> {
    val waiting = downloads.filter { it.state == AcquisitionState.NEEDS_ATTENTION || it.isLeftToPerson }
    // It can be solved for all of them at once.
    val (withoutNames, others) = waiting.partition { it.reason == AcquisitionReason.IMPORT_NOT_SET_UP }
    val libraries = withoutNames
        .mapNotNull { it.libraryId }
        .distinct()
        .map { libraryNames[it] ?: "a library" }
        .sorted()
        .map { "Downloads for $it are waiting until you choose how its files are named." }
    val old = others.count { now - (it.gaveUpAt ?: it.completedAt ?: it.createdAt) >= ATTENTION_TIME }
    val attention = when (old) {
        0 -> null
        1 -> "1 download has needed attention for more than a day."
        else -> "$old downloads have needed attention for more than a day."
    }
    return (libraries + listOfNotNull(attention)).map { HealthCheck("Downloads", HealthStatus.WARNING, it) }
}

/** Nothing else is tried for its title, or its files take up space in the client until somebody removes them. */
private val AcquisitionRow.isLeftToPerson: Boolean
    get() = state == AcquisitionState.FAILED && (gaveUpAt != null || keptReason != null)

/** Sites that can't be searched until somebody does something, or haven't worked for hours. Empty when there are none. */
internal fun checkReleaseProviders(providers: List<ReleaseProviderInfo>): List<HealthCheck> =
    providers.filter { it.settings.isEnabled && (it.isGone || it.status.needsAttention) }.map { site ->
        val message = when (site.status.problem.takeUnless { site.isGone }) {
            ProviderProblem.LOGIN_REFUSED -> {
                if (site.isKeyUnreadable) {
                    "The account for ${site.name} can't be read anymore. Enter it again in the settings."
                } else {
                    "${site.name} refused the account. Check it in the settings of the site."
                }
            }

            ProviderProblem.UNREACHABLE, ProviderProblem.TOO_SLOW -> {
                "The server hasn't been able to connect to ${site.name} for hours. Check its address."
            }

            ProviderProblem.BLOCKED -> {
                "${site.name} has refused requests of the server for hours. It may only work with another address."
            }

            ProviderProblem.MOVED -> {
                "${site.name} has redirected to another address for hours. If it has moved, change the address in its settings."
            }

            ProviderProblem.LIMIT_REACHED -> {
                "${site.name} hasn't allowed any more requests for hours."
            }

            ProviderProblem.UNEXPECTED_ANSWER, ProviderProblem.NOT_FOUND, ProviderProblem.THANKS_NEEDED, null -> {
                if (site.isGone) {
                    "AnyStream doesn't support ${site.name} anymore. Remove it in the settings."
                } else {
                    "${site.name} has sent unexpected answers for hours. Check its address."
                }
            }
        }
        HealthCheck("Release search", HealthStatus.WARNING, message)
    }

/** What keeps the server from downloading by itself, although it should. Empty when there is nothing. */
internal fun checkAutomation(
    state: AutomationStateRow,
    isClockWrong: Boolean,
    hasProviders: Boolean,
    hasClients: Boolean,
): List<HealthCheck> {
    if (state.mode == AutomationMode.OFF) return emptyList()
    val isOn = state.mode == AutomationMode.ON
    val problems = listOfNotNull(
        "Automatic downloads stopped because several downloads failed or need attention. Look at them in the queue, then continue."
            .takeIf { state.stoppedAt != null },
        // Whoever pauses them has a name.
        "Automatic downloads are paused because a backup was restored. Scan your libraries, then resume them."
            .takeIf { state.pausedAt != null && state.resumeAt == null && state.pausedBy == null },
        "The date or time of the server is wrong, so nothing is downloaded automatically."
            .takeIf { isClockWrong },
        "Automatic downloads are on, but there is no search site to find releases."
            .takeIf { isOn && !hasProviders },
        "Automatic downloads are on, but there is no download client."
            .takeIf { isOn && !hasClients },
    )
    return problems.map { HealthCheck("Automatic downloads", HealthStatus.WARNING, it) }
}

private val FOLDER_WARNINGS = setOf(
    DownloadClientWarningKind.FOLDER_NOT_FOUND,
    DownloadClientWarningKind.FOLDER_NOT_READABLE,
    DownloadClientWarningKind.FOLDER_IN_LIBRARY,
    DownloadClientWarningKind.LOW_SPACE,
)

/** Where the clients save. */
private fun checkDownloadFolders(clients: List<Pair<String, DownloadClientCheck>>): List<HealthCheck> {
    val problems = clients
        .flatMap { (name, check) -> check.warnings.filter { it.kind in FOLDER_WARNINGS }.map { (it.kind to it.path) to name } }
        .groupBy({ it.first }, { it.second })
        .map { (problem, names) -> HealthCheck(DOWNLOAD_FOLDER_CHECK, HealthStatus.WARNING, problem.describe(names.distinct())) }
    val fine = clients
        .filter { (_, check) -> check.warnings.none { it.kind in FOLDER_WARNINGS } }
        .map { (_, check) -> HealthCheck(DOWNLOAD_FOLDER_CHECK, HealthStatus.OK, check.serverFolder.orEmpty()) }
    return problems + fine.distinct()
}

private fun Pair<DownloadClientWarningKind?, String?>.describe(names: List<String>): String {
    val (kind, path) = this
    val clients = names.joinToString(" and ")
    val isOne = names.size == 1
    return when (kind) {
        DownloadClientWarningKind.FOLDER_NOT_FOUND -> {
            if (path == null) {
                "$clients ${if (isOne) "doesn't" else "don't"} tell where ${if (isOne) "it saves" else "they save"} downloads."
            } else {
                "The server can't find $path of $clients. Mount it at the same path, or add a path mapping."
            }
        }

        DownloadClientWarningKind.FOLDER_NOT_READABLE -> {
            "The server can't read $path of $clients. Check the folder's permissions."
        }

        DownloadClientWarningKind.FOLDER_IN_LIBRARY -> {
            "Downloads of $clients and the library $path must not be in the same folder, or unfinished files appear in the library."
        }

        else -> {
            "$clients ${if (isOne) "has" else "have"} little space left for downloads."
        }
    }
}

private class LibraryFolderHealth(
    val path: String,
    val status: HealthStatus,
    val message: String,
)

private fun DownloadClientCheck.checkLibraryFolders(): List<LibraryFolderHealth> {
    val copied = warnings.filter { it.kind == DownloadClientWarningKind.CANNOT_LINK }.map { it.path }
    return libraryFolders.map { folder ->
        val problem = folder.problem.orEmpty()
        val (status, message) = when {
            folder.path in copied -> HealthStatus.WARNING to "Downloads are copied to ${folder.path} and use their space twice. $problem"
            folder.transfer == null && folder.problem != null -> HealthStatus.ERROR to "Downloads can't get into ${folder.path}. $problem"
            else -> HealthStatus.OK to folder.path
        }
        LibraryFolderHealth(folder.path, status, message.trim())
    }
}

/** A folder is only fine when it is for all clients. */
private fun List<LibraryFolderHealth>.withoutRepeats(): List<HealthCheck> =
    groupBy { it.path }.values.flatMap { folders ->
        val problems = folders.filter { it.status != HealthStatus.OK }
        problems.ifEmpty { folders }.map { HealthCheck("Downloads into the library", it.status, it.message) }.distinct()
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
