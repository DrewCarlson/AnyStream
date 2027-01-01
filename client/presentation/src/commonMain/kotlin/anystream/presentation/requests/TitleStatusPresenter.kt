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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.RequestsApiClient
import anystream.client.api.RequestsException
import anystream.models.AcquisitionState
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RequestFilter
import anystream.models.RequestNews
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.models.ShowStatus
import anystream.models.api.AwaitedState
import anystream.models.api.CreateRequestBody
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MediaRequest
import anystream.models.api.MovieResponse
import anystream.models.api.RequestOptions
import anystream.models.api.RequestToReview
import anystream.models.api.SeasonResponse
import anystream.models.api.TitleAcquisition
import anystream.models.api.TvShowResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.server.ServerActions
import anystream.presentation.server.text
import anystream.presentation.settings.pages.startToFinish
import anystream.presentation.settings.things.ThingQuestion
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** While something loads. */
internal val LOADING_INTERVAL = 3.seconds

/** For everything else that can change without an event. */
internal val REQUEST_INTERVAL = 15.seconds
private val REVIEW_INTERVAL = 3.seconds
internal const val REQUESTED = "Requested"
internal const val WITHDRAWN = "Request withdrawn"

data class TitleStatusProps(
    /** Of the server, or of the metadata provider for a title that the server doesn't have. */
    val titleId: String,
    val response: MediaLookupResponse,
    /** The one whose episodes are on the page. */
    val season: SeasonResponse? = null,
    /** Whether the page has something to play. */
    val canPlay: Boolean,
    val lastLoaded: LastLoaded = LastLoaded(),
    /** That the page before has shown, until the server answers. */
    val knownRequest: MediaRequest? = null,
    /** Browsers tell it here, the apps stop [anystream.client.api.NotificationsClient] in the background. */
    val isVisible: Boolean = true,
    /** Whether the page has other ways to get the title for those who manage downloads. */
    val hasOwnDownloads: Boolean = false,
    /** Loads the title and the open season again, without losing the place. */
    val onReload: () -> Unit = {},
    /** After each request, to ask whether the system may tell what becomes of it. */
    val onRequestSent: () -> Unit = {},
)

