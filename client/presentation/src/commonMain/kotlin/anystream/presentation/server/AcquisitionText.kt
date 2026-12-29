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

import anystream.client.api.AcquisitionsException
import anystream.client.util.seasonsLabel
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ChosenBy
import anystream.models.CopyStep
import anystream.models.DownloadProtocol
import anystream.models.ImportStep
import anystream.models.MetadataId
import anystream.models.OtherReleaseState
import anystream.models.api.AcquisitionAction
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionEvent
import anystream.models.api.AcquisitionFile
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.ClientDownloadState
import anystream.models.api.TitleAcquisition
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val CHECK_CONNECTION = "Check your connection and try again."
private const val OTHER_CLIENT = "the download client"
private const val MINUTES_OF_DAY = 24 * 60

/** More of them say less than their number. */
private const val SHOWN_EPISODE_RANGES = 3

/** The order of the queue. */
enum class AcquisitionGroup(
    val label: String,
) {
    PROBLEM("Needs attention"),
    FAILED("Failed"),
    ACTIVE("Downloading"),
    SEEDING("Seeding"),
    NOT_SEEDING("Not seeding"),
    COMPLETE("Finished"),
}

val AcquisitionInfo.group: AcquisitionGroup
    get() = when (state) {
        AcquisitionState.NEEDS_ATTENTION -> AcquisitionGroup.PROBLEM

        AcquisitionState.FAILED -> AcquisitionGroup.FAILED

        // It only stays for its site.
        AcquisitionState.DOWNLOADING if isSuperseded -> AcquisitionGroup.FAILED

        AcquisitionState.SENDING,
        AcquisitionState.CHECKING,
        AcquisitionState.DOWNLOADING,
        AcquisitionState.IMPORTING,
        null,
        -> AcquisitionGroup.ACTIVE

        AcquisitionState.SEEDING -> if (seeds) AcquisitionGroup.SEEDING else AcquisitionGroup.NOT_SEEDING

        AcquisitionState.FINISHED, AcquisitionState.CANCELLED -> AcquisitionGroup.COMPLETE
    }

/** The movie or show. The name of the release when there is none. */
val AcquisitionInfo.displayTitle: String get() = title ?: releaseTitle

val AcquisitionInfo.stateLabel: String
    get() = when (state) {
        AcquisitionState.SENDING -> "Adding"

        AcquisitionState.CHECKING -> "Checking files"

        AcquisitionState.DOWNLOADING if isSuperseded -> otherRelease?.label ?: "No sources"

        AcquisitionState.DOWNLOADING -> when (clientState) {
            // It's loaded, but the server hasn't gone on yet.
            ClientDownloadState.FINISHED, ClientDownloadState.SEEDING -> "Downloaded"

            ClientDownloadState.UNKNOWN, null -> "Downloading"

            else -> downloadStateLabel(clientState, protocol)
        }

        AcquisitionState.IMPORTING -> when (copyStep) {
            CopyStep.COPYING -> "Copying to your library"
            CopyStep.COMPARING -> "Comparing the copy with the download"
            null -> "Adding to your library"
        }

        AcquisitionState.SEEDING -> if (seeds) "Seeding" else "Not seeding"

        AcquisitionState.NEEDS_ATTENTION -> "Needs attention"

        AcquisitionState.FINISHED -> "Finished"

        AcquisitionState.FAILED -> otherRelease?.label ?: "Failed"

        AcquisitionState.CANCELLED -> "Canceled"

        null -> "Unknown status"
    }

/** From 0 to 100, of the download or of its copy. Null before anything is there, and once the data is complete. */
val AcquisitionInfo.percentDone: Double?
    get() {
        if (group == AcquisitionGroup.FAILED) return null
        val part = when (state) {
            AcquisitionState.DOWNLOADING -> progress
            AcquisitionState.IMPORTING -> copyProgress
            else -> null
        }
        return part?.takeIf { it > 0f && it < 1f }?.let { it * 100.0 }
    }

/** What can be done with it at the moment. */
val AcquisitionInfo.control: DownloadControl?
    get() {
        if (!canPause || state != AcquisitionState.DOWNLOADING || group == AcquisitionGroup.FAILED) return null
        return when (clientState) {
            ClientDownloadState.PAUSED -> DownloadControl.RESUME

            ClientDownloadState.LOADING_METADATA,
            ClientDownloadState.QUEUED,
            ClientDownloadState.DOWNLOADING,
            ClientDownloadState.STALLED,
            -> DownloadControl.PAUSE

            else -> null
        }
    }

