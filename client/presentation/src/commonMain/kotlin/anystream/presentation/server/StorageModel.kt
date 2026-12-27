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

import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.StorageFile

data class StorageSummary(
    val disks: List<StorageDiskRow>,
    val libraries: List<StorageLibraryRow>,
    val serverFiles: List<ServerFilesRow>,
)

data class StorageDiskRow(
    /** The libraries on it. */
    val title: String,
    /** The free space, and the folders. */
    val details: List<String>,
    /** Null when it can't be read. */
    val usedShare: Float?,
    val problem: String? = null,
)

data class StorageLibraryRow(
    val id: LibraryId,
    val name: String,
    val details: String,
    /** Compared to the largest library. */
    val share: Float,
)

/** What the server made itself. */
enum class ServerFilesKind(
    val title: String,
    /** What happens when all of them are deleted. */
    val consequence: String,
    /** The one that decides about them. */
    internal val settingId: String,
) {
    PREPARED_VERSIONS("Optimized versions", "Your original files stay.", "prepared.max_gb"),
    DOWNLOADS("Transcoded files for devices", "Devices that still need them get them later.", "downloads.max_gb"),
    PREVIEWS("Preview thumbnails", "They're created again when you turn them back on.", "previews.enabled"),
}

data class ServerFilesRow(
    val kind: ServerFilesKind,
    val details: List<String>,
    val canDelete: Boolean,
    /** Null where it can't be changed. */
    val link: SettingLink? = null,
)

enum class StorageView(
    val label: String,
) {
    LARGEST("Largest"),
    VERSIONS("Multiple versions"),
    UNWATCHED("Not watched recently"),
}

data class StorageFilter(
    val view: StorageView = StorageView.LARGEST,
    /** Null for all. */
    val libraryId: LibraryId? = null,
    /** Only for [StorageView.UNWATCHED]. */
    val unwatchedDays: Int = 365,
)

/** The movies and shows that take the most space. */
data class StorageListModel(
    val filter: StorageFilter = StorageFilter(),
    /** Those that can be chosen. */
    val libraries: List<Library> = emptyList(),
    /** Null until they are loaded. */
    val items: List<StorageItem>? = null,
    val selectedTitles: Set<MetadataId> = emptySet(),
    /** With [StorageView.VERSIONS] single files are selected instead of titles. */
    val selectedFiles: Set<MediaLinkId> = emptySet(),
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val hasFailed: Boolean = false,
    val onFilterChanged: (StorageFilter) -> Unit = {},
    val onToggleTitle: (MetadataId) -> Unit = {},
    val onToggleFile: (MediaLinkId) -> Unit = {},
    /** Selects what is loaded. */
    val onSelectAll: () -> Unit = {},
    val onClearSelection: () -> Unit = {},
    val onRemoveSelected: () -> Unit = {},
    /** Removes everything that is selected if the title is part of it, like [onRemoveFile]. */
    val onRemoveTitle: (MetadataId) -> Unit = {},
    val onRemoveFile: (MediaLinkId) -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onRetry: () -> Unit = {},
) {
    val selectedCount: Int get() = selectedTitles.size + selectedFiles.size
}

sealed interface StorageItem {
    val id: MetadataId
    val title: String

    data class Title(
        override val id: MetadataId,
        override val title: String,
        val details: String,
        val size: String,
    ) : StorageItem

    /** A movie or episode with several files. */
    data class Versions(
        override val id: MetadataId,
        override val title: String,
        val files: List<StorageVersionRow>,
    ) : StorageItem
}

data class StorageVersionRow(
    val file: StorageFile,
    /** Tells it apart from the other files of the title. */
    val label: String,
    val isDuplicate: Boolean,
)

/** Asks whether [files] are removed from the library. */
data class StorageRemoval(
    val files: List<StorageFile>,
    val size: String,
    /** Whether the user may also delete them from the disk. */
    val canDeleteFiles: Boolean,
    val onRemove: (deleteFiles: Boolean) -> Unit = {},
    val onDismiss: () -> Unit = {},
)

/** Everything that is null isn't loaded yet. */
data class StorageModel(
    val summary: StorageSummary? = null,
    val hasFailed: Boolean = false,
    val list: StorageListModel = StorageListModel(),
    /** What the user has to confirm, or null. */
    val removal: StorageRemoval? = null,
    val isBusy: Boolean = false,
    val feedback: ServerFeedback = ServerFeedback(),
    override val isForbidden: Boolean = false,
    val onSettingClicked: (SettingLink) -> Unit = {},
    val onDeleteServerFiles: (ServerFilesKind) -> Unit = {},
    val onRetry: () -> Unit = {},
) : OverviewPageModel
