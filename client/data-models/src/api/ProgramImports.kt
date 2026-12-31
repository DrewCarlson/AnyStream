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

import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.ImportProgramSerializer
import anystream.models.ImportRecordKind
import anystream.models.ImportRecordKindSerializer
import anystream.models.ImportSourceId
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.TolerantEnumSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

const val PROGRAM_NOTES_MAX = 20

/** A program that something was taken over from. */
@Poko
@Serializable
class ProgramSource(
    val id: ImportSourceId,
    @Serializable(ImportProgramSerializer::class)
    val program: ImportProgram?,
    val name: String,
    /** Without a login. */
    val address: String,
    val version: String? = null,
    val folders: List<ImportFolder> = emptyList(),
    /** Null when no import was completed. */
    val importedAt: Instant? = null,
    /** Whether the last import didn't get to its end. */
    val wasInterrupted: Boolean = false,
    /** Null as long as it takes care of its movies. */
    val handedOverAt: Instant? = null,
    val titleCount: Int = 0,
    /** Monitored ones or those with a file, 0 for movies. */
    val episodeCount: Int = 0,
    /** How many of the titles it still takes care of. */
    val managedCount: Int = 0,
    val profileCount: Int = 0,
    val siteCount: Int = 0,
    val problemCount: Int = 0,
)

@Poko
@Serializable
class ProgramSourcesResponse(
    val sources: List<ProgramSource> = emptyList(),
    /** The last one since the server started, which can still be running. */
    val run: ProgramImportRun? = null,
)

/** This is no data class, as its text would contain the key. */
@Serializable
class ConnectProgramBody(
    val program: ImportProgram,
    val address: String,
    /** Only kept in memory, for the person who entered it. */
    val key: String,
)

/** What a program has, for choosing what goes where. */
@Poko
@Serializable
class ProgramConnectionInfo(
    /** Valid for a while, and only for the person who connected. */
    val connectionId: String,
    @Serializable(ImportProgramSerializer::class)
    val program: ImportProgram?,
    val name: String,
    val version: String? = null,
    /** Set when something was taken over from it before. */
    val sourceId: ImportSourceId? = null,
    val folders: List<ProgramFolder> = emptyList(),
    val profiles: List<ProgramProfile> = emptyList(),
    /** Downloads that aren't finished. */
    val runningDownloads: Int = 0,
    /** Torrents that are still seeded. They stay where they are. */
    val seedingCount: Int = 0,
    val seedingBytes: Long = 0,
    /** Complete sentences for people. */
    val warnings: List<String> = emptyList(),
)

@Poko
@Serializable
class ProgramFolder(
    val path: String,
    val titleCount: Int = 0,
    /** Folders of the server that it could be, the best one first. */
    val suggestions: List<ProgramFolderSuggestion> = emptyList(),
    /** Monitored ones or those with a file, 0 for movies. */
    val episodeCount: Int = 0,
)

@Poko
@Serializable
class ProgramFolderSuggestion(
    val serverPath: String,
    val libraryId: LibraryId,
    val libraryName: String,
    /** How many of the [checkedCount] files that were looked for are there with the same size. */
    val foundCount: Int = 0,
    val checkedCount: Int = 0,
)

@Poko
@Serializable
class ProgramProfile(
    val id: Int,
    val name: String,
    val titleCount: Int = 0,
    /** What it accepts, the best first. Those in one list are equally good. */
    val qualities: List<List<String>> = emptyList(),
    /** Names of what isn't taken over, like custom formats. */
    val notImported: List<String> = emptyList(),
    /** One of the server that is the same. */
    val suggestedId: QualityProfileId? = null,
)