/**
 * What is known about it, with its state first. Problems are only described by [problemText].
 *
 * @param clientName null when there is only one client.
 */
fun AcquisitionInfo.details(
    clientName: String?,
    formatBytes: (Long) -> String,
): List<String> {
    if (group == AcquisitionGroup.FAILED) {
        val reason = failureText.takeIf { otherRelease != null }
        return listOfNotNull(reason, versionLabel, clientName.takeUnless { hasKeptFiles })
    }
    val waitingText = waitingText
    val isDownloading = state == AcquisitionState.DOWNLOADING && bytesPerSecond > 0
    val isSeeding = state == AcquisitionState.SEEDING
    // The heading says the same.
    val stateLabel = stateLabel.takeUnless { group == AcquisitionGroup.PROBLEM || isSeeding }
    return listOfNotNull(
        waitingText.takeUnless { group == AcquisitionGroup.PROBLEM } ?: stateLabel,
        percentDone?.roundToInt()?.takeIf { it > 0 }?.let { "$it%" },
        if (isDownloading) "${formatBytes(bytesPerSecond)}/s" else null,
        if (isDownloading) secondsLeft?.let(::formatTimeLeft) else null,
        if (isSeeding && seeds) seedingText else null,
        keptText.takeIf { isSeeding },
        if (isSeeding && uploadBytesPerSecond > 0) "Uploading at ${formatBytes(uploadBytesPerSecond)}/s" else null,
        quality,
        sizeBytes?.takeIf { it > 0 }?.let(formatBytes),
        versionLabel,
        clientName?.takeUnless { waiting in WAITING_FOR_CLIENT && waitingText != null },
    )
}

val OtherReleaseState.label: String
    get() = when (this) {
        OtherReleaseState.SEARCHING -> "Looking for another release"
        OtherReleaseState.NOT_FOUND -> "No other release found"
    }

/** What comes next for a download of [AcquisitionGroup.FAILED], or why it failed when nothing does. */
val AcquisitionInfo.outcomeText: String get() = otherRelease?.label ?: failureText

/** Why a download of [AcquisitionGroup.FAILED] can't be used. */
val AcquisitionInfo.failureText: String
    get() {
        val reason = reason ?: AcquisitionReason.STALLED.takeIf { isSuperseded }
        val isMovie = metadataId?.let { episodes.isEmpty() }
        val text = reason?.text(clientName, libraryName, isMovie, protocol) ?: "Something went wrong"
        return listOfNotNull(text, reasonDetail).joinToString(" · ")
    }

/** Whether a download of [AcquisitionGroup.FAILED] still has files in its client. The others are deleted there. */
val AcquisitionInfo.hasKeptFiles: Boolean get() = isBorrowed || keptReason != null || state != AcquisitionState.FAILED

/** What the files of a download of [AcquisitionGroup.FAILED] take up. Null when it isn't known, or nothing. */
fun AcquisitionInfo.keptSizeText(formatBytes: (Long) -> String): String? {
    if (!hasKeptFiles) return null
    val size = sizeBytes?.takeIf { it > 0 } ?: return null
    if (completedAt != null) return formatBytes(size)
    // Nobody looks at a failed one anymore, and it can go on in the client when it wasn't stopped.
    val left = leftBytes ?: return "up to ${formatBytes(size)}"
    return (size - left).takeIf { it > 0 }?.let(formatBytes)
}

/** Why the files of a download of [AcquisitionGroup.FAILED] still take up space. */
fun AcquisitionInfo.keptFilesText(formatBytes: (Long) -> String): String? {
    if (!hasKeptFiles) return null
    val why = when (keptReason) {
        AcquisitionKeptReason.PARTLY_IMPORTED -> "because not everything was added to your library"

        AcquisitionKeptReason.LIBRARY_FILE_MISSING -> "because the file in your library is missing or has changed"

        AcquisitionKeptReason.REMOVAL_TURNED_OFF -> "until you remove them"

        AcquisitionKeptReason.USED_BY_LIBRARY -> "because your library may use them"

        AcquisitionKeptReason.FILES_WERE_THERE -> "because some may have been there before"

        AcquisitionKeptReason.ADDED_BY_PERSON -> "because you downloaded them before you chose the title"

        AcquisitionKeptReason.FINISHED_AFTER_ALL -> "because the download finished after all"

        AcquisitionKeptReason.PRIVATE_TRACKER, null -> when {
            isBorrowed -> "because they were there before"
            isPrivate == true -> "because it's from a private tracker"
            isPrivate == false -> "because its site requires seeding"
            else -> "because its tracker may be private"
        }
    }
    val files = listOfNotNull("Its files", keptSizeText(formatBytes)?.let { "($it)" }).joinToString(" ")
    return "$files stay in ${clientName ?: OTHER_CLIENT} $why"
}

