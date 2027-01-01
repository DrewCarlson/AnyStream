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
package anystream.ui.video

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import anystream.models.MediaItem
import anystream.models.MediaLinkId
import anystream.models.api.CinemaVideo
import anystream.presentation.media.MediaCardModel
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.SleepTimer
import anystream.presentation.player.StillWatching
import anystream.presentation.player.UpNextOffer
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Then the next title starts as it was known before. */
private val RELOAD_TIMEOUT = 5.seconds

/** Everything is unknown until it is loaded, or can't be. */
internal data class PlayedMedia(
    val item: MediaItem? = null,
    val episodes: AdjacentEpisodes = AdjacentEpisodes(),
    val isBonusFile: Boolean = false,
)

/**
 * Hold [PlayerHandle]s in a [ViewModel] to bind them to
 * the current route, managing cleanup and config changes.
 *
 * It also decides what is played next while the app isn't visible, as nothing is composed then.
 *
 * @param findContinueWatching what the user can choose from after this media.
 * @param onSleep before the player pauses because the user is probably asleep.
 * @param connect lets other devices control the player, as long as it exists.
 * @param findCinemaVideos what plays before a movie.
 * @param channels where the next program comes from when a channel is played, null for everything else.
 * @param reloadEpisodes what is around the media now, null when that doesn't change while it is playing.
 */
