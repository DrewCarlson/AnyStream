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
package anystream.presentation.requests

import anystream.client.api.RequestsException
import anystream.client.util.seasonsLabel
import anystream.models.AcquisitionState
import anystream.models.MediaKind
import anystream.models.RequestFilter
import anystream.models.RequestIssue
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.UserPublic
import anystream.models.api.AcquisitionProblem
import anystream.models.api.MediaRequest
import anystream.models.api.RequestToReview
import anystream.models.api.TitleAcquisition
import anystream.models.api.WantedStatus
import anystream.presentation.account.count
import anystream.presentation.server.mostText
import anystream.presentation.server.text
import anystream.presentation.server.toMonthDay
import anystream.presentation.settings.things.currentZone
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

internal const val NEEDS_ADMINISTRATOR = "An administrator needs to look into it."
internal const val NOT_RELEASED = "Not released yet"
internal const val ALREADY_IN_LIBRARY = "Already in your library"
internal const val ALREADY_DECIDED = "Somebody else has already decided about this request."
internal const val TITLE_NOT_AVAILABLE = "This title isn't available"

/** How far a request is, for its user. */
data class RequestStatus(
    val text: String,
    /** Why it was denied, in the words of whoever did it. */
    val detail: String? = null,
    /** From 0 to 1, null when nothing is loading. */
    val progress: Float? = null,
)

/** Like "Season 5", null for movies. */
val MediaRequest.scopeLabel: String?
    get() = if (mediaKind == MediaKind.MOVIE) null else season?.let { seasonsLabel(listOf(it)) } ?: "All episodes"

/** Whether its user waits for something that can still come. */
internal val MediaRequest.isRunning: Boolean
    get() = isActive && progress !in OVER

private val OVER = setOf(RequestProgress.DENIED, RequestProgress.ENDED, RequestProgress.READY)

/** Whether something is on its way, so that its progress changes all the time. */
internal val MediaRequest.isLoading: Boolean
    get() = progress in LOADING

private val LOADING = setOf(RequestProgress.STARTING, RequestProgress.DOWNLOADING, RequestProgress.IMPORTING)

/** These say it themselves, or it doesn't matter anymore. */
private val WITHOUT_COUNT = setOf(RequestProgress.INCOMPLETE, RequestProgress.READY, RequestProgress.DENIED, RequestProgress.ENDED)

/**
 * @param hasFailed whether its last download has. Lists don't know.
 * @return null for something that only newer servers know.
 */
fun MediaRequest.status(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
    hasFailed: Boolean = false,
): RequestStatus? {
    val progress = progress ?: return null
    val text = when (progress) {
        RequestProgress.WAITING_FOR_APPROVAL -> "Waiting for approval"
        RequestProgress.SEARCHING -> "Looking for a download"
        RequestProgress.NOT_FOUND_YET -> "Not found yet. The server keeps looking."
        RequestProgress.NOT_RELEASED -> releaseText(now, zone)
        RequestProgress.PAUSED -> "Downloads are paused"
        RequestProgress.STARTING -> "Starting the download"
        RequestProgress.DOWNLOADING -> TitleAcquisition(AcquisitionState.DOWNLOADING, fraction, secondsLeft).text().orEmpty()
        RequestProgress.IMPORTING -> "Adding to your library"
        RequestProgress.INCOMPLETE -> "$hereCount of ${episodes(dueCount)} are here"
        RequestProgress.PROBLEM -> if (hasFailed) "Download failed. $NEEDS_ADMINISTRATOR" else NEEDS_ADMINISTRATOR
        RequestProgress.READY -> readyText
        RequestProgress.DENIED -> "Denied"
        RequestProgress.ENDED -> "No longer available"
    }
    val isPartlyHere = mediaKind == MediaKind.TV && hereCount in 1..<dueCount && progress !in WITHOUT_COUNT
    return RequestStatus(
        text = if (isPartlyHere) "$hereCount of ${episodes(dueCount)} · $text" else text,
        detail = answer?.takeIf { progress == RequestProgress.DENIED && it.isNotBlank() },
        progress = fraction?.takeIf { progress == RequestProgress.DOWNLOADING }?.coerceIn(0f, 1f),
    )
}

/** Where there is only room for the state, null as in [status]. */
val MediaRequest.shortStatus: String?
    get() = when (progress) {
        RequestProgress.DOWNLOADING -> "Downloading"
        RequestProgress.NOT_FOUND_YET -> "Not found yet"
        RequestProgress.NOT_RELEASED -> NOT_RELEASED
        RequestProgress.INCOMPLETE -> "$hereCount of ${episodes(dueCount)}"
        RequestProgress.PROBLEM -> "Needs an administrator"
        RequestProgress.READY -> "Ready to watch"
        else -> status()?.text?.substringAfter(" · ")
    }