/** Their text has the name of the client. */
private val WAITING_FOR_CLIENT = setOf(AcquisitionWaitingReason.CLIENT_UNREACHABLE, AcquisitionWaitingReason.CLIENT_PAUSED)

/** How far it is with its seeding goal. */
val AcquisitionInfo.seedingText: String?
    get() {
        val ratio = ratio?.let(::formatRatio)
        val ratioGoal = ratioGoal?.let(::formatRatio)
        val minutesLeft = seedMinutesGoal?.let { goal -> seededSeconds?.let { goal - it / 60 } }
        return listOfNotNull(
            when {
                ratio != null && ratioGoal != null -> "Ratio $ratio of $ratioGoal"
                ratio != null -> "Ratio $ratio"
                else -> null
            },
            minutesLeft?.takeIf { it > 0 }?.let { "${formatDays(it)} left" },
            "Stays until you remove it".takeIf { this.ratioGoal == null && seedMinutesGoal == null && !isBorrowed },
        ).joinToString(" · ").ifEmpty { null }
    }

/** Why it's still in the client although it isn't supposed to be seeded. */
val AcquisitionInfo.keptText: String?
    get() = when (keptReason) {
        AcquisitionKeptReason.PRIVATE_TRACKER -> {
            when (isPrivate) {
                true -> "Seeds because it's from a private tracker"
                false -> "Seeds because its site requires seeding"
                null -> "Seeds because its tracker may be private"
            }
        }

        AcquisitionKeptReason.PARTLY_IMPORTED -> {
            "Only a part of it is in your library, so it stays until you remove it"
        }

        AcquisitionKeptReason.LIBRARY_FILE_MISSING -> {
            "Its file in your library is missing or has changed, so it stays until you remove it"
        }

        AcquisitionKeptReason.REMOVAL_TURNED_OFF -> {
            "Stays until you remove it"
        }

        AcquisitionKeptReason.USED_BY_LIBRARY -> {
            "Your library may use its files, so it stays until you remove it"
        }

        AcquisitionKeptReason.FILES_WERE_THERE -> {
            "Some of its files may have been there before, so it stays until you remove it"
        }

        AcquisitionKeptReason.ADDED_BY_PERSON -> {
            "You downloaded it before you chose its title, so it stays until you remove it"
        }

        AcquisitionKeptReason.FINISHED_AFTER_ALL -> {
            "It finished after all, so it stays until you remove it"
        }

        null -> {
            "Will be removed from ${clientName ?: OTHER_CLIENT}".takeUnless { seeds }
        }
    }

private fun formatDays(minutes: Long): String =
    when {
        minutes > MINUTES_OF_DAY -> "${roundUp(minutes, MINUTES_OF_DAY)} days"
        minutes == MINUTES_OF_DAY.toLong() -> "1 day"
        minutes > 60 -> "${roundUp(minutes, 60)} hours"
        minutes == 60L -> "1 hour"
        minutes == 1L -> "1 minute"
        else -> "$minutes minutes"
    }

private fun roundUp(
    minutes: Long,
    unit: Int,
): Long = (minutes + unit - 1) / unit

/** What it waits for, null when it goes on. */
val AcquisitionInfo.waitingText: String?
    get() = when (waiting) {
        AcquisitionWaitingReason.CLIENT_UNREACHABLE -> "Waiting for ${clientName ?: OTHER_CLIENT}"

        AcquisitionWaitingReason.CLIENT_PAUSED -> "All downloads are paused in ${clientName ?: OTHER_CLIENT}"

        AcquisitionWaitingReason.LIBRARY_DISCONNECTED -> "Waiting for ${libraryName ?: "the library"}, which is disconnected"

        AcquisitionWaitingReason.NOT_ENOUGH_SPACE -> if (state ==
            AcquisitionState.DOWNLOADING
        ) {
            "Waiting for free space in the download folder"
        } else {
            "Waiting for free disk space"
        }

        AcquisitionWaitingReason.FILE_IN_USE -> "Waiting while the current file is being played"

        AcquisitionWaitingReason.TOO_MANY_DOWNLOADS -> "Waiting for other downloads"

        null -> null
    }

