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
package anystream.service.requests

import anystream.acquisition.tracking.isOnlyKept
import anystream.db.activeGrant
import anystream.db.isUnseen
import anystream.db.leavesDeleted
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RefusalReason
import anystream.models.RequestIssue
import anystream.models.RequestProgress
import anystream.models.RequestState
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.LoadingEpisodes
import anystream.models.api.MediaRequest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** The library shows the file of a finished import a moment later. */
private val IMPORT_TIME = 2.minutes

/** The most advanced one first. */
private val RUNNING_STATES = listOf(
    AcquisitionState.IMPORTING,
    AcquisitionState.DOWNLOADING,
    AcquisitionState.CHECKING,
    AcquisitionState.SENDING,
)

/** What has its data, or gets it. */
private val STARTED_STATES = setOf(
    AcquisitionState.DOWNLOADING,
    AcquisitionState.IMPORTING,
    AcquisitionState.SEEDING,
    AcquisitionState.FINISHED,
)

/** Those that somebody still waits for. */
internal val WAITING_STATES = setOf(RequestState.OPEN, RequestState.STARTING, RequestState.APPROVED)

/** A movie or episode that was asked for. */
internal class RequestedItem(
    val id: MetadataId,
    /** Null for movies, like the [number]. */
    val season: Int?,
    val number: Int?,
    val runtime: Duration?,
    /** Null when nobody knows. */
    val availableAt: Instant?,
    /** Since when the user can play it, null when they can't. */
    val hereSince: Instant?,
    /** Of the version of the request, null as long as there is none. */
    val row: WantedItemRow?,
) {
    val isHere: Boolean get() = hereSince != null

    /** Whether its version has a file, which a download could replace. */
    val hasFile: Boolean get() = row != null && row.fileState != WantedFileState.NONE && row.fileState != WantedFileState.GONE
}

/** A download with something that was asked for. */
internal class RequestDownload(
    val row: AcquisitionRow,
    val itemIds: Set<MetadataId>,
    /** Whether another release is looked for in its place. */
    val isNextSought: Boolean = false,
    /** From 0 to 1, null when it isn't known. */
    val fraction: Float? = null,
    val secondsLeft: Long? = null,
) {
    /** Without one that has no sources and is only kept for its site. */
    val isRunning: Boolean get() = row.state in RUNNING_STATES && !row.isOnlyKept

    /** Whether something still comes of it, maybe only after a person has looked at it. */
    val isLoading: Boolean get() = isRunning || row.state == AcquisitionState.NEEDS_ATTENTION || isNextSought

    /** @param since when somebody said yes. An older one only counts while it still loads. */
    fun hasStarted(since: Instant?): Boolean {
        if ((row.state !in STARTED_STATES && row.completedAt == null) || row.isOnlyKept) return false
        val isNew = since != null && row.createdAt >= since
        return isNew || row.state == AcquisitionState.DOWNLOADING || row.state == AcquisitionState.IMPORTING
    }
}

/** @property rows what was asked for, in this version. */
internal class SecondVersion(
    val rows: List<WantedItemRow>,
) {
    /** Whether a request lets the server look for something of it. */
    val isSought: Boolean get() = rows.any { it.requestGrantedAt != null && it.fileState == WantedFileState.NONE }
}