/** How a title gets here: the request of the user, the download of the server, and what can be requested. Keeps the page up to date. */
@SingleIn(AppScope::class)
@Inject
class TitleStatusPresenter(
    private val client: AnyStreamClient,
) : Presenter<TitleStatusProps, TitleStatusModel> {
    /** What the server knows about the user and the title. */
    @Stable
    private class TitleRequest(
        private val client: AnyStreamClient,
        private val titleId: String,
        known: MediaRequest?,
    ) {
        var options by mutableStateOf<RequestOptions?>(null)
            private set
        var request by mutableStateOf(known)

        suspend fun load() {
            // Older servers have none.
            val loaded = attempt { client.requests.getOptions(titleId) } ?: return
            options = loaded
            request = loaded.request
        }

        /** Only the request, as long as it can change. */
        suspend fun refresh() {
            val former = request?.takeIf { it.isActive && options != null } ?: return load()
            val current = try {
                client.requests.get(former.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if ((e as? RequestsException)?.problem == RequestProblem.REQUEST_NOT_FOUND) load()
                return
            }
            if (current.isActive) request = current else load()
        }
    }

    @Composable
    override fun model(props: TitleStatusProps): TitleStatusModel {
        val response = props.response
        // Seasons and episodes are part of what is requested on the page of their show.
        val kind = when (response) {
            is MovieResponse -> MediaKind.MOVIE
            is TvShowResponse -> MediaKind.TV
            else -> null
        }
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val isManager = Permission.check(Permission.ManageTorrents, permissions.orEmpty())
        val isPaused by client.notifications.isPaused.collectAsState()
        val isWatched = props.isVisible && !isPaused
        val onReload by rememberUpdatedState(props.onReload)

        val title = remember(props.titleId) {
            props.lastLoaded.content as? TitleRequest
                ?: TitleRequest(client, props.titleId, props.knownRequest).also { props.lastLoaded.content = it }
        }
        // Nothing more can be requested of a movie that is here.
        val canBeRequested = kind == MediaKind.TV || (kind == MediaKind.MOVIE && !props.canPlay)
        val asksHere = canBeRequested && !(isManager && props.hasOwnDownloads)
        LaunchedEffect(title, asksHere) {
            if (asksHere) {
                client.requests.changes
                    .conflate()
                    .collect { title.refresh() }
            }
        }
        val request = title.request.takeIf { asksHere }
        KeepRequestUpToDate(request, isWatched) { title.refresh() }
        ReloadPage(request, response.isDownloading(props.season), props.canPlay, isWatched) { onReload() }

        val rows = if (isManager && kind != null) rememberRows(props.titleId) else emptyList()
        val userId = client.user.authedUser()?.id
        val requesters = rows.flatMap { it.requesters }.distinctBy { it.id }.filter { it.id != userId }

        val scope = rememberCoroutineScope()
        val actions = remember { ServerActions(scope) }
        val form = remember(title) { RequestForm() }
        val verb = if (isManager) "Download" else "Request"

        var isAskingAboutDeleted by remember(title) { mutableStateOf(false) }

        fun sent(sent: MediaRequest) {
            title.request = sent
            props.onRequestSent()
        }

        fun sendForm(chosen: RequestScope) {
            form.isSending = true
            form.error = null
            scope.startToFinish {
                try {
                    sent(client.requests.create(CreateRequestBody(props.titleId, chosen)))
                    form.close()
                    // The status says what happens for those who don't wait for anybody.
                    if (!isManager) actions.tell(REQUESTED)
                    title.load()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    form.error = e.requestExplanation()
                } finally {
                    form.isSending = false
                }
            }
        }

        fun sendMovie() {
            actions.run(Throwable::requestExplanation) {
                sent(client.requests.create(CreateRequestBody(props.titleId)))
                REQUESTED.takeUnless { isManager }
            }
        }

        val options = title.options.takeIf { asksHere && it?.canRequest == true }
        val isEnded = (response as? TvShowResponse)?.extras?.showStatus == ShowStatus.ENDED
        val choices = remember(options, isEnded) { options?.toChoices(isEnded).orEmpty() }
        val isRunning = request?.isRunning == true
        val canAsk = when (kind) {
            MediaKind.MOVIE -> options != null && request?.isActive != true
            MediaKind.TV -> choices.any { it.isEnabled }
            else -> false
        }
        val row = rows.find { request?.id in it.ids }.takeIf { isManager }
        // Whoever manages downloads is the administrator who has to look into it.
        val issue = row
            ?.issue
            ?.takeIf { request?.progress == RequestProgress.PROBLEM }
            ?.text(row.requesters, row.status, row.request.mediaKind)
        val status = request?.shownStatus(props, issue)
        if (kind != null) MarkSeen(props.titleId, request, isStatusShown = status != null, isWatched)
        LaunchedEffect(canAsk) { if (!canAsk) isAskingAboutDeleted = false }
        val acquisition = response.acquisition
        val progress = when {
            status == null -> acquisition?.toTitleProgress(props.canPlay)
            else -> request.toTitleProgress(acquisition.hasFailed, issue)
        }?.let { shown ->
            // Others can't do anything about it.
            val paused = response.pausedText?.takeIf { shown.step == TitleStep.PROBLEM && acquisition?.acquisitionId != null }
            if (paused == null) shown else shown.copy(note = listOfNotNull(paused, shown.note).joinToString(" · "))
        }
        val isPlayExpected = kind != null && if (props.canPlay) response.isNextLoading else canWait(request, isRunning, acquisition)
        return TitleStatusModel(
            text = if (status != null) status.text else availabilityOf(acquisition, response.wantedStatus, props.canPlay),
            detail = status?.detail,
            progress = progress,
            isPlayExpected = isPlayExpected,
            request = request,
            ask = if (!canAsk) {
                null
            } else {
                AskModel(
                    label = verb,
                    menuLabel = if (kind == MediaKind.TV) "$verb episodes" else verb,
                    isMain = !props.canPlay && !isRunning && !isPlayExpected,
                    isSending = actions.isRunning,
                    onClick = {
                        when {
                            kind == MediaKind.TV -> form.open(choices)
                            (options?.deletedCount ?: 0) > 0 -> isAskingAboutDeleted = true
                            else -> sendMovie()
                        }
                    },
                )
            },
            form = if (form.isOpen) form.toModel(response.title.orEmpty(), verb, choices, ::sendForm) else null,
            question = if (isAskingAboutDeleted && canAsk) {
                ThingQuestion(
                    title = "$verb \"${response.title.orEmpty()}\" again?",
                    text = "It was deleted earlier.",
                    confirm = verb,
                    isDangerous = false,
                    onConfirm = {
                        isAskingAboutDeleted = false
                        sendMovie()
                    },
                    onDismiss = { isAskingAboutDeleted = false },
                )
            } else {
                null
            },
            onWithdraw = request?.takeIf { it.canWithdraw }?.let { withdrawn ->
                {
                    actions.run(Throwable::withdrawExplanation) {
                        try {
                            client.requests.withdraw(withdrawn.id)
                        } finally {
                            title.load()
                        }
                        WITHDRAWN
                    }
                }
            },
            canChooseRelease = isManager && isRunning && !request.isLoading,
            requestedBy = if (requesters.isEmpty()) null else "Requested by ${requesters.names()}",
            acquisition = acquisition.takeIf { status == null },
            feedback = actions.feedback,
        )
    }

    /** Null when the page says more without it. */
    private fun MediaRequest.shownStatus(
        props: TitleStatusProps,
        issue: String?,
    ): RequestStatus? {
        val isShown = isRunning || (!props.canPlay && !props.response.isDownloading(props.season))
        if (!isShown) return null
        return if (issue != null) RequestStatus(issue) else status(hasFailed = props.response.acquisition.hasFailed)
    }

    private val TitleAcquisition?.hasFailed: Boolean
        get() = this?.state == AcquisitionState.FAILED || this?.state == AcquisitionState.CANCELLED

    /** Whether a show has something to play, while the episode that the user would see next is only on its way. */
    private val MediaLookupResponse.isNextLoading: Boolean
        get() = (this as? TvShowResponse)?.awaited?.run { mediaLinkId == null && state == AwaitedState.LOADING } == true

    /** Nobody waits for the day when a title comes out. A download can also be one that somebody has started without a request. */
    private fun canWait(
        request: MediaRequest?,
        isRunning: Boolean,
        acquisition: TitleAcquisition?,
    ): Boolean =
        when (request?.progress) {
            RequestProgress.READY -> true
            RequestProgress.NOT_RELEASED -> false
            else -> isRunning || acquisition?.toTitleProgress()?.isBusy == true
        }

    /** The open requests for the title, also of others. */
    @Composable
    private fun rememberRows(titleId: String): List<RequestToReview> {
        val rows by produceState(emptyList<RequestToReview>(), titleId) {
            client.requests.reviewChanges.conflate().collect {
                attempt { client.requests.getAll(RequestFilter.OPEN).requests + client.requests.getAll(RequestFilter.ACTIVE).requests }
                    ?.let { all -> value = all.filter { it.request.isAbout(titleId) } }
                delay(REVIEW_INTERVAL)
            }
        }
        return rows
    }

    /** The user learns what is new from the page, but only from [isStatusShown] that a request was denied. */
    @Composable
    private fun MarkSeen(
        titleId: String,
        request: MediaRequest?,
        isStatusShown: Boolean,
        isWatched: Boolean,
    ) {
        val own by client.requests.own.collectAsState()
        val unseen = (own?.news.orEmpty() + listOfNotNull(request))
            .filter { it.isUnseen && it.isAbout(titleId) }
            .filter { it.news !in ENDINGS || (isStatusShown && it.id == request?.id) }
            .mapNotNull { news -> news.newsAt?.let { news.id to it } }
            .toMap()
        LaunchedEffect(unseen, isWatched) {
            if (isWatched) attempt { client.requests.markSeen(unseen) }
        }
    }
}

private val ENDINGS = setOf(RequestNews.DENIED, RequestNews.ENDED)

internal fun MediaRequest.isAbout(titleId: String): Boolean = metadataId == MetadataId(titleId) || remoteId == titleId

/** @param news the ids of requests, and when their news happened. */
internal suspend fun RequestsApiClient.markSeen(news: Map<Int, Instant>) {
    markSeen(news.keys, news.values.maxOrNull() ?: return)
}

/** Null when it didn't work, for what isn't worth a message. */
internal suspend fun <T : Any> attempt(request: suspend () -> T): T? =
    try {
        request()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

/** Asks for one request or a list of them as long as [request] can change, and when the user looks at it again. */
@Composable
internal fun KeepRequestUpToDate(
    request: MediaRequest?,
    isWatched: Boolean,
    refresh: suspend () -> Unit,
) = KeepUpToDate(request?.isRunning == true, request?.isLoading == true, isWatched, refresh)

@Composable
internal fun KeepUpToDate(
    isRunning: Boolean,
    isLoading: Boolean,
    isWatched: Boolean,
    refresh: suspend () -> Unit,
) {
    val currentRefresh by rememberUpdatedState(refresh)
    var wasHidden by remember { mutableStateOf(false) }
    LaunchedEffect(isRunning, isLoading, isWatched) {
        if (!isWatched) wasHidden = true
        if (!isRunning || !isWatched) return@LaunchedEffect
        if (wasHidden) currentRefresh()
        wasHidden = false
        while (true) {
            delay(if (isLoading) LOADING_INTERVAL else REQUEST_INTERVAL)
            currentRefresh()
        }
    }
}

/** What a request brings has to be on the page, so that it can be played. The request itself doesn't know the files. */
@Composable
private fun ReloadPage(
    request: MediaRequest?,
    isDownloading: Boolean,
    canPlay: Boolean,
    isWatched: Boolean,
    reload: () -> Unit,
) {
    val currentReload by rememberUpdatedState(reload)
    val content = request?.let { Triple(it.canPlay, it.hereCount, it.metadataId) }
    val isMissing = request?.canPlay == true && !canPlay
    var known by remember { mutableStateOf(content) }
    LaunchedEffect(content) {
        val former = known
        known = content
        if (content != null && if (former == null) isMissing else former != content) currentReload()
    }
    PageRefresh(isActive = isWatched && (isDownloading || isMissing || request?.isLoading == true), reload)
}

/** Loads a page again and again while something on it changes by itself. */
@Composable
fun PageRefresh(
    isActive: Boolean,
    onRefresh: () -> Unit,
) {
    val refresh by rememberUpdatedState(onRefresh)
    LaunchedEffect(isActive) {
        while (isActive) {
            delay(REQUEST_INTERVAL)
            refresh()
        }
    }
}