/** What removing a download means for its movie or episodes, null when nothing follows from it. */
val AcquisitionInfo.removalText: String?
    get() = "AnyStream will only suggest releases for $targetText from now on."
        .takeIf { chosenBy == ChosenBy.SERVER && metadataId != null && completedAt == null && group == AcquisitionGroup.ACTIVE }

/** The same for a person who also stops the monitoring. */
val AcquisitionInfo.stopMonitoringText: String get() = "AnyStream will no longer look for $targetText."

/** Like "this movie" or "these 8 episodes". */
val AcquisitionInfo.targetText: String
    get() = when (val count = neededEpisodes.size) {
        0 -> "this movie"
        1 -> "this episode"
        else -> "these $count episodes"
    }

/** Those that the download is for. A pack can have others too. */
val AcquisitionInfo.neededEpisodes: List<AcquisitionEpisode> get() = episodes.filter { it.state != null }.ifEmpty { episodes }

/** How many episodes importing it anyway can bring back. The server doesn't say which of them were deleted. */
private val AcquisitionInfo.deletedEpisodeCount: Int
    get() = if (reason != AcquisitionReason.FILE_DELETED) {
        0
    } else {
        episodes.count { it.state == AcquisitionItemState.WANTED }.takeIf { it > 0 } ?: neededEpisodes.size
    }

/** Why it needs attention or failed. */
val AcquisitionInfo.problemText: String?
    get() = "Files in your library were deleted during the download".takeIf { deletedEpisodeCount > 1 }
        ?: reason?.text(clientName, libraryName, isMovie = metadataId?.let { episodes.isEmpty() }, protocol = protocol)
        ?: "Something went wrong".takeIf { group == AcquisitionGroup.PROBLEM }

/** What to do about it, null when the button for [AcquisitionInfo.action] says it all. */
fun AcquisitionInfo.adviceFor(reader: AdviceReader): String? =
    when (reason) {
        AcquisitionReason.FOLDER_NOT_FOUND -> {
            when (reader) {
                AdviceReader.USER -> "Ask a server administrator to check the download folders."
                else -> "Check the folder and the path mapping in the download settings."
            }
        }

        AcquisitionReason.NOT_WRITABLE -> {
            if (reader == AdviceReader.USER) "Ask a server administrator to change its permissions." else "Change its permissions."
        }

        AcquisitionReason.COPY_DIFFERS -> {
            when (reader) {
                AdviceReader.USER -> "Nothing was replaced or removed. Ask a server administrator to check the disks and the memory."
                else -> "Nothing was replaced or removed. Check the disks and the memory of the server, then try again."
            }
        }

        AcquisitionReason.NOT_CHECKED -> {
            when (reader) {
                AdviceReader.USER -> "Ask a server administrator to check whether the server can read the file."
                else -> "Check whether the server can read the file and start ffprobe, then try again."
            }
        }

        AcquisitionReason.CLIENT_DISK_FULL -> {
            "Make some space there, then try again."
        }

        AcquisitionReason.CLIENT_NO_ACCESS -> {
            when (reader) {
                AdviceReader.USER -> "Ask a server administrator to change the permissions of the folder."
                else -> "Change the permissions of the folder, then try again."
            }
        }

        AcquisitionReason.CLIENT_DELETED -> {
            "It may still be there. The server can't add it to your library anymore."
        }

        AcquisitionReason.SAVED_IN_LIBRARY -> {
            "Move the download to another folder in ${clientName ?: OTHER_CLIENT}, then try again."
        }

        AcquisitionReason.IMPORT_NOT_SET_UP -> {
            if (reader == AdviceReader.USER) "Ask a server administrator to set them up." else null
        }

        AcquisitionReason.WRONG_QUALITY,
        AcquisitionReason.WRONG_LANGUAGE,
        AcquisitionReason.NO_SOUND,
        AcquisitionReason.SAMPLE,
        -> {
            "You can still add it to your library as it is.".takeIf { action == AcquisitionAction.TRY_AGAIN }
        }

        AcquisitionReason.FILE_DELETED -> {
            when (val count = deletedEpisodeCount) {
                0 -> "Remove the download if you don't want the title back."
                1 -> "Remove the download if you don't want the episode back."
                else -> "Importing it brings back up to $count episodes. Remove the download if you don't want them."
            }
        }

        AcquisitionReason.FILE_EXISTS -> {
            "Replacing moves what is there to the recycle bin."
        }

        else -> {
            null
        }
    }