/** Everything that decides how far a request is, for its user. Nothing is looked up anymore from here on. */
internal class RequestSituation(
    val request: MediaRequestRow,
    /** Of the user who has asked for it. */
    val access: ContentAccess,
    /** Also when the user can't see it. */
    val title: Metadata?,
    val canSeeTitle: Boolean,
    val version: WantedVersionRow?,
    /** What was added together with the [version], like a copy in 4K. Null when there is none. */
    val second: SecondVersion?,
    /** Everything that was asked for, empty as long as the server doesn't have the title. */
    val items: List<RequestedItem>,
    /** Of both versions, the newest first. */
    val downloads: List<RequestDownload>,
    /** Whether all downloads of the server are paused. */
    val arePaused: Boolean,
    val now: Instant,
) {
    /** Something that is here early was released. */
    val due: List<RequestedItem> = items.filter { item -> item.isHere || item.availableAt?.let { it <= now } == true }
    val here: List<RequestedItem> = due.filter { it.isHere }
    val missing: List<RequestedItem> = due.filterNot { it.isHere }
    val upcoming: List<RequestedItem> = items - due.toSet()

    val isEverythingHere: Boolean get() = due.isNotEmpty() && missing.isEmpty()

    /** The second version of a movie came first, and the request still lets the server look for its own one. */
    val awaitsOwnFile: Boolean
        get() = second != null &&
            isGranted &&
            request.mediaKind == MediaKind.MOVIE &&
            items.any { it.row?.fileState == WantedFileState.NONE }

    /** A version of the movie was here, and since somebody has deleted it the server looks for none anymore. */
    val isDeletedAgain: Boolean
        get() = version != null &&
            isMovieDeleted &&
            request.readyAt != null &&
            here.isEmpty() &&
            !isComing &&
            second?.isSought != true &&
            items.isNotEmpty() &&
            items.all { item -> item.row != null && !item.hasFile && !item.row.isLookedFor(version) }

    private val openIds = (missing + upcoming).map { it.id }.toSet()

    /** Of what isn't here. A better file for something else isn't what the user waits for. */
    val loading: List<RequestDownload> = downloads.filter { it.isLoading && it.itemIds.any(openIds::contains) }

    val isLibraryAllowed: Boolean get() = version == null || access.allowsLibrary(version.libraryId)

    /** Whether a file came after the user has asked. */
    val hasNewFile: Boolean get() = here.any { it.hereSince!! > request.createdAt }

    val isVersionGone: Boolean get() = request.preparedAt != null && request.versionId == null

    val isGranted: Boolean get() = request.grantedAt != null

    private val grantedOrChosenAt: Instant? get() = listOfNotNull(request.grantedAt, request.chosenAt).minOrNull()

    /** Whether the library is about to show one of these. */
    fun wasJustImported(ids: Set<MetadataId> = openIds): Boolean =
        downloads.any { download ->
            val importedAt = download.row.importedAt
            // What was imported before somebody asked is gone again.
            importedAt != null &&
                importedAt >= request.createdAt &&
                now - importedAt < IMPORT_TIME &&
                download.itemIds.any(ids::contains)
        }

    /** Whether something of it can still come without a new decision. */
    val isComing: Boolean get() = loading.isNotEmpty() || wasJustImported()

    val isEverythingMissingLoading: Boolean
        get() = missing.isNotEmpty() && missing.all { item -> loading.any { item.id in it.itemIds } }

    /** Whether nobody has to be asked, as all of it is on its way already. */
    val isCovered: Boolean
        get() = isEverythingMissingLoading && loading.any { it.hasStarted(since = null) && !it.row.needsAttention }

    /** A better file for an episode that was here before isn't what somebody waits for. */
    val hasDownloadStarted: Boolean
        get() {
            val awaited = openIds + here.filter { it.hereSince!! > request.createdAt }.map { it.id }
            return downloads.any { download -> download.hasStarted(grantedOrChosenAt) && download.itemIds.any(awaited::contains) }
        }

    /** Why the user can't have it anymore, in the library that it's for. Null as long as there is none. */
    fun findAccessIssue(): RequestIssue? =
        when {
            version == null -> null
            access == RequestAccess.NOTHING -> RequestIssue.NO_ACCESS
            !access.allowsAge(title?.minAge ?: request.minAge) -> RequestIssue.NOT_ALLOWED
            !isLibraryAllowed -> RequestIssue.NO_LIBRARY
            else -> null
        }

    /** The server has the title, and the user may know that. */
    private val areItemsKnown: Boolean get() = canSeeTitle || version != null

    /** Whether something of it loads or waits for a person, so that it can't be taken back anymore. */
    val isDownloading: Boolean get() = version != null && downloads.any { it.row.state in RUNNING_STATES || it.row.needsAttention }

    /** The same rule as [anystream.db.MediaRequestDao.end]. */
    val canWithdraw: Boolean get() = request.state in WAITING_STATES && request.readyAt == null && !isDownloading

    /** Whether each of these was searched since the grant. */
    fun wereSearched(items: List<RequestedItem>): Boolean {
        val grantedAt = request.grantedAt ?: return false
        return items.isNotEmpty() && items.all { item ->
            val searchedAt = item.row?.lastSearchAt
            searchedAt != null && searchedAt >= grantedAt && item.row.lastResult != null && item.row.storedSearchId == null
        }
    }

    fun findProgress(): RequestProgress {
        val running = loading.filter { it.isRunning }
        val needsPerson = !isGranted || request.issue?.needsPerson == true || loading.any { it.row.needsAttention }
        val isStopped = request.state == RequestState.AVAILABLE && here.isEmpty() && !isComing
        return when {
            request.state == RequestState.DENIED -> RequestProgress.DENIED

            request.state.isFinal || isStopped -> RequestProgress.ENDED

            request.state == RequestState.OPEN -> RequestProgress.WAITING_FOR_APPROVAL

            running.any { it.row.state == AcquisitionState.IMPORTING } || wasJustImported() -> RequestProgress.IMPORTING

            running.any { it.row.state == AcquisitionState.DOWNLOADING } -> RequestProgress.DOWNLOADING

            running.isNotEmpty() -> RequestProgress.STARTING

            isEverythingHere -> RequestProgress.READY

            areItemsKnown && items.isNotEmpty() && due.isEmpty() -> RequestProgress.NOT_RELEASED

            loading.any { it.isNextSought } -> RequestProgress.SEARCHING

            // It was chosen by hand, and is about to be added.
            request.state == RequestState.STARTING && !isGranted -> RequestProgress.STARTING

            needsPerson -> if (here.isEmpty()) RequestProgress.PROBLEM else RequestProgress.INCOMPLETE

            arePaused -> RequestProgress.PAUSED

            wereSearched(missing) -> RequestProgress.NOT_FOUND_YET

            else -> RequestProgress.SEARCHING
        }
    }

    /** Nothing that the user may not know: neither why it doesn't go on, nor that a library that they can't use has it. */
    fun describe(): MediaRequest {
        val isShow = request.mediaKind == MediaKind.TV
        val isOver = request.state.isFinal
        val running = loading.filter { it.isRunning }
        return MediaRequest(
            id = request.id ?: 0,
            remoteId = request.remoteId,
            metadataId = title?.id?.takeIf { canSeeTitle },
            mediaKind = request.mediaKind,
            title = request.title,
            year = request.year,
            posterUrl = request.posterUrl,
            season = request.season,
            progress = findProgress(),
            fraction = if (isOver || request.state == RequestState.OPEN) null else findFraction(isShow, running),
            secondsLeft = running.singleOrNull()?.secondsLeft?.takeIf { !isOver && request.state != RequestState.OPEN },
            loading = if (isShow && areItemsKnown && !isOver) findLoadingEpisodes(running) else emptyList(),
            dueCount = if (isShow && areItemsKnown) due.size else 0,
            hereCount = if (isShow && areItemsKnown) here.size else 0,
            upcomingCount = if (isShow && areItemsKnown) upcoming.size else 0,
            availableAt = if (areItemsKnown) upcoming.mapNotNull { it.availableAt }.minOrNull() else null,
            isPromised = isGranted,
            canPlay = here.isNotEmpty(),
            answer = request.answer?.takeIf { request.state == RequestState.DENIED },
            createdAt = request.createdAt,
            news = request.news,
            newsAt = request.newsAt,
            isUnseen = request.isUnseen,
            isActive = !isOver && (request.state in WAITING_STATES || isGranted || isComing),
            canWithdraw = canWithdraw,
        )
    }

    private fun findLoadingEpisodes(running: List<RequestDownload>): List<LoadingEpisodes> {
        val ids = running.flatMap { it.itemIds }.toSet()
        return items
            .filter { !it.isHere && it.id in ids && it.season != null && it.number != null }
            .groupBy({ it.season!! }, { it.number!! })
            .map { (season, numbers) -> LoadingEpisodes(season, numbers) }
    }

    private fun findFraction(
        isShow: Boolean,
        running: List<RequestDownload>,
    ): Float? {
        val first = running.minByOrNull { RUNNING_STATES.indexOf(it.row.state) }
        if (!isShow) return first?.fraction
        if (due.isEmpty() || (first == null && here.isEmpty())) return null
        val loaded = missing.sumOf { item -> running.find { item.id in it.itemIds }?.fraction?.toDouble() ?: 0.0 }
        return ((here.size + loaded) / due.size).toFloat().coerceIn(0f, 1f)
    }
}

