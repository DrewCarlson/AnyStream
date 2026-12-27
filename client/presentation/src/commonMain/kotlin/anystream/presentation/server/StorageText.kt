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

import anystream.models.HDR_TRANSFERS
import anystream.models.MediaLink
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingType
import anystream.models.api.StorageDisk
import anystream.models.api.StorageFile
import anystream.models.api.StorageFiles
import anystream.models.api.StorageLibrary
import anystream.models.api.StorageOverview
import anystream.models.api.StorageRemovalResponse
import anystream.models.api.StorageTitle
import anystream.models.api.StorageVersion
import anystream.models.api.StorageVersions
import anystream.models.filename
import anystream.presentation.account.count
import anystream.presentation.account.timeAgo
import anystream.presentation.downloads.formatBytes
import kotlin.math.roundToInt
import kotlin.time.Instant

/** Disks are often larger than what [formatBytes] is made for. */
internal fun formatStorage(bytes: Long): String {
    if (bytes < 999_950_000_000) return formatBytes(bytes)
    val tenths = (bytes / 1e11).roundToInt()
    return "${tenths / 10}.${tenths % 10} TB"
}

/** Without decimals that say nothing, like "41 GB". */
internal fun formatSpace(bytes: Long): String = formatStorage(bytes).replace(".0 ", " ")

/** Like "4.2 TB free", null when no disk can be read. */
internal val StorageOverview.freeLabel: String?
    get() = disks.mapNotNull { it.freeBytes }.ifEmpty { null }?.let { "${formatSpace(it.sum())} free" }

/** @param findLink of the setting that belongs to the files. */
internal fun StorageOverview.toSummary(findLink: (ServerFilesKind) -> SettingLink? = { null }): StorageSummary {
    val largest = libraries.maxOfOrNull { it.sizeBytes } ?: 0
    return StorageSummary(
        disks = disks.map { it.toRow(libraries) },
        libraries = libraries.map { library ->
            StorageLibraryRow(
                id = library.id,
                name = library.name,
                details = "${formatStorage(library.sizeBytes)} · ${count(library.files.toLong(), "file")}",
                share = shareOf(library.sizeBytes, largest),
            )
        },
        serverFiles = listOf(
            preparedVersions.toRow(ServerFilesKind.PREPARED_VERSIONS, "Transcoded ahead of time for faster playback"),
            downloads.toRow(ServerFilesKind.DOWNLOADS, "For files waiting to be saved on a device, kept for up to 7 days"),
            previews.toRow(
                kind = ServerFilesKind.PREVIEWS,
                description = if (arePreviewsEnabled) {
                    "Shown while seeking. To delete them, turn them off in Settings first."
                } else {
                    "Turned off, so no new ones are created"
                },
                canDelete = !arePreviewsEnabled,
            ),
        ).map { it.copy(link = findLink(it.kind)) },
    )
}

private fun StorageDisk.toRow(libraries: List<StorageLibrary>): StorageDiskRow {
    val names = libraries.filter { library -> folders.any { it.libraryId == library.id } }.map { it.name }
    val total = totalBytes
    val free = freeBytes
    val space = if (total == null || free == null) null else "${formatStorage(free)} free of ${formatStorage(total)}"
    return StorageDiskRow(
        title = (names + listOfNotNull("Server files".takeIf { hasServerFiles })).joinToString(),
        details = listOfNotNull(space) + folders.map { "${it.path} · ${formatStorage(it.sizeBytes)}" },
        usedShare = if (total == null || free == null) null else shareOf(total - free, total),
        problem = "Can't read this disk. Check that it's connected.".takeIf { space == null },
    )
}

private fun shareOf(
    part: Long,
    whole: Long,
): Float = if (whole > 0) (part.toDouble() / whole).toFloat().coerceIn(0f, 1f) else 0f

private fun StorageFiles.toRow(
    kind: ServerFilesKind,
    description: String,
    canDelete: Boolean = true,
) = ServerFilesRow(
    kind = kind,
    details = listOf(
        if (files == 0) "None" else "${formatStorage(sizeBytes)} · ${count(files.toLong(), "file")}",
        description,
    ),
    canDelete = canDelete && files > 0,
)

internal fun StorageTitle.toItem(
    showsLastWatched: Boolean,
    now: Instant,
): StorageItem.Title {
    val watched = lastWatchedAt?.let { "Watched ${it.toLongAgo(now)}" } ?: "Never watched"
    return StorageItem.Title(
        id = id,
        title = title,
        details = listOfNotNull(count(files.toLong(), "video"), watched.takeIf { showsLastWatched }).joinToString(" · "),
        size = formatStorage(sizeBytes),
    )
}

private fun Instant.toLongAgo(now: Instant): String {
    val age = now - this
    val days = age.inWholeDays
    return when {
        days >= 730 -> "${count(days / 365, "year")} ago"
        days >= 60 -> "${count(days / 30, "month")} ago"
        else -> timeAgo(age).replaceFirstChar(Char::lowercase)
    }
}

internal fun StorageVersions.toItem(): StorageItem.Versions {
    val number = listOfNotNull(season?.let { "S$it" }, episode?.let { "E$it" }).joinToString(" ").ifEmpty { null }
    return StorageItem.Versions(
        id = id,
        title = if (showTitle == null) title else listOfNotNull(showTitle, number, title).joinToString(" · "),
        files = files.map { StorageVersionRow(StorageFile(it.mediaLink), it.mediaLink.describe(it.streams), isDuplicate(it)) },
    )
}

/** Copies have the same size to the byte, which other versions hardly ever have. */
private fun StorageVersions.isDuplicate(version: StorageVersion): Boolean {
    val size = version.mediaLink.sizeBytes?.takeIf { it > 0 } ?: return false
    return files.any { it.mediaLink.id != version.mediaLink.id && it.mediaLink.sizeBytes == size }
}

/** Like "4K HDR · HEVC · 24.1 GB". */
private fun MediaLink.describe(streams: List<StreamEncoding>): String {
    val videos = streams.filter { it.type == StreamEncodingType.VIDEO }
    val video = videos.firstOrNull { it.default } ?: videos.firstOrNull()
    return listOfNotNull(
        versionLabel,
        video?.quality(),
        video?.codecName?.uppercase(),
        sizeBytes?.let(::formatStorage),
    ).joinToString(" · ").ifEmpty { filename }
}

private fun StreamEncoding.quality(): String? {
    val resolution = resolutionLabel(width ?: 0, height ?: return null)
    return if (colorTransfer in HDR_TRANSFERS) "$resolution HDR" else resolution
}

internal fun removalFailure(
    files: Int,
    deleteFiles: Boolean,
): String = "Couldn't ${if (deleteFiles) "delete" else "remove"} ${count(files.toLong(), "video")}"

internal fun StorageRemovalResponse.message(deleteFiles: Boolean): String {
    val removed = "${if (deleteFiles) "Deleted" else "Removed"} ${count(removedFiles.toLong(), "video")}"
    if (failedFiles == 0) return removed
    val reason = if (deleteFiles) ". The disk may be read-only or disconnected, or the files have changed." else ""
    val failed = removalFailure(failedFiles, deleteFiles) + reason
    return if (removedFiles == 0) failed else "$removed. $failed"
}