/** Trying again means something else once a person knows what is wrong with the video. */
val AcquisitionInfo.actionLabel: String?
    get() = when {
        action == AcquisitionAction.TRY_AGAIN && (isAcceptable || reason == AcquisitionReason.FILE_DELETED) -> "Import anyway"
        else -> action?.label
    }

/** Whether the video can be imported although it isn't what was expected. */
val AcquisitionInfo.isAcceptable: Boolean
    get() = when (reason) {
        AcquisitionReason.WRONG_QUALITY,
        AcquisitionReason.WRONG_LANGUAGE,
        AcquisitionReason.NO_SOUND,
        AcquisitionReason.SAMPLE,
        -> true

        else -> false
    }

val AcquisitionAction.label: String
    get() = when (this) {
        AcquisitionAction.ASSIGN_FILES -> "Assign files"
        AcquisitionAction.TRY_AGAIN -> "Try again"
        AcquisitionAction.SET_UP_IMPORT -> "Set up file names"
        AcquisitionAction.REPLACE_FILE -> "Replace file"
        AcquisitionAction.REMOVE -> "Remove"
    }

/** @param isMovie whether no episodes are involved, or null when it isn't known. */
fun AcquisitionReason.text(
    clientName: String? = null,
    libraryName: String? = null,
    isMovie: Boolean? = null,
    protocol: DownloadProtocol? = null,
): String {
    val client = clientName ?: "The download client"
    return when (this) {
        AcquisitionReason.FILES_UNCLEAR -> {
            when (isMovie) {
                true -> "It isn't clear which file is the movie"
                false -> "It isn't clear which files are which episodes"
                null -> "It isn't clear what the files are"
            }
        }

        AcquisitionReason.REMOVED_IN_CLIENT -> {
            "Removed in ${clientName ?: OTHER_CLIENT}"
        }

        AcquisitionReason.CLIENT_DELETED -> {
            "The download client was deleted in the settings"
        }

        AcquisitionReason.CLIENT_DISK_FULL -> {
            "The disk of ${clientName ?: OTHER_CLIENT} is full"
        }

        AcquisitionReason.CLIENT_NO_ACCESS -> {
            "$client isn't allowed to write to its download folder"
        }

        AcquisitionReason.CLIENT_REFUSED -> {
            "$client didn't accept the download"
        }

        AcquisitionReason.CLIENT_ERROR -> {
            "$client reported an error"
        }

        AcquisitionReason.FOLDER_NOT_FOUND -> {
            "This server can't find the downloaded files"
        }

        AcquisitionReason.NOT_WRITABLE -> {
            "This server isn't allowed to write to the library folder"
        }

        AcquisitionReason.COPY_DIFFERS -> {
            "The copy for your library isn't the same as the downloaded file, also at the second try"
        }

        AcquisitionReason.FILE_EXISTS -> {
            "There's already a file with this name"
        }

        AcquisitionReason.SAVED_IN_LIBRARY -> {
            "${clientName ?: "The download client"} saved the file directly in the library"
        }

        AcquisitionReason.IMPORT_NOT_SET_UP -> {
            "File names aren't set up for ${libraryName ?: "this library"} yet"
        }

        AcquisitionReason.NO_METADATA -> {
            "The file list of the magnet link couldn't be loaded"
        }

        AcquisitionReason.STALLED -> {
            if (protocol == DownloadProtocol.USENET) "The download made no progress" else "No sources were found"
        }

        AcquisitionReason.INCOMPLETE -> {
            "Parts of the download are missing"
        }

        AcquisitionReason.NEEDS_PASSWORD -> {
            "The download is protected with a password"
        }

        AcquisitionReason.UNPACKING_FAILED -> {
            "The download couldn't be extracted. It's damaged, or it needs a password"
        }

        AcquisitionReason.DANGEROUS_FILE -> {
            "The download contains a program or script"
        }

        AcquisitionReason.ARCHIVE -> {
            "The download contains an archive instead of a video"
        }

        AcquisitionReason.DISC_IMAGE -> {
            "The download is a disc or disc image, which can't be imported"
        }

        AcquisitionReason.NO_VIDEO -> {
            "The download contains no video"
        }

        AcquisitionReason.SAMPLE -> {
            "The video is only a sample"
        }

        AcquisitionReason.BROKEN_FILE -> {
            "The video can't be read"
        }

        AcquisitionReason.NO_SOUND -> {
            "The video has no sound"
        }

        AcquisitionReason.NOT_CHECKED -> {
            "This server couldn't check the video"
        }

        AcquisitionReason.DUPLICATE -> {
            "Another file of the download has the same"
        }

        AcquisitionReason.EXTRA -> {
            "Bonus material"
        }

        AcquisitionReason.NOT_SUPPORTED -> {
            "Your library doesn't support this kind of file"
        }

        AcquisitionReason.WRONG_CONTENT -> {
            "The video doesn't match the title"
        }

        AcquisitionReason.WRONG_QUALITY -> {
            "The video has another quality than its name says"
        }

        AcquisitionReason.WRONG_LANGUAGE -> {
            "The video has another language"
        }

        AcquisitionReason.BY_USER -> {
            "Removed by a user"
        }

        AcquisitionReason.BLOCKED_BEFORE -> {
            "It was already blocked in another program"
        }

        AcquisitionReason.MANAGED_ELSEWHERE -> {
            "Another program manages the title"
        }

        AcquisitionReason.FILE_DELETED -> {
            "The file in your library was deleted during the download"
        }

        AcquisitionReason.BACKUP_RESTORED -> {
            "A backup of the server was restored before the download started"
        }

        AcquisitionReason.NOT_NEEDED -> {
            "This episode isn't needed"
        }
    }
}

