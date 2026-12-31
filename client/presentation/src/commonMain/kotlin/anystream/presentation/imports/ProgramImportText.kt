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
package anystream.presentation.imports

import anystream.models.ImportProgram
import anystream.models.ImportRecordKind
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramFolderSuggestion
import anystream.models.api.ProgramHandoverInfo
import anystream.models.api.ProgramImportRun
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewItem
import anystream.models.api.ProgramPreviewValue
import anystream.models.api.ProgramSource
import anystream.presentation.account.count
import anystream.presentation.downloads.formatBytes
import anystream.presentation.server.missingText
import anystream.presentation.settings.things.toDayAndTime

/** Null is a program that only newer servers know. */
val ImportProgram?.name: String get() = this?.label ?: "The program"

val ImportProgram.addressExample: String
    get() = when (this) {
        ImportProgram.RADARR -> "http://192.168.1.10:7878"
        ImportProgram.PROWLARR -> "http://192.168.1.10:9696"
        ImportProgram.SONARR -> "http://192.168.1.10:8989"
    }

/** In which order they are offered. Sites come last, as the others know theirs. */
val IMPORT_PROGRAMS = listOf(ImportProgram.RADARR, ImportProgram.SONARR, ImportProgram.PROWLARR)

/** What a program has, in words. */
class ProgramUnits(
    /** Like "show". */
    val title: String,
    /** What has a file, like "episode". */
    val item: String,
) {
    val titles: String get() = "${title}s"
    val items: String get() = "${item}s"
}

private val MOVIES = ProgramUnits(title = "movie", item = "movie")
private val SHOWS = ProgramUnits(title = "show", item = "episode")

val ImportProgram?.units: ProgramUnits
    get() = when (this) {
        ImportProgram.SONARR -> SHOWS
        ImportProgram.RADARR, ImportProgram.PROWLARR, null -> MOVIES
    }

/** Whether it has more than sites. */
val ImportProgram.hasTitles: Boolean get() = this != ImportProgram.PROWLARR

/** What was taken over from it. */
fun ProgramSource.details(): List<String> =
    listOfNotNull(
        address,
        titleCount.counted(program.units.title),
        siteCount.counted("site"),
        when {
            wasInterrupted -> null
            importedAt != null -> "Imported ${checkNotNull(importedAt).toDayAndTime()}"
            else -> "Not imported yet"
        },
    )

/** Who takes care of its titles, null when there are none. */
fun ProgramSource.managingText(): String? =
    if (managedCount > 0) {
        "$name takes care of ${count(managedCount.toLong(), program.units.title)}"
    } else {
        handedOverAt?.let { "AnyStream has taken care of its ${program.units.titles} since ${it.toDayAndTime()}" }
    }

val ProgramPreviewGroup?.label: String
    get() = when (this) {
        ProgramPreviewGroup.NEW -> "New"
        ProgramPreviewGroup.CHANGED -> "Changed"
        ProgramPreviewGroup.BOTH_CHANGED -> "Changed in both"
        ProgramPreviewGroup.REMOVED_THERE -> "Removed there"
        ProgramPreviewGroup.REMOVED_HERE -> "Removed here"
        ProgramPreviewGroup.UNCHANGED -> "Unchanged"
        ProgramPreviewGroup.NOT_POSSIBLE -> "Not possible"
        null -> "Other"
    }

/** What isn't clear from its [label], null for the others. */
fun ProgramPreviewGroup?.help(program: String): String? =
    when (this) {
        ProgramPreviewGroup.BOTH_CHANGED -> "What you have set in AnyStream stays."

        ProgramPreviewGroup.REMOVED_THERE -> "They are no longer in $program. Selected ones aren't monitored anymore."

        ProgramPreviewGroup.REMOVED_HERE -> "You removed them after an earlier import."

        ProgramPreviewGroup.NEW,
        ProgramPreviewGroup.CHANGED,
        ProgramPreviewGroup.UNCHANGED,
        ProgramPreviewGroup.NOT_POSSIBLE,
        null,
        -> null
    }