internal fun MediaRequest.releaseText(
    now: Instant,
    zone: TimeZone,
): String {
    val availableAt = availableAt
    if (!isPromised || availableAt == null) return NOT_RELEASED
    val isMovie = mediaKind == MediaKind.MOVIE
    // Episodes have the start of the day in UTC, so in the west it would be the day before.
    val day = availableAt.toLocalDateTime(if (isMovie) zone else TimeZone.UTC).date.toMonthDay(now.toLocalDateTime(zone).date)
    return "Will be downloaded when ${if (isMovie) "it's released" else "it airs"} · $day"
}

private val MediaRequest.readyText: String
    get() {
        if (mediaKind == MediaKind.MOVIE || hereCount == 0) return "Ready to watch"
        val here = episodes(hereCount)
        return if (upcomingCount == 0) "Ready to watch · $here" else "$here · ${notAired(upcomingCount, isMore = true)}"
    }

internal fun episodes(count: Int): String = count(count.toLong(), "episode")

/** What a new download brings back, null when nothing was deleted. */
internal fun deletedText(count: Int): String? =
    when (count) {
        0 -> null
        1 -> "1 deleted episode comes back"
        else -> "${count(count.toLong(), "deleted episode")} come back"
    }

internal fun requests(count: Int): String = count(count.toLong(), "request")

/** Like "3 haven't aired yet". */
internal fun notAired(
    count: Int,
    isMore: Boolean = false,
): String = "$count ${if (isMore) "more " else ""}${if (count == 1) "hasn't" else "haven't"} aired yet"

/** Like "Requested yesterday". */
fun MediaRequest.askedText(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): String = "Requested ${createdAt.toDayText(now, zone, before = "on ")}"

/** Like "yesterday" or "March 3". */
private fun Instant.toDayText(
    now: Instant,
    zone: TimeZone,
    before: String = "",
): String {
    val today = now.toLocalDateTime(zone).date
    return when (val day = toLocalDateTime(zone).date) {
        today -> "today"
        today.minus(1, DateTimeUnit.DAY) -> "yesterday"
        else -> before + day.toMonthDay(today)
    }
}

/** Like "Anna", "Anna and Ben" or "Anna and 2 more". */
internal fun List<UserPublic>.names(): String {
    val first = firstOrNull()?.displayName ?: "Somebody"
    return when (size) {
        0, 1 -> first
        2 -> "$first and ${get(1).displayName}"
        else -> "$first and ${size - 1} more"
    }
}

/** Like "Anna and 2 more · yesterday". */
fun RequestToReview.askedText(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): String = "${requesters.names()} · ${request.createdAt.toDayText(now, zone)}"

/** Like "Denied on March 3: Too long", null when it was never denied. */
fun RequestToReview.deniedText(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): String? {
    val day = deniedAt?.toDayText(now, zone, before = "on ") ?: return null
    return listOfNotNull("Denied $day", earlierAnswer?.takeIf(String::isNotBlank)).joinToString(": ")
}

/**
 * Why a request doesn't go on, for those who manage downloads.
 *
 * @param status what the server has found for it.
 */
fun RequestIssue.text(
    requesters: List<UserPublic>,
    status: WantedStatus?,
    kind: MediaKind,
): String =
    when (this) {
        RequestIssue.NOT_RELEASED -> "Not released yet. It's downloaded when it's available."
        RequestIssue.NOTHING_FOUND -> "No releases found yet. The server keeps looking."
        RequestIssue.NOTHING_SUITABLE -> nothingSuitable(status, kind)
        RequestIssue.NO_ANSWER -> "No site has answered. The server tries again soon."
        RequestIssue.SITES_LIMITED -> "The search limit is reached. The server searches as soon as it can."
        RequestIssue.NO_PLACE -> "Starts when another download is finished."
        RequestIssue.DOWNLOADS_PAUSED -> "Automatic downloads are paused."
        RequestIssue.DOWNLOADS_STOPPED -> "Automatic downloads have stopped after several failures."
        RequestIssue.CLOCK_WRONG -> "The clock of the server is wrong."
        RequestIssue.PROVIDER_UNREACHABLE -> AcquisitionProblem.PROVIDER_UNREACHABLE.text
        RequestIssue.LIBRARY_DISCONNECTED -> "The library is disconnected."
        RequestIssue.NO_LIBRARY -> "${requesters.names()} ${requesters.dont()} have access to a library for this title."
        RequestIssue.LIBRARY_NOT_SET_UP -> FILE_NAMES_FIRST
        RequestIssue.NO_CLIENT -> "Connect a download client first."
        RequestIssue.NO_SITES -> "Add a search site first, or turn one on."
        RequestIssue.NO_SPACE -> "There isn't enough free space."
        RequestIssue.SPACE_UNKNOWN -> "The free space isn't known. Check the download client and the library."
        RequestIssue.TITLE_NOT_FOUND -> AcquisitionProblem.TITLE_NOT_FOUND.text
        RequestIssue.NOT_ALLOWED -> notAllowed(requesters)
        RequestIssue.NO_ACCESS -> noAccess(requesters)
        RequestIssue.WAS_DELETED -> "Was deleted earlier"
        RequestIssue.MANAGED_ELSEWHERE -> "This title is managed by another program. You can choose a release yourself."
        RequestIssue.NEEDS_CHOICE -> "The server isn't sure about this one. Choose a release."
        RequestIssue.DOWNLOAD_FAILED -> "The download failed."
        RequestIssue.DOWNLOAD_CANCELLED -> "The download was cancelled."
        RequestIssue.INCOMPLETE -> if (kind == MediaKind.MOVIE) "The server isn't looking for it." else "Some episodes are missing."
        RequestIssue.NEEDS_ATTENTION -> "The download needs attention."
    }

