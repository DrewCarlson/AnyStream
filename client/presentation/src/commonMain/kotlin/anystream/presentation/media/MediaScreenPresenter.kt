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
package anystream.presentation.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.Downloads
import anystream.client.downloads.toDownloadTitle
import anystream.client.util.CommandAction
import anystream.client.util.CommandFeedback
import anystream.client.util.FeedbackLevel
import anystream.client.util.commandFeedback
import anystream.client.util.previewFeedback
import anystream.models.Descriptor
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RefreshDepth
import anystream.models.UserListId
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.collection.produceCollectionPicker
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.downloads.DownloadActionModel
import anystream.presentation.downloads.KeepEpisodesModel
import anystream.presentation.downloads.SAVE_LABEL
import anystream.presentation.downloads.actionLabel
import anystream.presentation.downloads.launchDownloadTask
import anystream.presentation.manage.produceManagement
import anystream.presentation.model.MenuOptionIcon
import anystream.presentation.model.MenuOptionModel
import anystream.presentation.newepisodes.produceFollow
import anystream.presentation.playlist.producePlaylistPicker
import anystream.presentation.prepared.preparedTargets
import anystream.presentation.prepared.producePreparedVersions
import anystream.presentation.problem.ProblemTarget
import anystream.presentation.problem.produceProblemForm
import anystream.presentation.releases.ReleaseListPresenter
import anystream.presentation.requests.RequestReleasesPresenter
import anystream.presentation.requests.RequestReleasesProps
import anystream.presentation.requests.TitleStatusPresenter
import anystream.presentation.requests.TitleStatusProps
import anystream.presentation.subtitles.produceSubtitleFinder
import anystream.routing.Routes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

data class MediaScreenProps(
    val mediaId: MetadataId,
    val changes: WatchedChanges,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onPlay: (MediaLinkId) -> Unit = {},
    /** Plays a title of a playlist or of a shuffled show. */
    val onPlayFrom: (MediaLinkId, UserListId) -> Unit = { _, _ -> },
    val onDownloadsClicked: () -> Unit = {},
    /** What another page has loaded of it a moment ago. */
    val storedTitle: KnownTitle? = null,
    /** Whether [MediaScreenModel.Loaded.status] is needed. */
    val hasStatus: Boolean = true,
    val onRequestSent: () -> Unit = {},
    /** See [RequestReleasesProps.onSetUpFileNames]. */
    val onSetUpFileNames: (() -> Unit)? = null,
)