internal val AcquisitionRow.needsAttention: Boolean get() = state == AcquisitionState.NEEDS_ATTENTION

/** What happens to a request because of its files and downloads. */
internal sealed interface RequestStep {
    /** @param isNew whether something new is here, which its user is told. */
    data class Move(
        val to: RequestState,
        val isNew: Boolean,
        val keepsGrant: Boolean = true,
    ) : RequestStep

    /** Nobody has said yes yet, so its version can be chosen again. */
    data object ForgetVersion : RequestStep

    /** What a person has chosen didn't work. */
    data object Reopen : RequestStep

    /** The first part is here. */
    data object TellReady : RequestStep
}

/**
 * The first rule that applies, null when nothing changes.
 *
 * @param staysDeleted whether a movie that [isDeletedAgain] most likely doesn't come back by itself.
 */
internal fun RequestSituation.findStep(staysDeleted: Boolean = true): RequestStep? {
    val state = request.state
    // A movie that is here can always be played, also when its file is older.
    val isNew = hasNewFile || (here.isNotEmpty() && request.mediaKind == MediaKind.MOVIE)
    return when {
        state.isFinal -> {
            null
        }

        isVersionGone -> {
            when {
                state == RequestState.OPEN -> RequestStep.ForgetVersion
                state != RequestState.AVAILABLE && !hasNewFile -> RequestStep.Move(RequestState.ENDED, isNew = false, keepsGrant = false)
                state != RequestState.AVAILABLE -> RequestStep.Move(RequestState.AVAILABLE, isNew = true, keepsGrant = false)
                isGranted -> RequestStep.Move(RequestState.AVAILABLE, isNew = hasNewFile, keepsGrant = false)
                else -> null
            }
        }

        // Without a grant, nobody would look for later episodes.
        state in WAITING_STATES && isEverythingHere && !awaitsOwnFile && (state != RequestState.OPEN || upcoming.isEmpty()) -> {
            RequestStep.Move(RequestState.AVAILABLE, isNew)
        }

        (state == RequestState.STARTING || state == RequestState.APPROVED) && isDeletedAgain && staysDeleted -> {
            RequestStep.Move(RequestState.AVAILABLE, isNew = false, keepsGrant = false)
        }

        state == RequestState.STARTING && hasDownloadStarted -> {
            RequestStep.Move(RequestState.APPROVED, isNew)
        }

        // For the same reason.
        state == RequestState.OPEN && isCovered && upcoming.isEmpty() -> {
            RequestStep.Move(RequestState.APPROVED, isNew)
        }

        state == RequestState.STARTING && !isGranted && !isComing -> {
            RequestStep.Reopen
        }

        // An open one can still be denied, also when somebody has downloaded a part of it.
        state != RequestState.OPEN && request.readyAt == null && isNew -> {
            RequestStep.TellReady
        }

        else -> {
            null
        }
    }
}