/** Whether there is anything to choose. */
val ProgramPreviewGroup?.isSelectable: Boolean
    get() = this != null && this != ProgramPreviewGroup.UNCHANGED && this != ProgramPreviewGroup.NOT_POSSIBLE &&
        this != ProgramPreviewGroup.BOTH_CHANGED

/** Only file names can be replaced although somebody has chosen others here. */
val ProgramPreviewItem.isSelectable: Boolean
    get() = group.isSelectable || (kind == null && key.startsWith(NAMES_KEY) && group == ProgramPreviewGroup.BOTH_CHANGED)

/** Why it can't be chosen, null when it can be or its problem says it. Titles are below the name of their group instead. */
val ProgramPreviewItem.notSelectableText: String?
    get() = when {
        isSelectable || problem != null -> null
        group == ProgramPreviewGroup.UNCHANGED -> "AnyStream has it already."
        group == ProgramPreviewGroup.BOTH_CHANGED -> "What you have set in AnyStream stays."
        else -> null
    }

private const val NAMES_KEY = "names:"

/** Who takes care of the titles after an import from it. */
fun ProgramSource?.keepsText(
    name: String,
    units: ProgramUnits = this?.program.units,
): String =
    if (this?.handedOverAt == null) {
        "$name keeps taking care of these ${units.titles} until you switch over."
    } else {
        "AnyStream already takes care of the ${units.titles} that you switched over. $name only takes care of new ones."
    }

/** What isn't there after an import, null when everything is. */
fun ProgramSource.problemText(): String? =
    when (problemCount) {
        0 -> null
        1 -> "1 item wasn't fully imported. You find it in the menu of $name."
        else -> "$problemCount items weren't fully imported. You find them in the menu of $name."
    }

/** Null for patterns of file names. */
val ImportRecordKind?.heading: String
    get() = when (this) {
        ImportRecordKind.MOVIE -> "Movies"
        ImportRecordKind.FILE -> "Files"
        ImportRecordKind.PROFILE -> "Quality profiles"
        ImportRecordKind.SITE -> "Sites"
        ImportRecordKind.BLOCKED_RELEASE -> "Blocked releases"
        ImportRecordKind.SHOW -> "Shows"
        null -> "File names"
    }

/** Like "Quality: HD-1080p", or "Quality: HD-1080p instead of 4K" when the server has another value. */
val ProgramPreviewValue.text: String
    get() = when (val present = present?.takeIf { it != value }) {
        null -> "$name: $value"
        else -> "$name: $value instead of $present"
    }

/** Files that stay as they are, null when there are none. */
val ProgramPreview.unknownSourceText: String?
    get() = when (unknownSourceCount) {
        0 -> null
        1 -> "1 file without a known source. It isn't replaced automatically."
        else -> "${unknownSourceCount.grouped()} files without a known source. They aren't replaced automatically."
    }

/** Titles that aren't in the preview at all, null when there are none. */
val ProgramPreview.ignoredText: String?
    get() = ignoredCount.counted(program.units.title)?.let {
        "$it without a file ${if (ignoredCount == 1) "isn't" else "aren't"} monitored there and left out."
    }

/** Like "1,240". */
private fun Int.grouped(): String =
    toString()
        .reversed()
        .chunked(3)
        .joinToString(",")
        .reversed()

/** How many single episodes differ, null when none does. */
val ProgramPreviewItem.notesText: String?
    get() = when (noteCount) {
        0 -> null
        1 -> "1 episode isn't clear"
        else -> "$noteCount episodes aren't clear"
    }

/** Those that aren't listed, null when all are. */
val ProgramPreviewItem.moreNotesText: String?
    get() = (noteCount - notes.size).takeIf { it > 0 }?.let { "and $it more" }

/** Without its title and problem. */
fun ProgramPreviewItem.details(): List<String> = values.map { it.text } + listOfNotNull(fileName)