@Poko
@Serializable
class PreviewProgramBody(
    val connectionId: String,
    val folders: List<ImportFolder> = emptyList(),
    /** Those of the server by the ids of the others. Missing ones are created. */
    val profiles: Map<Int, QualityProfileId> = emptyMap(),
    /** The answer to [ProgramPreview.asksIfSame]. */
    val isSame: Boolean? = null,
    /** The ids of the [SiteRoute]s that were chosen, by the ids of the sites there. See [ProgramPreviewItem.siteChoices]. */
    val sites: Map<Int, String> = emptyMap(),
)

/** What a line of the preview is about, also decides whether it's selected at first. */
enum class ProgramPreviewGroup(
    val isPreselected: Boolean = false,
) {
    NEW(isPreselected = true),

    /** Only the other program has changed it since the last import. */
    CHANGED(isPreselected = true),

    /** Both have changed it, the value of the server stays. */
    BOTH_CHANGED,

    /** Gone from the other program. Selecting it stops monitoring, or turns a site off. */
    REMOVED_THERE,

    /** Was taken over before and removed by a person. */
    REMOVED_HERE,
    UNCHANGED,

    /** Can't be taken over, see [ProgramPreviewItem.problem]. */
    NOT_POSSIBLE,
}

internal object ProgramPreviewGroupSerializer : TolerantEnumSerializer<ProgramPreviewGroup>(ProgramPreviewGroup.entries)

@Poko
@Serializable
class ProgramPreview(
    val id: String,
    @Serializable(ImportProgramSerializer::class)
    val program: ImportProgram?,
    /** Whether the program is still being read. Everything below isn't complete until then. */
    val isRunning: Boolean = false,
    /** What it does at the moment. */
    val step: String? = null,
    val done: Int = 0,
    /** Null while nobody knows. */
    val total: Int? = null,
    /** Why it ended too early. */
    val problem: String? = null,
    /** Whether it could be another program, then the [warnings] say why. Nothing can be selected before the answer. */
    val asksIfSame: Boolean = false,
    val titleCounts: List<ProgramPreviewCount> = emptyList(),
    /** Titles that are neither monitored nor have a file. */
    val ignoredCount: Int = 0,
    /** Everything but the movies: profiles, patterns, sites and blocked releases. */
    val others: List<ProgramPreviewItem> = emptyList(),
    /** Complete sentences for people. */
    val warnings: List<String> = emptyList(),
    /** Files whose source nobody knows, so that they aren't replaced. */
    val unknownSourceCount: Int = 0,
)

@Poko
@Serializable
class ProgramPreviewCount(
    @Serializable(ProgramPreviewGroupSerializer::class)
    val group: ProgramPreviewGroup?,
    val count: Int,
    /** How many of them are selected at first. Null when [ProgramPreviewGroup.isPreselected] says it for all. */
    val preselectedCount: Int? = null,
)

@Poko
@Serializable
class ProgramPreviewItem(
    /** For [ProgramSelection]. */
    val key: String,
    /** Null for patterns of file names, and for what only newer servers know. */
    @Serializable(ImportRecordKindSerializer::class)
    val kind: ImportRecordKind? = null,
    @Serializable(ProgramPreviewGroupSerializer::class)
    val group: ProgramPreviewGroup?,
    val title: String,
    val year: Int? = null,
    /** Set when the server has the movie. */
    val metadataId: MetadataId? = null,
    val fileName: String? = null,
    /** What would be stored, like the profile or the priority. */
    val values: List<ProgramPreviewValue> = emptyList(),
    /** Why it can't be taken over, or only in part. A complete sentence. */
    val problem: String? = null,
    /** Single episodes that differ, as complete sentences. At most [PROGRAM_NOTES_MAX]. */
    val notes: List<String> = emptyList(),
    /** Also those that aren't in [notes]. */
    val noteCount: Int = 0,
    /** Whether it's selected at first. Null when [ProgramPreviewGroup.isPreselected] says it. */
    val isPreselected: Boolean? = null,
    /**
     * What a site can be when the server can't tell it by its address and name, for [PreviewProgramBody.sites]. Empty when it can only be
     * chosen from the whole [SiteCatalog], and null when there is nothing to choose.
     */
    val siteChoices: List<ProgramSiteChoice>? = null,
    /** The [SiteRoute] that was chosen, also at an earlier import. */
    val chosenSite: String? = null,
    /** Of the site in the other program, for [PreviewProgramBody.sites]. */
    val siteId: Int? = null,
)