/** What decides besides the request itself why it doesn't go on. */
internal class RequestConditions(
    /** One of those that stop everything. */
    val general: RequestIssue?,
    val hasClient: Boolean,
    val hasSites: Boolean,
    /** Whether searches wait, as the sites have had enough for now. */
    val areSitesLimited: Boolean,
    /** Whether as many as allowed are loading. */
    val isFull: Boolean,
)

/** The place that the files of a request go to. */
internal class RequestPlace(
    val isConnected: Boolean,
    val isSetUp: Boolean,
    /** Null when its disk doesn't say it. */
    val hasRoom: Boolean?,
)

/** Whether the server would look for something of the request by itself. The [RequestPlace] only matters then. */
internal val RequestSituation.isWaitingForServer: Boolean
    get() = isGranted && version != null && request.state != RequestState.OPEN && missing.isNotEmpty() && loading.isEmpty()

/** @param place null when it wasn't looked at. */
internal fun RequestSituation.findIssue(
    conditions: RequestConditions,
    place: RequestPlace?,
): RequestIssue? =
    when {
        request.state.isFinal -> {
            null
        }

        // It says what the person who decides has to know.
        request.state == RequestState.OPEN -> {
            request.issue.takeIf { it == RequestIssue.WAS_DELETED || it == RequestIssue.DOWNLOAD_FAILED }
        }

        loading.any { it.isRunning || it.isNextSought } -> {
            null
        }

        loading.isNotEmpty() -> {
            RequestIssue.NEEDS_ATTENTION
        }

        isComing -> {
            null
        }

        !isGranted -> {
            findIssueWithoutGrant()
        }

        // Why it can't be prepared is known since then.
        version == null -> {
            request.issue
        }

        findAccessIssue() != null -> {
            findAccessIssue()
        }

        missing.isEmpty() -> {
            RequestIssue.NOT_RELEASED.takeIf { upcoming.isNotEmpty() }
        }

        else -> {
            conditions.general ?: findIssueOfSearch(version, conditions, place)
        }
    }