/** Like "Season 1 · Episodes 1–8", or "S1 E2 · Name" for a single one. Without those that the download doesn't have. Null for movies. */
fun List<AcquisitionEpisode>.label(): String? {
    val included = filter { it.state != AcquisitionItemState.NOT_INCLUDED }
    if (included.isNotEmpty() && included.size < size) return included.label()
    singleOrNull()?.let { return it.label }
    if (isEmpty()) return null
    val seasons = map { it.season }
    val season = seasonsLabel(seasons) ?: return null
    if (seasons.distinct().size > 1) return "$season · $size episodes"
    val ranges = map { it.number }.distinct().sorted().toRanges()
    if (ranges.size > SHOWN_EPISODE_RANGES) return "$season · $size episodes"
    return "$season · Episodes " + ranges.joinToString { if (it.first == it.last) "${it.first}" else "${it.first}–${it.last}" }
}

val AcquisitionEpisode.label: String
    get() = listOfNotNull(numberLabel(season, number), title?.takeIf { it.isNotBlank() }).joinToString(" · ")

internal fun numberLabel(
    season: Int,
    number: Int,
): String = "S$season E$number"

private fun List<Int>.toRanges(): List<IntRange> =
    fold(emptyList()) { ranges, number ->
        val last = ranges.lastOrNull()
        if (last?.last == number - 1) ranges.dropLast(1) + listOf(last.first..number) else ranges + listOf(number..number)
    }

/** What happened. */
val AcquisitionEvent.label: String
    get() = when (kind) {
        AcquisitionEventKind.STARTED -> "Download started"
        AcquisitionEventKind.IMPORTED -> "Added to your library"
        AcquisitionEventKind.REPLACED -> "File replaced"
        AcquisitionEventKind.KEPT -> "Old file kept"
        AcquisitionEventKind.FAILED -> "Download failed"
        AcquisitionEventKind.REMOVED -> "Download removed"
        AcquisitionEventKind.RESTORED -> "File restored"
        AcquisitionEventKind.FILE_DELETED -> "File deleted"
        null -> "Changed"
    }