/** One of the ways to connect to a site that could be meant. */
@Poko
@Serializable
class ProgramSiteChoice(
    /** Of the [SiteRoute]. */
    val routeId: String,
    val name: String,
)

/** One value, for people. */
@Poko
@Serializable
class ProgramPreviewValue(
    val name: String,
    /** Of the other program. */
    val value: String,
    /** Of the server, null when it has none. */
    val present: String? = null,
)

@Poko
@Serializable
class ProgramPreviewPage(
    val items: List<ProgramPreviewItem> = emptyList(),
    val nextCursor: String? = null,
)

/** What is taken over. Items without an entry stay as [ProgramPreviewItem.isPreselected] and [ProgramPreviewGroup.isPreselected] say. */
@Poko
@Serializable
class ProgramSelection(
    val selected: Set<String> = emptySet(),
    val deselected: Set<String> = emptySet(),
    /** Whole groups, before the single items. */
    val groups: Map<String, Boolean> = emptyMap(),
)

@Poko
@Serializable
class ImportProgramBody(
    val previewId: String,
    val selection: ProgramSelection = ProgramSelection(),
)

@Poko
@Serializable
class ProgramImportRun(
    @Serializable(ImportProgramSerializer::class)
    val program: ImportProgram?,
    val isRunning: Boolean,
    val isCancelled: Boolean = false,
    /** What it does at the moment. */
    val step: String? = null,
    val done: Int = 0,
    val total: Int? = null,
    /** How many movies, files, profiles, sites and blocked releases were stored. */
    val counts: List<ProgramImportCount> = emptyList(),
    /** What has changed since the preview, or couldn't be stored. */
    val skippedCount: Int = 0,
    /** Why it ended too early. */
    val problem: String? = null,
)

@Poko
@Serializable
class ProgramImportCount(
    @Serializable(ImportRecordKindSerializer::class)
    val kind: ImportRecordKind?,
    val count: Int,
)

/** Something that couldn't be taken over. */
@Poko
@Serializable
class ProgramProblem(
    @Serializable(ImportRecordKindSerializer::class)
    val kind: ImportRecordKind?,
    val title: String,
    /** A complete sentence. */
    val problem: String,
)

@Poko
@Serializable
class ProgramProblemsResponse(
    val problems: List<ProgramProblem> = emptyList(),
)

/** What it means when the server takes care of the movies of a program. */
@Poko
@Serializable
class ProgramHandoverInfo(
    /** Movies that it takes care of at the moment. */
    val managedCount: Int = 0,
    /** Monitored movies that are available and have no file. */
    val missingCount: Int = 0,
    /** Of the movies or shows that [missingCount] is about. */
    val missingTitleCount: Int = 0,
    val missingBytes: Long = 0,
    /** On the disks that they would go to, null when it isn't known. */
    val freeBytes: Long? = null,
    /** Movies whose file isn't there anymore. They aren't missing, and are never downloaded again by themselves. */
    val goneCount: Int = 0,
    /** Monitored movies whose file could be replaced by a better one. */
    val upgradeCount: Int = 0,
    /** False when the last import is too old or was interrupted. */
    val hasRecentImport: Boolean = false,
    /** Whether something still answers at its address. */
    val isAnswering: Boolean = false,
)

@Poko
@Serializable
class HandOverBody(
    /** Whether movies that are missing already are downloaded too. */
    val includesMissing: Boolean = false,
    /** Whether the person says that it doesn't download movies anymore. Needed while it still answers. */
    val isTurnedOff: Boolean = false,
)