private fun RequestSituation.findIssueWithoutGrant(): RequestIssue? {
    val isLeft = missing.isNotEmpty() || upcoming.isNotEmpty()
    if (request.state != RequestState.APPROVED || !isLeft) return null
    return when (downloads.firstOrNull()?.row?.state) {
        AcquisitionState.CANCELLED -> RequestIssue.DOWNLOAD_CANCELLED
        AcquisitionState.FAILED -> RequestIssue.DOWNLOAD_FAILED
        else -> RequestIssue.INCOMPLETE
    }
}

private fun RequestSituation.findIssueOfSearch(
    version: WantedVersionRow,
    conditions: RequestConditions,
    place: RequestPlace?,
): RequestIssue? {
    val reasons = missing.map { it.row?.suggestsBecause }
    val rows = missing.mapNotNull { it.row }
    return when {
        version.managedBy != null -> {
            RequestIssue.MANAGED_ELSEWHERE
        }

        place?.isConnected == false -> {
            RequestIssue.LIBRARY_DISCONNECTED
        }

        missing.all { it.row?.fileState == WantedFileState.GONE } -> {
            RequestIssue.WAS_DELETED
        }

        null !in reasons -> {
            if (SuggestReason.CANCELLED in reasons) RequestIssue.DOWNLOAD_CANCELLED else RequestIssue.NEEDS_CHOICE
        }

        missing.all { it.row?.fileState == WantedFileState.UNCLEAR } -> {
            RequestIssue.NEEDS_CHOICE
        }

        // Somebody has turned the season off since.
        rows.size == missing.size && rows.none { it.isLookedFor(version) } -> {
            if (isMovieDeleted) RequestIssue.WAS_DELETED else RequestIssue.INCOMPLETE
        }

        place?.isSetUp == false -> {
            RequestIssue.LIBRARY_NOT_SET_UP
        }

        !conditions.hasClient -> {
            RequestIssue.NO_CLIENT
        }

        !conditions.hasSites -> {
            RequestIssue.NO_SITES
        }

        place?.hasRoom == false -> {
            RequestIssue.NO_SPACE
        }

        rows.any { it.storedSearchId != null } -> {
            if (conditions.isFull) RequestIssue.NO_PLACE else findIssueOfStored(rows)
        }

        rows.isNotEmpty() && rows.all { it.lastResult?.isUnanswered == true } -> {
            RequestIssue.NO_ANSWER
        }

        !wereSearched(missing) -> {
            RequestIssue.SITES_LIMITED.takeIf { conditions.areSitesLimited }
        }

        else -> {
            findIssueOfResults(rows)
        }
    }
}

/** For when nobody looks for it. A movie has no season that could be turned off, so its file was deleted, maybe in another library. */
private val RequestSituation.isMovieDeleted: Boolean
    get() = request.mediaKind == MediaKind.MOVIE && request.leavesDeleted && request.activeGrant != null

/** Why a release that was found isn't downloaded yet. The server decides again about it from time to time. */
private fun findIssueOfStored(rows: List<WantedItemRow>): RequestIssue? =
    rows.filter { it.storedSearchId != null }.firstNotNullOfOrNull { row ->
        when (row.lastResult?.topReason) {
            RefusalReason.NOT_ENOUGH_SPACE -> RequestIssue.NO_SPACE
            RefusalReason.SPACE_UNKNOWN -> RequestIssue.SPACE_UNKNOWN
            RefusalReason.LIBRARY_DISCONNECTED -> RequestIssue.LIBRARY_DISCONNECTED
            RefusalReason.LIBRARY_NOT_SET_UP -> RequestIssue.LIBRARY_NOT_SET_UP
            RefusalReason.NO_CLIENT -> RequestIssue.NO_CLIENT
            RefusalReason.UNKNOWN_FILE -> RequestIssue.NOTHING_SUITABLE
            else -> null
        }
    }

private fun findIssueOfResults(rows: List<WantedItemRow>): RequestIssue {
    val results = rows.mapNotNull { it.lastResult }
    val reasons = results.map { it.topReason }
    return when {
        RefusalReason.NOT_ENOUGH_SPACE in reasons -> RequestIssue.NO_SPACE
        RefusalReason.SPACE_UNKNOWN in reasons -> RequestIssue.SPACE_UNKNOWN
        results.any { it.seenCount > 0 } -> RequestIssue.NOTHING_SUITABLE
        else -> RequestIssue.NOTHING_FOUND
    }
}

private fun WantedItemRow.isLookedFor(version: WantedVersionRow): Boolean =
    requestGrantedAt != null || (version.isMonitored == true && isMonitored != false)
