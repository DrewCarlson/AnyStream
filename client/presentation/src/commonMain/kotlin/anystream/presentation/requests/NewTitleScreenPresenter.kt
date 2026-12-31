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
import anystream.models.MediaExtras
import anystream.models.MetadataId
import anystream.models.RequestProblem
import anystream.models.TvSeason
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.TvShowResponse
import anystream.models.label
import anystream.presentation.account.count
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.media.KnownTitle
import anystream.presentation.media.TitlePictures
import anystream.presentation.media.inViewingOrder
import anystream.presentation.media.toDetails
import anystream.presentation.server.ServerFeedback
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

data class NewTitleScreenProps(
    /** Of the metadata provider. */
    val remoteId: String,
    val lastLoaded: LastLoaded = LastLoaded(),
    val isVisible: Boolean = true,
    /** See [TitleStatusProps.hasOwnDownloads]. */
    val hasOwnDownloads: Boolean = false,
    /** The server has the title by now, so its page replaces this one. It's loaded already, for [anystream.presentation.media.MediaScreenProps]. */
    val onStored: (KnownTitle) -> Unit = {},
    val onRequestSent: () -> Unit = {},
    /** See [RequestReleasesProps.onSetUpFileNames]. */
    val onSetUpFileNames: (() -> Unit)? = null,
)

/** The page of a movie or show that isn't in the library. */
@SingleIn(AppScope::class)
@Inject
class NewTitleScreenPresenter(
    private val client: AnyStreamClient,
    private val titleStatusPresenter: TitleStatusPresenter,
    private val requestReleasesPresenter: RequestReleasesPresenter,
) : Presenter<NewTitleScreenProps, NewTitleScreenModel> {
    @Stable
    private class Content {
        var response by mutableStateOf<MediaLookupResponse?>(null)
        var failure by mutableStateOf<Throwable?>(null)
    }

    @Composable
    override fun model(props: NewTitleScreenProps): NewTitleScreenModel =
        key(props.remoteId) {
            val content = remember { props.lastLoaded.content as? Content ?: Content().also { props.lastLoaded.content = it } }
            var loads by remember { mutableIntStateOf(0) }
            LaunchedEffect(loads) {
                if (content.response != null) return@LaunchedEffect
                content.failure = null
                try {
                    content.response = client.requests.getTitle(props.remoteId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    content.failure = e
                }
            }
            val response = content.response
            val failure = content.failure
            when {
                response != null -> loadedModel(props, response)
                failure == null -> NewTitleScreenModel.Loading
                failure.isMissingTitle -> NewTitleScreenModel.NotFound()
                else -> NewTitleScreenModel.LoadingFailed { loads += 1 }
            }
        }

    @Composable
    private fun loadedModel(
        props: NewTitleScreenProps,
        response: MediaLookupResponse,
    ): NewTitleScreenModel {
        val onStored by rememberUpdatedState(props.onStored)
        val details = remember(response) { response.toDetails() }
        var reloads by remember { mutableIntStateOf(0) }
        val status = titleStatusPresenter.model(
            TitleStatusProps(
                titleId = props.remoteId,
                response = response,
                canPlay = false,
                lastLoaded = props.lastLoaded.at("status"),
                isVisible = props.isVisible,
                hasOwnDownloads = props.hasOwnDownloads,
                onReload = { reloads += 1 },
                onRequestSent = props.onRequestSent,
            ),
        )
        val storedId = details.mediaId.takeIf { it != MetadataId(props.remoteId) } ?: status.request?.metadataId
        var addedId by remember { mutableStateOf<MetadataId?>(null) }
        val pageId = addedId ?: storedId
        // The list of releases stays open until the user closes it, also when nothing else can be chosen by then.
        var chosenId by remember { mutableStateOf<Int?>(null) }
        var lateProblem by remember { mutableStateOf<String?>(null) }
        val canLeave = props.isVisible && chosenId == null
        val pictures = response.pictures
        val request by rememberUpdatedState(status.request)
        LaunchedEffect(pageId, reloads, canLeave) {
            if (!canLeave || pageId == null) return@LaunchedEffect
            var stored = attempt { client.library.lookupMedia(pageId) }
            // It fails for a title that the user can't see yet, then this page stays. Nothing else would ask for one that was just added.
            while (stored == null && addedId != null) {
                delay(LOADING_INTERVAL)
                stored = attempt { client.library.lookupMedia(pageId) }
            }
            stored?.let { onStored(KnownTitle(pageId.value, it, pictures, request)) }
        }

        val requestId = status.request?.id?.takeIf { status.canChooseRelease }
        return NewTitleScreenModel.Loaded(
            response = response,
            details = details,
            remoteId = props.remoteId,
            pictures = pictures,
            genres = response.extras.genreNames,
            status = lateProblem?.let { problem ->
                status.copy(feedback = ServerFeedback(problem, onShown = { lateProblem = null }, isError = true))
            } ?: status,
            seasons = remember(response) {
                (response as? TvShowResponse)
                    ?.seasons
                    .orEmpty()
                    .inViewingOrder()
                    .map(TvSeason::toNewSeason)
            },
            onAdded = { addedId = it },
            onChooseRelease = requestId?.let { { chosenId = it } },
            releases = chosenId?.let { id ->
                requestReleasesPresenter.model(
                    RequestReleasesProps(
                        ids = setOf(id),
                        title = details.title,
                        onClose = { chosenId = null },
                        onLateProblem = { lateProblem = it },
                        onSetUpFileNames = props.onSetUpFileNames,
                    ),
                )
            },
        )
    }
}

private val Throwable.isMissingTitle: Boolean
    get() = (this as? RequestsException)?.problem == RequestProblem.TITLE_NOT_FOUND ||
        (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound

private val MediaLookupResponse.extras: MediaExtras
    get() = when (this) {
        is MovieResponse -> extras
        is TvShowResponse -> extras
        else -> null
    } ?: MediaExtras()

private val MediaLookupResponse.pictures: TitlePictures
    get() = extras.run { TitlePictures(posterUrl, backdropUrl) }

private fun TvSeason.toNewSeason() =
    NewSeason(
        number = seasonNumber,
        name = label,
        details = listOfNotNull(
            airDate?.toLocalDateTime(TimeZone.UTC)?.year?.toString(),
            episodeCount?.let { count(it.toLong(), "episode") },
        ).joinToString(" · ").ifEmpty { null },
    )