/** How a download came about. Null when that isn't worth a word, as a person chose it. */
private val AcquisitionStart.text: String?
    get() = when (this) {
        AcquisitionStart.FEED -> "Found among the newest releases"

        AcquisitionStart.PLANNED_SEARCH -> "Found by a search"

        AcquisitionStart.NEXT_RELEASE -> "Instead of another release"

        AcquisitionStart.REQUEST -> "Requested"

        AcquisitionStart.USER,
        AcquisitionStart.SEARCH_RESULT,
        AcquisitionStart.UNLINKED,
        AcquisitionStart.ASSIGNED,
        AcquisitionStart.TAKEN_OVER,
        -> null
    }

private val KINDS_OF_OLD_FILES = setOf(AcquisitionEventKind.REPLACED, AcquisitionEventKind.KEPT, AcquisitionEventKind.RESTORED)

/** Whether it's about the old file and not about the release. */
private val AcquisitionEvent.isAboutOldFile: Boolean get() = kind in KINDS_OF_OLD_FILES

/** The replaced, kept or restored file, or the release for everything else. */
val AcquisitionEvent.fileOrRelease: String? get() = if (isAboutOldFile) reasonDetail else releaseTitle

/** The rest of it in one line, without the title and [fileOrRelease]. */
fun AcquisitionEvent.details(): List<String> {
    val season = season
    val episode = episode
    val count = itemCount ?: 0
    return listOfNotNull(
        when {
            season != null && episode != null -> numberLabel(season, episode)
            season != null -> seasonsLabel(listOf(season))
            else -> null
        },
        if (episode == null && count > 1) "$count episodes" else null,
        quality,
        providerName,
        startedBy?.text,
        userName?.let { "by $it" },
        // The name says it already.
        reason?.takeIf { it != AcquisitionReason.BY_USER || userName == null }?.text(),
        reasonDetail?.substringAfterLast('/')?.takeUnless { isAboutOldFile || it == releaseTitle },
    )
}

/**
 * Those of the last day that nobody has reacted to by removing them or downloading the same again. Without those that the
 * queue still has, they would go unnoticed otherwise.
 *
 * @receiver the history, the newest first.
 */
fun List<AcquisitionEvent>.openFailures(
    now: Instant,
    queued: Set<AcquisitionId> = emptySet(),
): List<AcquisitionEvent> {
    val started = mutableListOf<AcquisitionEvent>()
    val removed = queued.toMutableSet()
    return takeWhile { now - it.happenedAt < 1.days }.filter { event ->
        if (event.kind == AcquisitionEventKind.STARTED) started += event
        if (event.kind == AcquisitionEventKind.REMOVED) event.acquisitionId?.let(removed::add)
        event.kind == AcquisitionEventKind.FAILED && event.acquisitionId !in removed && started.none { it.isInsteadOf(event) }
    }
}

/** One with several episodes doesn't say which ones, so it's taken for all of the show. */
private fun AcquisitionEvent.isInsteadOf(failure: AcquisitionEvent): Boolean =
    metadataId != null && metadataId == failure.metadataId &&
        (episode == null || (season == failure.season && episode == failure.episode))

/**
 * What a file is and what becomes of it.
 *
 * @param isDecided whether the server has already looked at the files for a title.
 */
fun AcquisitionFile.details(
    episodes: List<AcquisitionEpisode>,
    isDecided: Boolean = true,
    formatBytes: (Long) -> String,
): List<String> {
    val target = target
    val known = episodes.filter { it.metadataId in metadataIds }.label()
    return listOfNotNull(
        known,
        formatBytes(sizeBytes),
        when {
            problem != null || !isDecided -> null
            step == ImportStep.DONE -> if (target == null) "In your library" else "In your library as $target"
            step == ImportStep.SKIPPED -> "Left out"
            kind == AcquisitionFileKind.VIDEO && metadataIds.isEmpty() -> "Not assigned"
            else -> null
        },
    )
}

/** Why a file isn't in the library. Null when only a person can tell what it is, which is said once for all files. */
val AcquisitionFile.problemText: String?
    get() = problem?.takeIf { it != AcquisitionReason.FILES_UNCLEAR }?.let { reason ->
        listOfNotNull(reason.text(), problemDetail).joinToString(" · ")
    }

/**
 * For the page of a title, null when there is nothing to wait for.
 *
 * @param canPlay whether the title has a file already.
 */