private fun List<UserPublic>.dont() = if (size > 1) "don't" else "doesn't"

private fun notAllowed(requesters: List<UserPublic>): String =
    if (requesters.size == 1) {
        "This title is above ${requesters.names()}'s age limit."
    } else {
        "This title is above the age limit of ${requesters.names()}."
    }

private fun noAccess(requesters: List<UserPublic>): String = "${requesters.names()} ${requesters.dont()} have access to the server anymore."

private fun nothingSuitable(
    status: WantedStatus?,
    kind: MediaKind,
): String {
    val seen = status?.seenCount ?: 0
    val found = if (seen > 0) "${count(seen.toLong(), "release")} found, none suitable." else "None of the releases is suitable."
    val most = status
        ?.topReason
        ?.mostText(kind)
        ?.takeIf { seen > 1 }
        ?.replaceFirstChar(Char::uppercase)
    return listOfNotNull(found, most?.let { "$it." }).joinToString(" ")
}

val RequestFilter.label: String
    get() = when (this) {
        RequestFilter.OPEN -> "To approve"
        RequestFilter.ACTIVE -> "In progress"
        RequestFilter.DONE -> "Done"
    }

/** Why somebody couldn't request a title. */
internal fun Throwable.requestExplanation(): String =
    when ((this as? RequestsException)?.problem) {
        RequestProblem.TOO_MANY -> "You've requested a lot today. Try again tomorrow."
        RequestProblem.ALREADY_HERE -> "This is already in your library."
        RequestProblem.NOT_REQUESTABLE -> "This can't be requested. Ask a server administrator."
        RequestProblem.TITLE_NOT_FOUND -> "$TITLE_NOT_AVAILABLE."
        else -> "Couldn't send your request."
    }

/** Why somebody couldn't take a request back. */
internal fun Throwable.withdrawExplanation(): String =
    when ((this as? RequestsException)?.problem) {
        RequestProblem.DOWNLOAD_STARTED -> "The download has already started."
        RequestProblem.ALREADY_DECIDED -> "Somebody has already decided about this request."
        else -> "Couldn't withdraw your request."
    }

/** Why nothing was changed, for those who manage downloads. */
internal fun Throwable.reviewExplanation(failure: String): String =
    when {
        needsFileNames -> FILE_NAMES_FIRST
        this is RequestsException -> problem.reviewText(emptyList(), failure)
        else -> failure
    }

private const val FILE_NAMES_FIRST = "Set up file names for this library first."

internal val Throwable.needsFileNames: Boolean get() = (this as? RequestsException)?.serverIssue == RequestIssue.LIBRARY_NOT_SET_UP

/**
 * @param failure for what only newer servers know.
 * @param requesters empty when it isn't known who it's about.
 */
internal fun RequestProblem?.reviewText(
    requesters: List<UserPublic>,
    failure: String,
): String =
    when (this) {
        RequestProblem.ALREADY_DECIDED -> {
            ALREADY_DECIDED
        }

        RequestProblem.DOWNLOAD_STARTED -> {
            "The download has already started. Remove it in Downloads if you don't want it."
        }

        RequestProblem.REQUEST_NOT_FOUND -> {
            "This request no longer exists."
        }

        RequestProblem.TITLE_NOT_FOUND -> {
            AcquisitionProblem.TITLE_NOT_FOUND.text
        }

        RequestProblem.PROVIDER_UNREACHABLE -> {
            AcquisitionProblem.PROVIDER_UNREACHABLE.text
        }

        RequestProblem.NO_LIBRARY -> {
            "${requesters.names()} can't use this library.".takeIf { requesters.isNotEmpty() }
                ?: "The user who asked can't use this library."
        }

        RequestProblem.NOT_ALLOWED -> {
            if (requesters.isEmpty()) "This title is above the age limit of the user who asked." else notAllowed(requesters)
        }

        RequestProblem.NO_ACCESS -> {
            if (requesters.isEmpty()) "The user who asked doesn't have access to the server anymore." else noAccess(requesters)
        }

        RequestProblem.ALREADY_HERE -> {
            "Nothing of it is missing."
        }

        RequestProblem.NOT_REQUESTABLE, RequestProblem.TOO_MANY, null -> {
            failure
        }
    }
