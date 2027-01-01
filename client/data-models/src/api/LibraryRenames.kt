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
package anystream.models.api

import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import kotlinx.serialization.Serializable

@Serializable
enum class RenameMode { DOWNLOAD, TITLES }

@Serializable
enum class RenameKind { VIDEO, TITLE_FOLDER, SEASON_FOLDER, CREATE_FOLDER }

@Serializable
enum class RenameTab { READY, UNMATCHED, REVIEW }

@Serializable
data class RenameScope(
    val libraryId: LibraryId,
    val directoryId: DirectoryId? = null,
    val titleId: MetadataId? = null,
    val fileId: MediaLinkId? = null,
    val mode: RenameMode? = null,
)

@Serializable
data class RenameSuggestion(
    val query: String,
    val explanation: String,
)

/** Paths are relative to the root shown alongside them. Only the opaque key is submitted. */
@Serializable
data class RenameItem(
    val key: String,
    val root: String,
    val path: String,
    val title: String,
    val proposed: String,
    val kind: RenameKind,
    val tab: RenameTab,
    val fileId: MediaLinkId? = null,
    val note: String? = null,
    val suggestions: List<RenameSuggestion> = emptyList(),
    val companions: List<String> = emptyList(),
    val affected: Int = 1,
    val canEdit: Boolean = false,
    val group: String = "",
)

@Serializable
data class RenameFilter(
    val tab: RenameTab = RenameTab.READY,
    val query: String = "",
    val offset: Int = 0,
    val selectedOnly: Boolean = false,
    val group: String? = null,
)

@Serializable
data class RenamePage(
    val plan: String,
    val revision: Int,
    val mode: RenameMode,
    val rules: List<String>,
    val items: List<RenameItem>,
    val counts: Map<RenameTab, Int>,
    val total: Int,
    val selected: Set<String>,
    val selectedCount: Int,
    val matchingFiles: Int,
    val selectedFiles: Int,
    val warning: String? = null,
)

@Serializable
enum class RenameSelection { INCLUDE, EXCLUDE, ALL_MATCHING_FILES, CLEAR, EDIT, RESET }

@Serializable
data class RenameRequest(
    val plan: String,
    val revision: Int,
    val filter: RenameFilter = RenameFilter(),
    val selection: RenameSelection? = null,
    val keys: Set<String> = emptySet(),
    val name: String? = null,
)

@Serializable
data class RenameChange(
    val root: String,
    val from: String,
    val to: String,
    val folder: Boolean,
)

@Serializable
data class RenameReview(
    val token: String,
    val changes: List<RenameChange>,
    val files: Int,
    val folders: Int,
    val offset: Int = 0,
    val undo: Boolean = false,
)

@Serializable
data class RenameToken(
    val token: String,
    val offset: Int = 0,
)

@Serializable
data class RenameRun(
    val token: String,
    val total: Int,
    val completed: Int = 0,
    val issues: List<String> = emptyList(),
    val finished: Boolean = false,
    val canUndo: Boolean = false,
    val stopped: Boolean = false,
    val startedAt: Long = 0,
    val activePath: String? = null,
)

@Serializable
data class RenameResponse(
    val page: RenamePage? = null,
    val review: RenameReview? = null,
    val run: RenameRun? = null,
    val history: List<RenameRun> = emptyList(),
    val problem: String? = null,
)

const val RENAME_PAGE_SIZE = 30