fun TitleAcquisition.text(canPlay: Boolean = false): String? {
    // Only those who manage downloads can choose one.
    otherRelease?.let { return it.label.takeIf { _ -> it == OtherReleaseState.SEARCHING || acquisitionId != null } }
    // It only stays for its site.
    if (isSuperseded) return "No sources".takeIf { acquisitionId != null }
    return when (state) {
        AcquisitionState.SENDING, AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING, null -> {
            listOfNotNull(
                "Downloading",
                progress?.let { (it * 100).roundToInt() }?.takeIf { it in 1..99 }?.let { "$it%" },
                secondsLeft?.let(::formatTimeLeft),
            ).joinToString(" · ")
        }

        AcquisitionState.IMPORTING -> {
            "Adding to your library"
        }

        AcquisitionState.NEEDS_ATTENTION -> {
            when {
                acquisitionId != null -> listOfNotNull("The download needs attention", reason?.text()).joinToString(" · ")

                // Others can't do anything about it.
                isComplete && !canPlay -> "Downloaded, but not in your library yet"

                else -> null
            }
        }

        AcquisitionState.SEEDING,
        AcquisitionState.FINISHED,
        AcquisitionState.FAILED,
        AcquisitionState.CANCELLED,
        -> {
            null
        }
    }
}

/** Whether something comes for the title without a person. */
val TitleAcquisition.goesOn: Boolean
    get() = otherRelease == OtherReleaseState.SEARCHING || (otherRelease == null && !isSuperseded)

/** From 0 to 1, null when nothing is loading. */
val TitleAcquisition.shownProgress: Float?
    get() = progress.takeIf { otherRelease == null && !isSuperseded && state != AcquisitionState.NEEDS_ATTENTION && state?.isFinal != true }

/** Null is a problem that only newer servers know. */
val AcquisitionProblem?.text: String
    get() = when (this) {
        AcquisitionProblem.CLIENT -> "The download client isn't working."
        AcquisitionProblem.DOWNLOAD_NOT_FOUND -> "This download no longer exists."
        AcquisitionProblem.TITLE_NOT_FOUND -> "This title no longer exists, or you don't have access to it."
        AcquisitionProblem.TITLE_NOT_SUPPORTED -> "Only movies and shows can be downloaded."
        AcquisitionProblem.LIBRARY_NOT_ALLOWED -> "This title can't go into that library."
        AcquisitionProblem.LIBRARY_REQUIRED -> "Choose a library."
        AcquisitionProblem.ALREADY_DOWNLOADING -> "This is already being downloaded."
        AcquisitionProblem.NOT_POSSIBLE_NOW -> "The download has changed in the meantime."
        AcquisitionProblem.EPISODES_NOT_FOUND -> "These episodes no longer exist."
        AcquisitionProblem.FILE_GONE -> "The recycle bin no longer has this file."
        AcquisitionProblem.FILE_EXISTS -> "There's already a file with this name."
        AcquisitionProblem.LIBRARY_DISCONNECTED -> "The library is disconnected."
        AcquisitionProblem.NOT_WRITABLE -> "This server isn't allowed to write to the library folder."
        AcquisitionProblem.IMPORT_RUNNING -> "Files of this title are being imported. Try again later."
        AcquisitionProblem.FILE_IN_USE -> "The file is being played. Try again later."
        AcquisitionProblem.FILES_SHARED -> "Another torrent uses the same files. You can still remove this download and keep the files."
        AcquisitionProblem.FILES_MAYBE_SHARED -> FILES_MAYBE_SHARED
        AcquisitionProblem.PROVIDER_UNREACHABLE -> "The metadata provider isn't responding. Try again later."
        AcquisitionProblem.SEARCH_NOT_FOUND -> "The results of this search are no longer available. Search again."
        AcquisitionProblem.RELEASE_REFUSED -> "This release can't be downloaded."
        AcquisitionProblem.FILES_CHANGED -> "The files in your library have changed. Check them again."
        AcquisitionProblem.RELEASE_NOT_LOADED -> "The site didn't provide this release. Try another one."
        null -> "Something went wrong on the server."
    }

/** Why something with a download for a title didn't work, for the line below what it was. */
fun Throwable.acquisitionExplanation(client: String = OTHER_CLIENT): String =
    when {
        this !is AcquisitionsException -> CHECK_CONNECTION
        problem == AcquisitionProblem.CLIENT -> "${clientProblem.title(client)}."
        problem == AcquisitionProblem.RELEASE_REFUSED && refusal != null -> "This release can't be downloaded. ${refusal?.text}."
        else -> problem.text
    }