internal class PlayerViewModel(
    val playerHandle: PlayerHandle,
    private val loadMedia: (MediaLinkId) -> Flow<PlayedMedia>,
    private val findArtworkUrl: (MediaItem) -> String?,
    private val findContinueWatching: suspend (MediaItem?) -> List<MediaCardModel> = { emptyList() },
    private val reloadEpisodes: (suspend (MediaLinkId, PlayedMedia) -> AdjacentEpisodes)? = null,
    val stillWatching: StillWatching = StillWatching(),
    private val onSleep: () -> Unit = {},
    connect: suspend (PlayerViewModel) -> Unit = {},
    findCinemaVideos: (suspend (MediaLinkId) -> List<CinemaVideo>)? = null,
    channels: ChannelSource? = null,
) : ViewModel() {
    val intro = CinemaIntro(viewModelScope, playerHandle, findCinemaVideos)
    val sleepTimer = SleepTimer(viewModelScope, ::sleep)

    var media by mutableStateOf(PlayedMedia())
        private set

    /** Empty until it is needed. */
    var continueWatching by mutableStateOf(emptyList<MediaCardModel>())
        private set

    var nextOffer by mutableStateOf(UpNextOffer())
        private set

    /** Tells the navigation which episode has started. */
    var onPlayEpisode: (MediaLinkId) -> Unit = {}
    var onClose: () -> Unit = {}

    private var mediaLinkId: MediaLinkId? = null
    private var mediaJob: Job? = null
    private var reloadJob: Job? = null
    private var continueWatchingJob: Job? = null

    /** Whether it is known what follows, as far as it can be. */
    private var isLoaded = false

    /** Whether the episodes were loaded again since the end. */
    private var isReloadedAtEnd = false

    /** Not when the user moved a paused video there. */
    private var hasPlayedToEnd = false
    private var isClosed = false

    /** Decides what follows instead of the episodes, null when no channel is played. */
    val channel: ChannelPlayer? = channels?.let { source ->
        ChannelPlayer(
            scope = viewModelScope,
            playerHandle = playerHandle,
            source = source,
            stillWatching = stillWatching,
            sleep = ::sleep,
            onLoad = { mediaLinkId ->
                begin(mediaLinkId)
                loadDetails(mediaLinkId)
            },
            onClose = { onClose() },
        )
    }

    init {
        combine(
            playerHandle.stateFlow,
            playerHandle.mediaLinkIdFlow,
            playerHandle.isInBackground,
            playerHandle.isInPictureInPicture,
            sleepTimer.state,
        ) { _, _, _, _, _ -> }
            .onEach {
                if (hasEnded()) onEnded() else hasPlayedToEnd = false
                channel?.update()
            }.launchIn(viewModelScope)
        playerHandle.playWhenReadyFlow
            .drop(1)
            .onEach(::onPlayingChanged)
            .launchIn(viewModelScope)
        playerHandle.userSeeks
            // Intros can be skipped without the user.
            .onEach { position -> if (playerHandle.markersFlow.value.none { it.end == position }) stillWatching.onInput() }
            .launchIn(viewModelScope)
        // Again at the end, as there can be more by then.
        combine(snapshotFlow { nextOffer.isVisible }, playerHandle.stateFlow) { isOffered, state ->
            isOffered to (state == PlayerHandle.State.ENDED)
        }.distinctUntilChanged()
            .onEach { (isOffered) -> if (isOffered) reload() }
            .launchIn(viewModelScope)
        snapshotFlow { nextOffer.isVisible }
            .onEach { if (it) loadContinueWatching() }
            .launchIn(viewModelScope)
        // At the end nothing is left to watch instead of the next episode.
        snapshotFlow { nextOffer.isDismissed }
            .onEach { if (it && hasEnded()) onEnded() }
            .launchIn(viewModelScope)
        viewModelScope.launch { connect(this@PlayerViewModel) }
    }

    private fun loadContinueWatching() {
        continueWatchingJob?.cancel()
        continueWatchingJob = viewModelScope.launch { continueWatching = findContinueWatching(media.item) }
    }

    /** The player reports the end of the previous episode until the next one is loading. */
    private fun hasEnded(): Boolean =
        playerHandle.stateFlow.value == PlayerHandle.State.ENDED &&
            playerHandle.mediaLinkIdFlow.value == mediaLinkId &&
            channel?.isLoaded != false

    private fun onEnded() {
        if (playerHandle.playWhenReadyFlow.value) hasPlayedToEnd = true
        sleepTimer.onEnded()
        if (channel != null) return
        if (hasPlayedToEnd && nextOffer.closesAtEnd(hasNext = media.episodes.next != null)) return closeAtEnd()
        if (!playerHandle.playWhenReadyFlow.value || nextOffer.isDismissed) return
        if (stillWatching.isUnsure) nextOffer.ask()
        val isInBackground = playerHandle.isInBackground.value
        if (nextOffer.isAsking) {
            // The question can't be seen there.
            if (isInBackground || playerHandle.isInPictureInPicture.value) sleep()
            return
        }
        // Otherwise the user sees the offer and can object.
        if (!isInBackground) return
        if (reloadEpisodes != null && !isReloadedAtEnd) return reload()
        media.episodes.next?.let { startNextEpisode(it.mediaLinkId) }
    }

    private fun closeAtEnd() {
        val isDecided = nextOffer.isDismissed || nextOffer.isBonusFile
        when {
            isClosed || (!isLoaded && !isDecided) -> {}

            reloadEpisodes != null && !isReloadedAtEnd && !isDecided -> {
                reload()
            }

            else -> {
                isClosed = true
                onClose()
            }
        }
    }

    private fun sleep() {
        onSleep()
        channel?.onAsleep()
        playerHandle.pause()
    }

    /** By the user, also with the buttons of the system. */
    private fun onPlayingChanged(isPlaying: Boolean) {
        stillWatching.onInput()
        channel?.update()
        if (isPlaying && nextOffer.isAsking) media.episodes.next?.let { playEpisode(it.mediaLinkId) }
    }

    private fun reload() {
        val reloadEpisodes = reloadEpisodes ?: return
        val mediaLinkId = mediaLinkId ?: return
        if (reloadJob?.isActive == true) return
        reloadJob = viewModelScope.launch {
            val episodes = withTimeoutOrNull(RELOAD_TIMEOUT) { reloadEpisodes(mediaLinkId, media) }
            isReloadedAtEnd = hasEnded()
            show(media.copy(episodes = episodes ?: media.episodes))
        }
    }

    /**
     * @param startAt where to start instead of the last position.
     * @param handover where another player has stopped.
     */
    fun load(
        mediaLinkId: MediaLinkId,
        startAt: Duration? = null,
        handover: HandoverPosition? = null,
    ) {
        if (mediaLinkId == this.mediaLinkId) return
        begin(mediaLinkId)
        intro.start(mediaLinkId, startAt = handover?.position ?: startAt)
        if (handover?.isPlaying == false) {
            viewModelScope.launch {
                playerHandle.mediaLinkIdFlow.first { it == mediaLinkId }
                playerHandle.pause()
            }
        }
        loadDetails(mediaLinkId)
    }

    private fun begin(mediaLinkId: MediaLinkId) {
        this.mediaLinkId = mediaLinkId
        nextOffer = UpNextOffer()
        reloadJob?.cancel()
        continueWatchingJob?.cancel()
        continueWatching = emptyList()
        isLoaded = false
        isReloadedAtEnd = false
        hasPlayedToEnd = false
        isClosed = false
        show(PlayedMedia())
    }

    private fun loadDetails(mediaLinkId: MediaLinkId) {
        mediaJob?.cancel()
        mediaJob = viewModelScope.launch {
            loadMedia(mediaLinkId).collect(::show)
            isLoaded = true
            if (hasEnded()) onEnded()
        }
    }

    /** Doesn't wait for the navigation, which only changes what is played while the app is visible. */
    fun playEpisode(mediaLinkId: MediaLinkId) {
        stillWatching.onInput()
        open(mediaLinkId)
    }

    /** Like [playEpisode], but without the user. */
    fun startNextEpisode(mediaLinkId: MediaLinkId) {
        stillWatching.onAutomaticStart()
        open(mediaLinkId)
    }

    private fun open(mediaLinkId: MediaLinkId) {
        load(mediaLinkId)
        onPlayEpisode(mediaLinkId)
    }

    private fun show(media: PlayedMedia) {
        // What follows on a channel has nothing to do with the episode.
        val episodes = if (channel == null) media.episodes else AdjacentEpisodes()
        this.media = media.copy(episodes = episodes)
        nextOffer.isBonusFile = channel != null || media.isBonusFile
        val nowPlaying = media.item?.let { item ->
            PlayerHandle.NowPlaying(
                title = item.subtitle2 ?: item.contentTitle,
                subtitle = item.contentTitle.takeIf { item.subtitle2 != null },
                artworkUrl = findArtworkUrl(item),
                album = item.subtitle1,
                onPrevious = episodes.previous?.let { { playEpisode(it.mediaLinkId) } },
                onNext = episodes.next?.let { { playEpisode(it.mediaLinkId) } },
                onPlayAtEnd = channel?.let { it::goLive },
            )
        }
        playerHandle.setNowPlaying(nowPlaying)
        // The video can be shorter than it took to load this.
        if (hasEnded()) onEnded()
    }

    override fun onCleared() {
        playerHandle.dispose()
    }
}

internal val MediaItem.subtitles: List<String> get() = listOfNotNull(subtitle1, subtitle2)