val ProgramFolderSuggestion.text: String
    get() = "$serverPath ($libraryName)"

/** How sure it is. Null when no files were looked for. */
val ProgramFolderSuggestion.foundText: String?
    get() = "$foundCount of $checkedCount files found".takeIf { checkedCount > 0 }

/** What stays in the other program for now. */
fun ProgramConnectionInfo.downloadsText(): List<String> =
    listOfNotNull(
        "${program.name} still downloads ${count(runningDownloads.toLong(), program.units.item)}. It finishes them itself."
            .takeIf { runningDownloads > 0 },
        seedingCount.takeIf { it > 0 }?.let {
            val torrents = count(it.toLong(), "torrent")
            val stay = if (it == 1) "seeds and stays" else "seed and stay"
            "$torrents still $stay in the download client (${formatBytes(seedingBytes)})."
        },
    )

/** Like "Reading movies · 200 of 900". */
fun progressText(
    step: String?,
    done: Int,
    total: Int?,
): String = listOfNotNull(step ?: "Starting", total?.let { "$done of $it" }).joinToString(" · ")

val ProgramPreview.progress: String get() = progressText(step, done, total)

/** How an import went, or how far it is. */
fun ProgramImportRun.stateText(): String =
    when {
        isRunning -> progressText(step, done, total)
        isCancelled -> "Canceled. Anything already imported is kept."
        problem != null -> "Stopped early. Anything already imported is kept."
        else -> "Import finished"
    }

/** Like "980 movies" and "3 quality profiles". */
fun ProgramImportRun.countTexts(): List<String> =
    counts.filter { it.count > 0 }.map { count(it.count.toLong(), it.kind.unit) } +
        listOfNotNull("$skippedCount left out".takeIf { skippedCount > 0 })

private val ImportRecordKind?.unit: String
    get() = when (this) {
        ImportRecordKind.MOVIE -> "movie"
        ImportRecordKind.FILE -> "file"
        ImportRecordKind.PROFILE -> "quality profile"
        ImportRecordKind.SITE -> "site"
        ImportRecordKind.BLOCKED_RELEASE -> "blocked release"
        ImportRecordKind.SHOW -> "show"
        null -> "file name pattern"
    }

/**
 * Like "312 monitored movies are missing, about 2.5 TB. 1.1 TB is free." or "812 episodes of 64 shows are missing, about
 * 1.4 TB.", null when nothing is missing.
 */
fun ProgramHandoverInfo.missingText(units: ProgramUnits = MOVIES): String? {
    if (missingCount == 0) return null
    if (units.item == units.title) {
        return missingText(
            missingCount,
            missingBytes,
            freeBytes,
            one = "1 monitored ${units.item} is missing",
            several = "$missingCount monitored ${units.items} are missing",
        )
    }
    val titles = missingTitleCount.counted(units.title)?.let { " of $it" }.orEmpty()
    return missingText(
        missingCount,
        missingBytes,
        freeBytes,
        one = "1 ${units.item}$titles is missing",
        several = "$missingCount ${units.items}$titles are missing",
    )
}

/** Null when all files are there. */
fun ProgramHandoverInfo.goneText(units: ProgramUnits = MOVIES): String? =
    goneCount.takeIf { it > 0 }?.let {
        if (it == 1) {
            "The file of 1 ${units.item} wasn't found. It counts as deleted and isn't downloaded again."
        } else {
            "The files of $it ${units.items} weren't found. They count as deleted and aren't downloaded again."
        }
    }

/** Null when no file could be better. What happens then depends on the mode of the automatic downloads. */
fun ProgramHandoverInfo.upgradeText(units: ProgramUnits = MOVIES): String? =
    upgradeCount.counted(units.item)?.let { "$it could get a better file." }

private fun Int.counted(unit: String): String? = takeIf { it > 0 }?.let { count(it.toLong(), unit) }
