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

import anystream.models.ColonStyle
import anystream.models.DirectoryId
import anystream.models.EpisodeStyle
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.TolerantEnumSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

const val FILE_NAME_PATTERN_LENGTH_MAX = 512

internal object ColonStyleSerializer : TolerantEnumSerializer<ColonStyle>(ColonStyle.entries)

internal object EpisodeStyleSerializer : TolerantEnumSerializer<EpisodeStyle>(EpisodeStyle.entries)

/** How files are named, with tokens like `{Movie Title} ({Release Year})`. */
@Poko
@Serializable
class FileNamePatterns(
    /** The folder of a movie or a show. */
    val titleFolder: String,
    /** The file of a movie, or of usual episodes. */
    val file: String,
    /** The others are only for shows. Null for the usual ones. */
    val seasonFolder: String? = null,
    val specialsFolder: String? = null,
    val dailyFile: String? = null,
    val animeFile: String? = null,
    @Serializable(ColonStyleSerializer::class)
    val colonStyle: ColonStyle? = ColonStyle.SMART,
    @Serializable(EpisodeStyleSerializer::class)
    val episodeStyle: EpisodeStyle? = EpisodeStyle.PREFIXED_RANGE,
)

/** What files are named after, and where new titles go. */
@Poko
@Serializable
class LibraryImportSettings(
    val patterns: FileNamePatterns,
    /** One of [LibraryImportInfo.folders], null for the first. */
    val directoryId: DirectoryId? = null,
)

@Poko
@Serializable
class LibraryImportFolder(
    val id: DirectoryId,
    val path: String,
)

@Poko
@Serializable
class LibraryImportInfo(
    val libraryId: LibraryId,
    val name: String,
    val mediaKind: MediaKind,
    /** Null as long as nothing is imported into it. */
    val settings: LibraryImportSettings? = null,
    val folders: List<LibraryImportFolder> = emptyList(),
    /** How files get into it from each client, by its name. */
    val checks: Map<String, List<LibraryFolderCheck>> = emptyMap(),
)

/** Patterns to start with. Clients have the names. */
enum class FileNamePreset {
    /** `Movie Title (Year)` and `Show - S01E02 - Episode Title`. */
    SIMPLE,

    /** The same with the quality at the end. */
    WITH_QUALITY,
}

internal object FileNamePresetSerializer : TolerantEnumSerializer<FileNamePreset>(FileNamePreset.entries)

@Poko
@Serializable
class FileNamePresetInfo(
    @Serializable(FileNamePresetSerializer::class)
    val preset: FileNamePreset?,
    val mediaKind: MediaKind,
    val patterns: FileNamePatterns,
)

@Poko
@Serializable
class LibraryImportsResponse(
    /** All libraries for movies and shows. */
    val libraries: List<LibraryImportInfo> = emptyList(),
    val presets: List<FileNamePresetInfo> = emptyList(),
)

/** Which of the patterns something is about. */
enum class FileNamePatternField {
    TITLE_FOLDER,
    FILE,
    SEASON_FOLDER,
    SPECIALS_FOLDER,
    DAILY_FILE,
    ANIME_FILE,
}

internal object FileNamePatternFieldSerializer : TolerantEnumSerializer<FileNamePatternField>(FileNamePatternField.entries)

enum class FileNameIssueKind {
    EMPTY,

    /** There is no such token, see [FileNameIssue.text]. */
    UNKNOWN_TOKEN,

    /** For example an episode in the folder of a show. */
    TOKEN_NOT_ALLOWED,
    UNCLOSED_BRACE,
    CHARACTER_NOT_ALLOWED,
    MISSING_TITLE_OR_YEAR,
    MISSING_EPISODE,
    MISSING_SEASON,
    TOO_LONG,

    /** A scan wouldn't find the title by the names. */
    NOT_READABLE,
}

internal object FileNameIssueKindSerializer : TolerantEnumSerializer<FileNameIssueKind>(FileNameIssueKind.entries)

/** Why a pattern can't be saved. */
@Poko
@Serializable
class FileNameIssue(
    @Serializable(FileNamePatternFieldSerializer::class)
    val field: FileNamePatternField?,
    @Serializable(FileNameIssueKindSerializer::class)
    val kind: FileNameIssueKind?,
    /** The part of the pattern that is wrong. */
    val text: String? = null,
    /** Where it starts. */
    val position: Int? = null,
)

/** The path of a well known title, which the library doesn't need to have. */
@Poko
@Serializable
class FileNameExample(
    @Serializable(FileNamePatternFieldSerializer::class)
    val field: FileNamePatternField?,
    /** Below the folder of the library. */
    val path: String,
    /** Whether a scan would find the title by this name. */
    val isReadable: Boolean = true,
)

@Poko
@Serializable
class FileNamePreviewBody(
    /** Doesn't change the examples anymore, as titles of the library can be confusing in them. */
    val libraryId: LibraryId? = null,
    val mediaKind: MediaKind,
    val patterns: FileNamePatterns,
)

/** Also the answer when settings can't be saved. */
@Poko
@Serializable
class FileNamePreviewResponse(
    /** Of all patterns without an issue. */
    val examples: List<FileNameExample> = emptyList(),
    /** Empty when the patterns can be saved. */
    val issues: List<FileNameIssue> = emptyList(),
)
