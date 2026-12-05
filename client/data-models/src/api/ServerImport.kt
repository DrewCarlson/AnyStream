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

import anystream.models.UserId
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

enum class ImportServerType(
    val label: String,
) {
    PLEX("Plex"),
    JELLYFIN("Jellyfin"),
}

/** Another media server. This is no data class, as its text would contain the token. */
@Serializable
class ImportSource(
    val type: ImportServerType,
    val address: String,
    /** The token of the owner for Plex, an API key for Jellyfin. AnyStream doesn't store it. */
    val token: String,
)

@Poko
@Serializable
class ImportServer(
    val name: String,
    val version: String?,
    val users: List<ImportServerUser>,
    val libraries: List<ImportServerLibrary>,
)

@Poko
@Serializable
class ImportServerUser(
    val id: String,
    val name: String,
    /** False when the server only tells what the user watched to the end, but no positions and lists. */
    val hasEverything: Boolean = true,
)

@Poko
@Serializable
class ImportServerLibrary(
    val name: String,
    /** Only libraries with movies and shows are read. */
    val isSupported: Boolean,
)

/** This is no data class either, see [ImportSource]. */
@Serializable
class ImportRequest(
    val source: ImportSource,
    /** The users of AnyStream by the ids of those on the other server. */
    val users: Map<String, UserId>,
    /** Only find out what would be imported. */
    val isPreview: Boolean,
)

/** The last import since the server started, which can still be running. */
@Serializable
data class ImportStatus(
    val isPreview: Boolean,
    val isRunning: Boolean,
    val isCancelled: Boolean = false,
    /** What it does at the moment. */
    val step: String? = null,
    val done: Int = 0,
    /** Null while nobody knows. */
    val total: Int? = null,
    val users: List<ImportedUser> = emptyList(),
    /** Only the first ones of [unmatchedCount]. */
    val unmatched: List<UnmatchedTitle> = emptyList(),
    val unmatchedCount: Int = 0,
    /** Why it ended too early. */
    val problem: String? = null,
)

@Serializable
data class ImportedUser(
    val userId: UserId,
    /** On the other server. */
    val name: String,
    val watched: ImportCount = ImportCount(),
    val positions: ImportCount = ImportCount(),
    val watchlist: ImportCount = ImportCount(),
    val playlists: ImportCount = ImportCount(),
    val ratings: ImportCount = ImportCount(),
)

@Serializable
data class ImportCount(
    val new: Int = 0,
    /** Imported before, or newer in AnyStream. */
    val unchanged: Int = 0,
)

/** Something that AnyStream doesn't have, or can't recognize for certain. */
@Poko
@Serializable
class UnmatchedTitle(
    val title: String,
    /** How many episodes of an unknown show, 0 for anything else. */
    val episodes: Int = 0,
    val fileName: String? = null,
)