@SingleIn(AppScope::class)
@Inject
class MediaScreenPresenter(
    private val client: AnyStreamClient,
    private val downloads: Downloads? = null,
) : Presenter<MediaScreenProps, MediaScreenModel> {
    private val titleStatus = TitleStatusPresenter(client)
    private val requestReleases = RequestReleasesPresenter(client, ReleaseListPresenter(client))

    private sealed class DataState {
        data object Loading : DataState()

        data class Loaded(
            val response: MediaLookupResponse,
            val revision: Int,
        ) : DataState()

        data object NotFound : DataState()

        data object LoadingFailed : DataState()
    }

    private class Kept(
        val state: DataState.Loaded,
        val seasons: KeptSeasons,
    )

    @Composable
    override fun model(props: MediaScreenProps): MediaScreenModel {
        var retryTick by remember { mutableIntStateOf(0) }
        val onRetry = remember { { retryTick += 1 } }
        // Changing title or retrying starts over from Loading.
        return key(props.mediaId, retryTick) { produceMediaState(props, onRetry) }
    }

    @Composable
    private fun produceMediaState(
        props: MediaScreenProps,
        onRetry: () -> Unit,
    ): MediaScreenModel {
        val changes = props.changes
        val kept = remember { props.lastLoaded.content as? Kept }
        val keptSeasons = remember { kept?.seasons ?: KeptSeasons() }
        var state by remember {
            mutableStateOf(
                kept?.state ?: props.storedTitle?.let { DataState.Loaded(it.response, changes.revision) } ?: DataState.Loading,
            )
        }
        var isUpToDate by remember { mutableStateOf(false) }
        var reloads by remember { mutableIntStateOf(0) }
        var hasNewOrder by remember { mutableStateOf(false) }
        var hasNewFiles by remember { mutableStateOf(false) }
        LaunchedEffect(changes.settledRevision, reloads) {
            val revision = changes.revision
            try {
                state = DataState.Loaded(client.library.lookupMedia(props.mediaId), revision)
                isUpToDate = true
                if (hasNewOrder) keptSeasons.reload()
                hasNewOrder = false
                if (hasNewFiles) keptSeasons.refresh()
                hasNewFiles = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isUpToDate) return@LaunchedEffect
                val isMissing = (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound
                state = if (isMissing) DataState.NotFound else DataState.LoadingFailed
            }
            props.lastLoaded.content = (state as? DataState.Loaded)?.let { Kept(it, keptSeasons) }
        }

        return when (val state = state) {
            is DataState.Loaded -> {
                produceLoadedState(
                    response = state.response,
                    revision = state.revision,
                    keptSeasons = keptSeasons,
                    changes = changes,
                    props = props,
                    onReload = { reloads += 1 },
                    onNewFiles = {
                        hasNewFiles = true
                        reloads += 1
                    },
                    onMoveEpisodes = {
                        hasNewOrder = true
                        reloads += 1
                    },
                )
            }

            DataState.Loading -> {
                MediaScreenModel.Loading
            }

            DataState.NotFound -> {
                MediaScreenModel.NotFound
            }

            DataState.LoadingFailed -> {
                MediaScreenModel.LoadingFailed(onRetry)
            }
        }
    }

    @Composable
    private fun produceLoadedState(
        response: MediaLookupResponse,
        revision: Int,
        keptSeasons: KeptSeasons,
        changes: WatchedChanges,
        props: MediaScreenProps,
        onReload: () -> Unit,
        onNewFiles: () -> Unit,
        onMoveEpisodes: () -> Unit,
    ): MediaScreenModel.Loaded {
        val pending = changes.since(revision)
        val scope = rememberCoroutineScope()
        val permissions by remember { client.user.permissions.filterNotNull() }
            .collectAsState(emptySet())
        val hasManagePermission = remember(permissions) {
            client.user.hasPermission(Permission.ManageCollection)
        }
        var feedback by remember { mutableStateOf<CommandFeedback?>(null) }
        var isFindingSubtitles by remember { mutableStateOf(false) }
        var isPreparing by remember { mutableStateOf(false) }
        val userStates = remember(response, pending) { response.watchedStatesWith(pending) }
        var selectedFile by remember { mutableStateOf<MediaLinkId?>(null) }
        val play = remember(response, pending, selectedFile) {
            response.toPlayModel(selectedFile, pending.changedIds)
        }
        val episodeOrders = produceEpisodeOrders(
            client = client,
            showId = (response as? TvShowResponse)?.tvShow?.id?.takeIf { hasManagePermission },
            onMove = onMoveEpisodes,
            onFail = { feedback = CommandFeedback(it, level = FeedbackLevel.Error) },
        )
        val menuOptions = if (hasManagePermission) {
            val isVideo = play != null && (response is MovieResponse || response is EpisodeResponse)
            val findSubtitles = MenuOptionModel("Find subtitles", MenuOptionIcon.SUBTITLES) { isFindingSubtitles = true }.takeIf { isVideo }
            val changeOrder = episodeOrders.onOpen?.let { MenuOptionModel("Change episode order", MenuOptionIcon.EPISODE_ORDER, it) }
            produceViewMenuOptions() + listOfNotNull(findSubtitles, changeOrder) +
                produceManageMenuOptions(response, client, scope) { feedback = it } +
                MenuOptionModel("Create optimized versions", MenuOptionIcon.VERSIONS) { isPreparing = true }
        } else {
            produceViewMenuOptions()
        }
        val subtitleFinder = play
            ?.takeIf { isFindingSubtitles }
            ?.let { produceSubtitleFinder(client.subtitles, it.mediaLinkId) }
        var isStartingOver by remember { mutableStateOf(false) }
        val canMark = userStates.isNotEmpty()
        val onSetWatched = remember(changes) {
            { mediaId: MetadataId, isWatched: Boolean -> changes.submit(MediaCardAction.SetWatched(mediaId, isWatched)) }
        }

        /** Marking a title as what it already is only forgets its position. */
        fun startOver(
            mediaId: MetadataId,
            mediaLinkId: MediaLinkId,
        ) {
            if (isStartingOver) return
            isStartingOver = true
            scope.launch {
                try {
                    client.library.setWatched(mediaId, isWatched = userStates[mediaId]?.isWatched == true)
                    props.onPlay(mediaLinkId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    feedback = failedFeedback("Couldn't start over")
                } finally {
                    isStartingOver = false
                }
            }
        }

        val shuffle = rememberShufflePlayer(
            playlists = client.playlists,
            onPlay = { file, listId -> if (listId == null) props.onPlay(file) else props.onPlayFrom(file, listId) },
            onMessage = { feedback = CommandFeedback(it, level = FeedbackLevel.Error) },
        )
        val playableShow = (response as? TvShowResponse)?.takeIf { play != null }?.tvShow
        val markPreviousWatched = {
            changes.markPreviousWatched(props.mediaId) { isSaved ->
                feedback = if (isSaved) {
                    CommandFeedback("Earlier episodes marked as watched", level = FeedbackLevel.Success)
                } else {
                    failedFeedback("Couldn't mark earlier episodes as watched")
                }
            }
        }
        val details = remember(response) { response.toDetails() }
        var isChoosingPlaylist by remember { mutableStateOf(false) }
        val playlistPicker = producePlaylistPicker(
            playlists = client.playlists,
            mediaId = details.mediaId,
            isOpen = isChoosingPlaylist,
            onDismiss = { isChoosingPlaylist = false },
            onFeedback = { feedback = it },
        )
        val collections = response.collections
        var isChoosingCollection by remember { mutableStateOf(false) }
        val collectionPicker = produceCollectionPicker(
            client = client,
            mediaId = details.mediaId,
            isOpen = isChoosingCollection,
            onDismiss = { isChoosingCollection = false },
            onAdd = onReload,
            onFeedback = { feedback = it },
        )
        var problem by remember { mutableStateOf<ProblemTarget?>(null) }
        val seasons = remember(response) { (response as? TvShowResponse)?.seasons.orEmpty().inViewingOrder() }
        val episodeDownloads = when (response) {
            is SeasonResponse -> produceEpisodeDownloads(response.show.id)
            is TvShowResponse -> produceEpisodeDownloads(response.tvShow.id)
            else -> emptyMap()
        }
        val seasonEpisodes = produceSeasonEpisodes(
            client = client,
            seasons = seasons,
            upNextId = (response as? TvShowResponse)?.upNext?.episode?.seasonId,
            kept = keptSeasons,
            changes = changes,
            isMarking = pending.isNotEmpty(),
            downloads = episodeDownloads,
        )
        val status = if (props.hasStatus) {
            titleStatus.model(
                TitleStatusProps(
                    titleId = props.mediaId.value,
                    response = response,
                    season = seasonEpisodes?.let { keptSeasons.loaded[it.season.id]?.response },
                    canPlay = play != null,
                    lastLoaded = props.lastLoaded.at("status"),
                    knownRequest = props.storedTitle?.request,
                    onReload = onNewFiles,
                    onRequestSent = props.onRequestSent,
                ),
            )
        } else {
            null
        }
        // The list of releases stays open until the user closes it, also when nothing else can be chosen by then.
        var chosenRequestId by remember { mutableStateOf<Int?>(null) }
        val requestId = status?.request?.id?.takeIf { status.canChooseRelease }
        val management = produceManagement(client, onReload, onMoveFiles = onMoveEpisodes)
        return MediaScreenModel.Loaded(
            response = response,
            menuOptions = menuOptions,
            management = management,
            play = play,
            status = status,
            onChooseRelease = requestId?.let { { chosenRequestId = it } },
            releases = chosenRequestId?.let { id ->
                requestReleases.model(
                    RequestReleasesProps(
                        ids = setOf(id),
                        title = details.title,
                        onClose = { chosenRequestId = null },
                        onLateProblem = { feedback = CommandFeedback(it, level = FeedbackLevel.Error) },
                        onSetUpFileNames = props.onSetUpFileNames,
                    ),
                )
            },
            seasons = seasons,
            seasonEpisodes = seasonEpisodes,
            episodes = remember(response, userStates, episodeDownloads) {
                (response as? SeasonResponse)?.toEpisodeModels(userStates, episodeDownloads).orEmpty()
            },
            previousEpisode = (response as? EpisodeResponse)?.previousEpisode,
            nextEpisode = (response as? EpisodeResponse)?.nextEpisode,
            details = details,
            earlierPictures = props.storedTitle?.pictures,
            earlierRequest = props.storedTitle?.request,
            userStates = userStates,
            isWatched = userStates[details.mediaId]?.isWatched.takeIf { response.hasWatchedState(details.mediaId) },
            onSetWatched = if (canMark) onSetWatched else null,
            isInWatchlist = response.inWatchlist?.let { changes.watchlistSince(revision)[details.mediaId] ?: it },
            onSetInWatchlist = { changes.submit(MediaCardAction.SetInWatchlist(details.mediaId, it)) },
            download = produceDownloadAction(response, play?.mediaLinkId, props.onDownloadsClicked) { feedback = it },
            keepEpisodes = produceKeepEpisodes(response) { feedback = it },
            onAddToPlaylist = { isChoosingPlaylist = true },
            playlistPicker = playlistPicker,
            personalRating = response.personalRating?.let { changes.ratingsSince(revision)[details.mediaId] ?: it },
            onRate = { changes.submit(MediaCardAction.SetRating(details.mediaId, it)) },
            collections = collections.orEmpty(),
            onAddToCollection = if (hasManagePermission && collections != null) ({ isChoosingCollection = true }) else null,
            collectionPicker = collectionPicker,
            subtitleFinder = subtitleFinder,
            onSubtitleFinderClosed = { isFindingSubtitles = false },
            preparedVersions = producePreparedVersions(
                client = client,
                targets = remember(response) { response.preparedTargets() },
                isOpen = isPreparing,
                onDismiss = { isPreparing = false },
            ),
            episodeOrders = episodeOrders.model,
            follow = produceFollow(client, response, onFeedback = { feedback = it }),
            onReportProblem = {
                // The play button of a show and season is about one of their episodes.
                val file = play?.mediaLinkId?.takeIf { response is MovieResponse || response is EpisodeResponse }
                problem = ProblemTarget(details.mediaId, file)
            },
            problemForm = produceProblemForm(client, problem, onDismiss = { problem = null }),
            onStartOver = play?.takeIf { canMark }?.run { resumedId?.let { { startOver(it, mediaLinkId) } } },
            onPlayRandomEpisode = playableShow?.let { { shuffle.playOne(it.id) } },
            onShuffle = playableShow?.let { { shuffle.playAll(it.id) } },
            onMarkPreviousWatched = markPreviousWatched.takeIf { canMark && (response as? EpisodeResponse)?.previousEpisode != null },
            onSelectFile = { selectedFile = it },
            scenes = produceScenes(client, play?.mediaLinkId?.takeIf { response is MovieResponse }),
            shareUrl = client.core.serverUrl?.let { "$it/${Routes.Details(details.mediaId).path}" },
            feedback = feedback ?: management.feedback ?: changes.message?.let { failedFeedback(it.removeSuffix(".")) },
            onFeedbackShown = {
                when {
                    feedback != null -> feedback = null
                    management.feedback != null -> management.onFeedbackShown()
                    else -> changes.message = null
                }
            },
        )
    }

    @Composable
    private fun produceDownloadAction(
        response: MediaLookupResponse,
        mediaLinkId: MediaLinkId?,
        onOpenDownloads: () -> Unit,
        onFeedback: (CommandFeedback) -> Unit,
    ): DownloadActionModel? {
        val downloads = downloads ?: return null
        val title = remember(response) { response.toDownloadTitle() } ?: return null
        val labels = downloads.rememberLabels(mediaLinkId) { it.mediaLinkId == mediaLinkId }
        val scope = rememberCoroutineScope()
        var isStarting by remember(mediaLinkId) { mutableStateOf(false) }
        if (mediaLinkId == null) return null
        val download = (labels ?: return null)[mediaLinkId]
        if (download != null) {
            return DownloadActionModel(
                label = download.label,
                isStarted = true,
                isComplete = download.isComplete,
                onClick = onOpenDownloads,
            )
        }
        return DownloadActionModel(
            label = if (isStarting) "Saving" else SAVE_LABEL,
            isStarted = isStarting,
            isComplete = false,
            onClick = {
                if (!isStarting) {
                    isStarting = true
                    scope
                        .launchDownloadTask({ onFeedback(CommandFeedback("Couldn't save to this device", it, FeedbackLevel.Error)) }) {
                            downloads.start(mediaLinkId, title)
                        }.invokeOnCompletion { isStarting = false }
                }
            },
        )
    }

    @Composable
    private fun produceEpisodeDownloads(showId: MetadataId): Map<MediaLinkId, EpisodeDownloadModel> =
        downloads
            ?.rememberLabels(showId) {
                it.record.title.episode
                    ?.showId == showId
            }.orEmpty()

    /**
     * Only changes with what the page shows, unlike the progress of all downloads. Null until it is known.
     *
     * @param key identifies what is [selected][isSelected].
     */
    @Composable
    private fun Downloads.rememberLabels(
        key: Any?,
        isSelected: (DownloadItem) -> Boolean,
    ): Map<MediaLinkId, EpisodeDownloadModel>? {
        fun List<DownloadItem>.toLabels() =
            filter(isSelected).associate { it.mediaLinkId to EpisodeDownloadModel(it.actionLabel, it.status == DownloadStatus.Complete) }
        val initial = remember(this, key) { items.value?.toLabels() }
        val labels by remember(this, key) { items.map { it?.toLabels() }.distinctUntilChanged() }.collectAsState(initial)
        return labels
    }

    @Composable
    private fun produceKeepEpisodes(
        response: MediaLookupResponse,
        onFeedback: (CommandFeedback) -> Unit,
    ): KeepEpisodesModel? {
        val downloads = downloads ?: return null
        val show = (response as? TvShowResponse)?.tvShow ?: return null
        val shows by remember { downloads.keptShows }.collectAsState(emptyList())
        val scope = rememberCoroutineScope()
        return KeepEpisodesModel(
            count = shows.find { it.id == show.id }?.count ?: 0,
            onSelect = { count ->
                scope.launchDownloadTask({ onFeedback(CommandFeedback("Couldn't save to this device", it, FeedbackLevel.Error)) }) {
                    downloads.keepEpisodes(show.id, show.name, count)
                }
            },
        )
    }

    private fun failedFeedback(title: String) = CommandFeedback(title, "Check your connection and try again.", FeedbackLevel.Error)

    /** Seasons and shows without files have nothing to watch. */
    private fun MediaLookupResponse.hasWatchedState(mediaId: MetadataId): Boolean {
        val state = watchedStates[mediaId] ?: return false
        return this is MovieResponse || this is EpisodeResponse || state.unwatchedCount != null
    }

    @Composable
    fun produceViewMenuOptions(): List<MenuOptionModel> {
        return emptyList()
    }

    @Composable
    fun produceManageMenuOptions(
        response: MediaLookupResponse,
        client: AnyStreamClient,
        scope: CoroutineScope,
        onFeedback: (CommandFeedback) -> Unit,
    ): List<MenuOptionModel> {
        return listOfNotNull(
            refreshMenuOption(response, client, scope, onFeedback),
            MenuOptionModel(
                label = "Create preview thumbnails",
                icon = MenuOptionIcon.PREVIEW,
                onClick = {
                    scope.launch {
                        val videos = response.mediaLinks.filter { it.descriptor == Descriptor.VIDEO }
                        val started = videos.count { link ->
                            try {
                                client.library.generatePreview(link.id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                        }
                        onFeedback(previewFeedback(videos.size, started))
                    }
                },
            ),
        )
    }

    /**
     * "Refresh metadata" menu entry. Maps the loaded response to the
     * appropriate `(mediaId, mediaType, depth)` tuple for the server route:
     *
     * - Movie → `MetadataTarget.Movie`, `SELF_ONLY`.
     * - TV show → `MetadataTarget.Show`, `SELF_AND_DESCENDANTS` (refreshes
     *   the show, every season, and every episode in one pass).
     * - Season → `MetadataTarget.Season`, `SELF_AND_DESCENDANTS` (season +
     *   its episodes).
     * - Episode → translated to a season refresh, since refreshing a single
     *   episode in isolation is rarely useful and the wire provider returns
     *   the whole show tree on every fetch anyway.
     */
    private fun refreshMenuOption(
        response: MediaLookupResponse,
        client: AnyStreamClient,
        scope: CoroutineScope,
        onFeedback: (CommandFeedback) -> Unit,
    ): MenuOptionModel? {
        val (mediaId, depth) = when (response) {
            is MovieResponse -> response.movie.id to RefreshDepth.SELF_ONLY

            is TvShowResponse -> response.tvShow.id to RefreshDepth.SELF_AND_DESCENDANTS

            is SeasonResponse -> response.season.id to RefreshDepth.SELF_AND_DESCENDANTS

            // Episode → refresh the parent season instead.
            is EpisodeResponse -> response.episode.seasonId to RefreshDepth.SELF_AND_DESCENDANTS
        }
        return MenuOptionModel(
            label = "Refresh metadata",
            icon = MenuOptionIcon.REFRESH,
            onClick = {
                scope.launch {
                    val result = try {
                        commandFeedback(CommandAction.RefreshMetadata, listOf(client.library.refreshMetadata(mediaId, depth)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        commandFeedback(CommandAction.RefreshMetadata, emptyList(), failedRequests = 1)
                    }
                    onFeedback(result)
                }
            },
        )
    }
}
