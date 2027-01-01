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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.RequestFilter
import anystream.models.RequestIssue
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.RequestState
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.REQUEST_ANSWER_LENGTH_MAX
import anystream.models.api.RequestToReview
import anystream.models.api.RequestsResult
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.server.ServerActions
import anystream.presentation.settings.pages.startToFinish
import anystream.presentation.settings.things.ThingQuestion
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

private const val MODE_SETTING = "requests.mode"
private const val AUTOMATIC = "automatic"
private const val LOOKING = "Looking for a download…"
private const val STARTING = "Starting the download…"
private const val RETRY_FAILED = "That didn't work. Try again."
private const val DENIAL_FAILED = "Couldn't deny the request. Try again."
private const val STOP_FAILED = "The server can't stop looking for it right now."

data class RequestsToReviewProps(
    val lastLoaded: LastLoaded = LastLoaded(),
    /** See [TitleStatusProps.isVisible]. */
    val isVisible: Boolean = true,
    /** Opens the downloads of the server. */
    val onShowDownload: (RequestToReview) -> Unit = {},
    /** See [RequestReleasesProps.onSetUpFileNames]. */
    val onSetUpFileNames: (() -> Unit)? = null,
)

/** What all users have requested, and what can be done about it. */
@SingleIn(AppScope::class)
@Inject
class RequestsToReviewPresenter(
    private val client: AnyStreamClient,
    private val requestReviewPresenter: RequestReviewPresenter,
    private val requestReleasesPresenter: RequestReleasesPresenter,
) : Presenter<RequestsToReviewProps, RequestsToReviewModel> {
    @Stable
    private class Rows(
        private val client: AnyStreamClient,
        private val filter: RequestFilter,
    ) {
        var isLoaded by mutableStateOf(false)
            private set

        /** Approved from this list. They stay on it, so that whoever did it sees what becomes of them. */
        var kept by mutableStateOf(emptyList<RequestToReview>())
            private set
        val pager = CursorPager<RequestToReview, String> { cursor ->
            client.requests.getAll(filter, cursor).run { CursorPage(requests, nextCursor) }
        }

        /** Those of [kept] with a release that was chosen by hand. */
        var chosen by mutableStateOf(emptySet<Int>())
            private set

        fun keep(
            items: List<RequestToReview>,
            isChosen: Boolean = false,
        ) {
            if (filter != RequestFilter.OPEN) return
            val ids = items.flatMap { it.ids }.toSet()
            kept = kept.filterNot { it.isPartOf(items) } + items.map(RequestToReview::started)
            chosen = if (isChosen) chosen + ids else chosen - ids
        }

        fun forget() {
            kept = emptyList()
        }

        suspend fun refresh() {
            pager.refresh()
            if (!pager.state.value.failed) isLoaded = true
            if (kept.isEmpty()) return
            val others = attempt {
                client.requests.getAll(RequestFilter.ACTIVE).requests + client.requests.getAll(RequestFilter.DONE).requests
            } ?: return
            // Two that were approved one after the other can be the same row by now.
            kept = kept.map { former -> others.find { it.isPartOf(listOf(former)) } ?: former }.distinctBy { it.request.id }
        }
    }

    private class Content {
        var filter by mutableStateOf(RequestFilter.OPEN)
        val lists = mutableMapOf<RequestFilter, Rows>()
    }

    private class Choice(
        val item: RequestToReview,
        val libraryId: LibraryId? = null,
        val qualityProfileId: QualityProfileId? = null,
    )

    private class Denial(
        val item: RequestToReview,
    ) {
        var reason by mutableStateOf("")
        var isBusy by mutableStateOf(false)
        var error by mutableStateOf<String?>(null)
    }

    @Composable
    override fun model(props: RequestsToReviewProps): RequestsToReviewModel {
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        if (!Permission.check(Permission.ManageTorrents, permissions.orEmpty())) return RequestsToReviewModel(isForbidden = true)
        val content = remember { props.lastLoaded.content as? Content ?: Content().also { props.lastLoaded.content = it } }
        return key(content.filter) {
            val rows = remember { content.lists.getOrPut(content.filter) { Rows(client, content.filter) }.apply { forget() } }
            val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
            listModel(props, rows, content.filter, canConfigure) { content.filter = it }
        }
    }

    @Composable
    private fun listModel(
        props: RequestsToReviewProps,
        rows: Rows,
        filter: RequestFilter,
        canConfigure: Boolean,
        onFilter: (RequestFilter) -> Unit,
    ): RequestsToReviewModel {
        val scope = rememberCoroutineScope()
        val actions = remember { ServerActions(scope) }
        val state by rows.pager.state.collectAsState()
        val isPaused by client.notifications.isPaused.collectAsState()
        var isLoadingMore by remember { mutableStateOf(false) }
        var busyIds by remember { mutableStateOf(emptySet<Int>()) }
        var approvingIds by remember { mutableStateOf(emptySet<Int>()) }
        var reviewed by remember { mutableStateOf<RequestToReview?>(null) }
        var chosen by remember { mutableStateOf<Choice?>(null) }
        var denial by remember { mutableStateOf<Denial?>(null) }
        var stopped by remember { mutableStateOf<RequestToReview?>(null) }

        val open = state.items
        val kept = rows.kept.filterNot { it.isPartOf(open) }
        val items = when {
            kept.isNotEmpty() -> (open + kept).sortedBy { it.request.createdAt }
            filter == RequestFilter.ACTIVE -> open.sortedByDescending { it.issue?.needsPerson == true }
            else -> open
        }
        LaunchedEffect(rows) {
            client.requests.reviewChanges
                .conflate()
                .collect { rows.refresh() }
        }
        KeepUpToDate(
            isRunning = if (filter == RequestFilter.ACTIVE) items.isNotEmpty() else kept.any { it.request.isRunning },
            isLoading = items.any { it.request.isLoading },
            isWatched = props.isVisible && !isPaused,
        ) { rows.refresh() }

        fun refresh() {
            scope.launch { rows.refresh() }
        }

        /** @return what is told about those that stay as they are. */
        fun finish(
            changed: List<RequestToReview>,
            result: RequestsResult,
            failure: String,
        ): String? {
            val problems = result.failures
            rows.keep(changed.filter { item -> item.ids.any { it !in problems } })
            val refused = changed.filter { item -> item.ids.all { it in problems } }
            return when {
                problems.isEmpty() -> {
                    null
                }

                changed.size == 1 -> {
                    val item = changed.single()
                    // Of several users it isn't known whose request it is.
                    problems.values.first().reviewText(if (item.ids.size == 1) item.requesters else emptyList(), failure)
                }

                refused.isEmpty() -> {
                    "Only some of the requests were approved."
                }

                else -> {
                    "${requests(refused.size)} couldn't be approved."
                }
            }
        }

        fun change(
            items: List<RequestToReview>,
            failure: String,
            action: suspend () -> String?,
        ) {
            if (actions.isRunning) return
            val ids = items.flatMap { it.ids }.toSet()
            busyIds = ids
            actions.run({ it.reviewExplanation(failure) }) {
                try {
                    action()
                } finally {
                    rows.refresh()
                    busyIds -= ids
                    approvingIds -= ids
                }
            }
        }

        /** @param success what to say when it isn't seen from the requests. */
        fun approve(
            items: List<RequestToReview>,
            success: String? = null,
            failure: String = APPROVAL_FAILED,
        ) {
            if (actions.isRunning || items.isEmpty()) return
            val ids = items.flatMap { it.ids }.toSet()
            approvingIds = ids
            change(items, failure) {
                finish(items, client.requests.approve(ApproveRequestsBody(ids)), failure) ?: success
            }
        }

        fun run(
            item: RequestToReview,
            action: RequestAction,
        ) {
            when (action) {
                RequestAction.APPROVE -> {
                    // Only all episodes can get large.
                    val isLarge = item.request.mediaKind != MediaKind.MOVIE && item.request.season == null
                    if (isLarge) reviewed = item else approve(listOf(item))
                }

                RequestAction.TRY_AGAIN -> {
                    approve(listOf(item), "The server tries it again.", RETRY_FAILED)
                }

                RequestAction.FIND_REST -> {
                    approve(listOf(item), LOOKING_FOR_REST, REST_FAILED)
                }

                RequestAction.OPTIONS -> {
                    reviewed = item
                }

                RequestAction.CHOOSE_RELEASE -> {
                    chosen = Choice(item)
                }

                RequestAction.DENY -> {
                    denial = Denial(item)
                }

                RequestAction.SHOW_DOWNLOAD -> {
                    props.onShowDownload(item)
                }

                RequestAction.STOP_LOOKING -> {
                    stopped = item
                }
            }
        }

        fun stop(item: RequestToReview) =
            change(listOf(item), "Couldn't stop it. Try again.") {
                val problems = client.requests.stop(item.ids).failures
                // Nobody else has to have decided something, it can also be too early.
                val problem = problems.values.firstOrNull().takeIf { it != RequestProblem.ALREADY_DECIDED }
                when {
                    problems.isEmpty() -> "The server doesn't look for the rest anymore."
                    item.ids.all { it in problems } -> problem.reviewText(item.requesters, STOP_FAILED)
                    else -> "It was only stopped for some of the requests. ${problem.reviewText(emptyList(), STOP_FAILED)}"
                }
            }

        fun deny(open: Denial) {
            if (open.isBusy) return
            open.isBusy = true
            open.error = null
            scope.startToFinish {
                try {
                    val reason = open.reason.trim().ifEmpty { null }
                    val problems = client.requests.deny(DenyRequestsBody(open.item.ids, reason)).failures
                    if (open.item.ids.any { it !in problems }) {
                        denial = null
                        problems.values.firstOrNull()?.let {
                            actions.tell("Only some of the requests were denied. ${it.reviewText(emptyList(), "Try again.")}")
                        }
                    } else {
                        open.error = problems.values.first().reviewText(open.item.requesters, DENIAL_FAILED)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    open.error = e.reviewExplanation(DENIAL_FAILED)
                } finally {
                    open.isBusy = false
                    refresh()
                }
            }
        }

        val isAutomatic = canConfigure && filter == RequestFilter.OPEN && open.isNotEmpty() && isModeAutomatic()
        // Those that were deleted earlier always wait for a person.
        val waiting = if (isAutomatic) open.filter { it.issue != RequestIssue.WAS_DELETED } else emptyList()
        return RequestsToReviewModel(
            filter = filter,
            onFilter = onFilter,
            requests = if (rows.isLoaded) {
                items.map { item ->
                    item.toRow(
                        filter = filter.takeUnless { item in kept } ?: RequestFilter.ACTIVE,
                        isKept = item in kept,
                        isChosen = item.ids.any { it in rows.chosen },
                        isApproving = item.ids.any { it in approvingIds },
                        isBusy = item.ids.any { it in busyIds },
                        onAction = { run(item, it) },
                    )
                }
            } else {
                null
            },
            hasMore = state.hasMore,
            isLoadingMore = isLoadingMore,
            failure = "Couldn't load the requests".takeIf { state.failed && !state.loading },
            approveAll = open.takeIf { filter == RequestFilter.OPEN }?.toApproveAll { approve(it) },
            waiting = waiting.toApproveAll { approve(it) },
            review = reviewed?.let { item ->
                key(item.request.id) {
                    requestReviewPresenter.model(
                        RequestReviewProps(
                            item = item,
                            onClose = { reviewed = null },
                            onApproved = { result ->
                                reviewed = null
                                finish(listOf(item), result, APPROVAL_FAILED)?.let(actions::tell)
                                refresh()
                            },
                            onChooseRelease = { library, quality ->
                                reviewed = null
                                chosen = Choice(item, library, quality)
                            },
                            onOutdated = ::refresh,
                        ),
                    )
                }
            },
            releases = chosen?.let { choice ->
                key(choice) {
                    requestReleasesPresenter.model(
                        RequestReleasesProps(
                            ids = choice.item.ids,
                            title = choice.item.request.title,
                            libraryId = choice.libraryId,
                            qualityProfileId = choice.qualityProfileId,
                            onClose = {
                                chosen = null
                                refresh()
                            },
                            onFinished = { message ->
                                chosen = null
                                rows.keep(listOf(choice.item), isChosen = true)
                                message?.let(actions::tell)
                                refresh()
                            },
                            onOutdated = ::refresh,
                            onLateProblem = actions::tellProblem,
                            onSetUpFileNames = props.onSetUpFileNames,
                        ),
                    )
                }
            },
            denial = denial?.let { open ->
                DenialModel(
                    question = "Deny \"${open.item.request.title}\"?",
                    note = "${open.item.requesters.names()} will see it.",
                    reason = open.reason,
                    isBusy = open.isBusy,
                    error = open.error,
                    onReasonChanged = { open.reason = it.take(REQUEST_ANSWER_LENGTH_MAX) },
                    onDeny = { deny(open) },
                    onClose = { denial = null },
                )
            },
            question = stopped?.let { item ->
                ThingQuestion(
                    title = "Stop looking for \"${item.request.title}\"?",
                    text = "What is here stays, and the rest isn't downloaded for this request anymore.",
                    confirm = RequestAction.STOP_LOOKING.label,
                    isDangerous = false,
                    onConfirm = {
                        stopped = null
                        stop(item)
                    },
                    onDismiss = { stopped = null },
                )
            },
            feedback = actions.feedback,
            onLoadMore = {
                if (!isLoadingMore) {
                    isLoadingMore = true
                    scope.launch { rows.pager.loadMore() }.invokeOnCompletion { isLoadingMore = false }
                }
            },
            onRetry = ::refresh,
        )
    }

    /** Whether the server approves new requests by itself. Older ones still wait after a change of it. */
    @Composable
    private fun isModeAutomatic(): Boolean {
        val isAutomatic by produceState(false) {
            client.settings.state.collect { value = it.values[MODE_SETTING]?.value == AUTOMATIC }
        }
        return isAutomatic
    }
}

private fun RequestToReview.isPartOf(others: List<RequestToReview>): Boolean = others.any { other -> other.ids.any { it in ids } }

/** What it is right after an approval, before the server has told more. */
private fun RequestToReview.started() =
    RequestToReview(
        ids = ids,
        request = request,
        state = RequestState.STARTING,
        requesters = requesters,
        isGranted = true,
        status = status,
        acquisitionId = acquisitionId,
        earlierAnswer = earlierAnswer,
        deniedAt = deniedAt,
        canDeny = canDeny,
        libraryName = libraryName,
    )

private fun List<RequestToReview>.toApproveAll(approve: (List<RequestToReview>) -> Unit): ApproveAllModel? {
    if (isEmpty()) return null
    val deleted = count { it.issue == RequestIssue.WAS_DELETED }
    val note = when {
        deleted == 0 -> null
        size == 1 -> "It was deleted earlier."
        else -> "$deleted of them ${if (deleted == 1) "was" else "were"} deleted earlier."
    }
    return ApproveAllModel(size, note, onApprove = { approve(this) })
}

/** The issue says the same, but for somebody who can do something about it. */
private val EXPLAINED_BY_ISSUE =
    setOf(
        RequestProgress.PROBLEM,
        RequestProgress.NOT_FOUND_YET,
        RequestProgress.NOT_RELEASED,
        RequestProgress.PAUSED,
        RequestProgress.SEARCHING,
    )

internal fun RequestToReview.toRow(
    filter: RequestFilter,
    isKept: Boolean = false,
    isChosen: Boolean = false,
    isApproving: Boolean = false,
    isBusy: Boolean = false,
    onAction: (RequestAction) -> Unit = {},
): RequestRow {
    val hasStarted = isKept && issue == null && (state == RequestState.APPROVED || state == RequestState.AVAILABLE)
    val isWaitingForRelease = issue == RequestIssue.NOT_RELEASED
    // The status has the number of episodes that are still to come.
    val shownIssue = issue?.takeUnless { isApproving || (isWaitingForRelease && request.progress == RequestProgress.READY) }
    return RequestRow(
        item = this,
        status = when {
            isApproving -> RequestStatus(LOOKING)
            state == RequestState.WITHDRAWN -> RequestStatus("Withdrawn")
            hasStarted -> RequestStatus("Approved")
            isKept && issue == null && state == RequestState.STARTING -> RequestStatus(if (isChosen) STARTING else LOOKING)
            request.progress == RequestProgress.WAITING_FOR_APPROVAL -> null
            issue != null && request.progress in EXPLAINED_BY_ISSUE -> null
            else -> request.status()
        },
        issue = shownIssue?.text(requesters, status, request.mediaKind),
        isIssueExpected = isWaitingForRelease,
        earlier = deniedText().takeIf { filter == RequestFilter.OPEN },
        buttons = if (isApproving || (isKept && issue == null)) emptyList() else buttons(filter),
        menu = if (isApproving) emptyList() else menu(filter),
        isBusy = isBusy,
        onAction = onAction,
    )
}

/** Nothing can be downloaded for the user until somebody changes what they can watch. */
private val NEEDS_ACCESS = setOf(RequestIssue.NOT_ALLOWED, RequestIssue.NO_ACCESS)

private fun RequestToReview.buttons(filter: RequestFilter): List<RequestAction> =
    when (filter) {
        RequestFilter.OPEN -> {
            listOf(RequestAction.APPROVE, RequestAction.CHOOSE_RELEASE, RequestAction.DENY)
        }

        RequestFilter.ACTIVE -> {
            val canGoOn = issue !in NEEDS_ACCESS
            val isRestMissing = !isGranted && !request.isLoading && (request.hereCount < request.dueCount || request.upcomingCount > 0)
            listOfNotNull(
                when {
                    // The button for the rest does the same.
                    isRestMissing && (issue == null || issue == RequestIssue.INCOMPLETE) -> RequestAction.FIND_REST

                    canGoOn && issue != null && issue != RequestIssue.NOT_RELEASED -> RequestAction.TRY_AGAIN

                    else -> null
                },
                // One file is all that a movie needs.
                RequestAction.CHOOSE_RELEASE.takeIf { canGoOn && !(request.isLoading && request.mediaKind == MediaKind.MOVIE) },
                RequestAction.SHOW_DOWNLOAD.takeIf { acquisitionId != null },
            )
        }

        RequestFilter.DONE -> {
            emptyList()
        }
    }

private fun RequestToReview.menu(filter: RequestFilter): List<RequestAction> {
    if (filter == RequestFilter.OPEN) return listOf(RequestAction.OPTIONS)
    val isActive = filter == RequestFilter.ACTIVE
    // Another library can have enough space, or be one that the user can use.
    val canMove =
        isActive && issue !in NEEDS_ACCESS && state == RequestState.STARTING && issue != null && issue != RequestIssue.NOT_RELEASED
    return listOfNotNull(
        RequestAction.OPTIONS.takeIf { canMove },
        RequestAction.DENY.takeIf { isActive && canDeny },
        RequestAction.STOP_LOOKING.takeIf { canStop },
    )
}
