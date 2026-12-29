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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.api.RequestsException
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.api.AwaitedEpisode
import anystream.models.api.AwaitedState
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MediaRequest
import anystream.models.api.TvShowResponse
import anystream.models.api.UpNext
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.media.KnownTitle
import anystream.presentation.media.TitlePictures
import anystream.presentation.media.toDetails
import anystream.presentation.media.toPlayModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How many questions in a row have to fail before the user is told, a single one often does. */
private const val MAX_QUIET_FAILURES = 2

/** The library shows a new file a moment after its download is over. */
private val LAST_STEP_TIME = 30.seconds

data class PlayWhenReadyProps(
    /** Of the server, or of the metadata provider for a title that the server doesn't have. */
    val titleId: String,
    val isStored: Boolean,
    /** What the page before has shown. */
    val known: KnownTitle? = null,
    /** Nothing starts while nobody looks at it. */
    val isVisible: Boolean = true,
    /** Called once. */
    val onPlay: (MediaLinkId) -> Unit = {},
)

/**
 * Follows the download of a title and plays it as soon as that's possible. Of a show it's the next episode that the user hasn't
 * seen, others only start when the user wants it.
 */
@SingleIn(AppScope::class)
@Inject
class PlayWhenReadyPresenter(
    private val client: AnyStreamClient,
    private val titleStatusPresenter: TitleStatusPresenter,
) : Presenter<PlayWhenReadyProps, PlayWhenReadyModel> {
    @Stable
    private inner class Title(
        private val props: PlayWhenReadyProps,
    ) {
        var response by mutableStateOf(props.known?.response)
            private set
        var storedId by mutableStateOf(MetadataId(props.titleId).takeIf { props.isStored })
            private set
        var isGone by mutableStateOf(false)
            private set
        var failures by mutableIntStateOf(0)
            private set

        /** What is shown stays when the server doesn't answer. */
        suspend fun load(request: MediaRequest?) {
            try {
                find(request)
                isGone = false
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val status = (e as? AnyStreamClientException)?.response?.status
                val isAnswer = e is RequestsException || (status != null && status.value < HttpStatusCode.InternalServerError.value)
                failures = if (isAnswer) 0 else failures + 1
                // Users can't always see a title before something of it is here.
                val isMissing = status == HttpStatusCode.NotFound || (e as? RequestsException)?.problem == RequestProblem.TITLE_NOT_FOUND
                isGone = isMissing && (storedId != null || response == null)
            }
        }

        private suspend fun find(request: MediaRequest?) {
            val known = storedId ?: request?.metadataId
            if (known != null) return open(known)
            if (response == null) {
                val loaded = client.requests.getTitle(props.titleId)
                response = loaded
                val id = loaded.toDetails().mediaId
                if (id.value != props.titleId) open(id)
            } else if (request != null) {
                client.requests
                    .get(request.id)
                    .metadataId
                    ?.let { open(it) }
            }
        }

        private suspend fun open(id: MetadataId) {
            response = client.library.lookupMedia(id)
            storedId = id
        }
    }

    @Composable
    override fun model(props: PlayWhenReadyProps): PlayWhenReadyModel = key(props.titleId) { waitingModel(props) }

    @Composable
    private fun waitingModel(props: PlayWhenReadyProps): PlayWhenReadyModel {
        val title = remember { Title(props) }
        val response = title.response
        val isPaused by client.notifications.isPaused.collectAsState()
        val isWatched = props.isVisible && !isPaused
        val statusState = remember { LastLoaded() }
        var reloads by remember { mutableIntStateOf(0) }
        val status = response?.let {
            titleStatusPresenter.model(
                TitleStatusProps(
                    titleId = props.titleId,
                    response = it,
                    canPlay = false,
                    lastLoaded = statusState,
                    isVisible = props.isVisible,
                    onReload = { reloads += 1 },
                ),
            )
        }
        val currentStatus by rememberUpdatedState(status)

        fun isSoon(): Boolean =
            title.failures > 0 ||
                currentStatus?.progress?.isBusy == true ||
                currentStatus?.request?.progress == RequestProgress.READY ||
                title.response.awaited?.state == AwaitedState.LOADING
        LaunchedEffect(isWatched, reloads) {
            while (isWatched) {
                title.load(currentStatus?.request)
                var waited = Duration.ZERO
                // It can get faster in the meantime.
                do {
                    delay(LOADING_INTERVAL)
                    waited += LOADING_INTERVAL
                } while (!isSoon() && waited < REQUEST_INTERVAL)
            }
        }

        val awaited = response.awaited
        val coming = status?.progress
        var isRequestKnown by remember { mutableStateOf(false) }
        LaunchedEffect(status == null) {
            if (status == null) return@LaunchedEffect
            delay(LOADING_INTERVAL)
            isRequestKnown = true
        }
        val missing = awaited
            ?.takeIf { it.mediaLinkId == null }
            // What is said about it depends on the request.
            ?.takeUnless { it.state == AwaitedState.NOT_WANTED && status?.request == null && !isRequestKnown }
        val progress = missing?.toTitleProgress(status?.request, coming) ?: coming
        val file = when (awaited) {
            // Older servers only say what is here.
            null -> response?.toPlayModel()?.mediaLinkId?.takeUnless { coming?.isBusy == true && response.isWatchedAgain }

            else -> awaited.mediaLinkId
        }
        val onPlay by rememberUpdatedState(props.onPlay)
        var hasPlayed by remember { mutableStateOf(false) }
        LaunchedEffect(file, isWatched) {
            if (file == null || !isWatched || hasPlayed) return@LaunchedEffect
            hasPlayed = true
            onPlay(file)
        }
        val ready = awaited?.takeIf { it.mediaLinkId == null }?.let { (response as TvShowResponse).findReady() }
        return PlayWhenReadyModel(
            title = response?.title.orEmpty(),
            storedId = title.storedId,
            episode = awaited?.episode?.run { listOf("S$seasonNumber E$number", name).filter(String::isNotBlank).joinToString(" · ") },
            pictures = props.known?.pictures ?: TitlePictures(),
            progress = when {
                title.isGone -> TitleProgress(TitleStep.PROBLEM, TITLE_NOT_AVAILABLE)
                title.failures >= MAX_QUIET_FAILURES -> withoutConnection(progress)
                else -> progress ?: rememberLastStep(status, isWatched)
            },
            ready = ready?.takeUnless { title.isGone }?.let { next ->
                ReadyEpisode(
                    label = "Play S${next.episode.seasonNumber} E${next.episode.number} now",
                    onPlay = {
                        if (!hasPlayed) {
                            hasPlayed = true
                            onPlay(next.mediaLinkId)
                        }
                    },
                )
            },
        )
    }

    private fun withoutConnection(progress: TitleProgress?) =
        TitleProgress(
            step = TitleStep.WAITING,
            label = "No connection to your server",
            fraction = progress?.fraction,
            facts = "Trying again…",
        )

    /** What to say when nothing is on its way. Null for a moment at the start. */
    @Composable
    private fun rememberLastStep(
        status: TitleStatusModel?,
        isWatched: Boolean,
    ): TitleProgress? {
        val request = status?.request
        val isEnded = request?.progress == RequestProgress.DENIED || request?.progress == RequestProgress.ENDED
        var isLate by remember { mutableStateOf(false) }
        LaunchedEffect(status == null, isWatched) {
            if (status == null || !isWatched) return@LaunchedEffect
            delay(LAST_STEP_TIME)
            isLate = true
        }
        return when {
            isEnded -> TitleProgress(TitleStep.PROBLEM, status.text.orEmpty(), facts = status.detail)
            isLate -> TitleProgress(TitleStep.PROBLEM, "Nothing is downloading at the moment")
            request?.progress == RequestProgress.READY -> TitleProgress(TitleStep.IMPORTING, IMPORTING)
            else -> null
        }
    }
}

private val MediaLookupResponse?.awaited: AwaitedEpisode?
    get() = (this as? TvShowResponse)?.awaited

/** One that the user has seen before isn't worth a button. */
private fun TvShowResponse.findReady(): UpNext? = upNext?.takeUnless { userStates[it.episode.id]?.isWatched == true }

/** Whether there are only episodes that the user has seen before. Specials aren't counted. */
private val MediaLookupResponse.isWatchedAgain: Boolean
    get() = this is TvShowResponse && userStates[tvShow.id]?.unwatchedCount == 0 && upNext?.episode?.seasonNumber != 0
