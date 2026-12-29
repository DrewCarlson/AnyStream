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

import anystream.client.LeaveAction
import anystream.presentation.player.PLAYBACK_SPEEDS
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFAudio.*
import platform.AVFoundation.externalPlaybackActive
import platform.AVKit.AVPictureInPictureController
import platform.AVKit.AVPictureInPictureControllerDelegateProtocol
import platform.Foundation.*
import platform.MediaPlayer.*
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIImage
import platform.darwin.NSObject
import platform.darwin.NSObjectProtocol
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Like the buttons of the player. */
private const val SKIP_SECONDS = 10
private const val BOOK_SKIP_SECONDS = 30

/** The system controls exist once, and two players can exist for a moment. */
private var activeSystem: AvPlayerSystem? = null

/** Connects the player with the sound of other apps, headphones, the lock screen and the Control Center. */
internal class AvPlayerSystem(
    private val handle: AvPlayerHandle,
    private val scope: CoroutineScope,
    private val findImageHeaders: (url: String) -> Map<String, String>,
) {
    private val interruptions = InterruptionHandler()
    private val nowPlaying = MutableStateFlow<PlayerHandle.NowPlaying?>(null)
    private val artwork = MutableStateFlow<MPMediaItemArtwork?>(null)

    private val commandCenter = MPRemoteCommandCenter.sharedCommandCenter()
    private val commandTargets = mutableListOf<Pair<MPRemoteCommand, Any?>>()
    private val observers = mutableListOf<NSObjectProtocol>()

    private val isAppVisible: Boolean
        get() = UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground

    // AirPlay continues on the other device.
    private val canPlay: Boolean get() = handle.player.externalPlaybackActive || handle.isInBackground.value || isAppVisible

    // Only keeps a weak reference.
    private val pictureInPictureDelegate = PictureInPictureDelegate(::onSmallWindow)
    private val pictureInPicture = handle.leaveAction
        .takeIf { it == LeaveAction.PICTURE_IN_PICTURE }
        ?.let { AVPictureInPictureController(playerLayer = handle.playerLayer) }
        ?.apply {
            delegate = pictureInPictureDelegate
            canStartPictureInPictureAutomaticallyFromInline = true
        }

    private var loadingTask = UIBackgroundTaskInvalid

    /** At the end [PlayerHandle.playWhenReadyFlow] is still true. */
    private val isPlaying: Boolean
        get() = handle.playWhenReadyFlow.value && handle.stateFlow.value != PlayerHandle.State.ENDED

    init {
        activeSystem = this
        observe(AVAudioSessionInterruptionNotification, ::onInterruption)
        observe(AVAudioSessionRouteChangeNotification) { info ->
            val reason = (info[AVAudioSessionRouteChangeReasonKey] as? NSNumber)?.unsignedLongValue
            // Headphones were disconnected.
            if (reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) handle.pause()
        }
        observe(AVAudioSessionMediaServicesWereResetNotification) { handle.replacePlayer() }
        observe(UIApplicationDidEnterBackgroundNotification) {
            handle.isAppVisible.value = false
            leave()
        }
        observe(UIApplicationWillEnterForegroundNotification) {
            handle.isAppVisible.value = true
            handle.isInBackground.value = false
            handle.playerLayer.player = handle.player
            pictureInPicture?.stopPictureInPicture()
        }
        keepLoading()
        addCommands()
        showNowPlaying()
    }

    /** Nobody sees the player anymore, except in the small window. */
    private fun leave() {
        val continues = handle.leaveAction == LeaveAction.SOUND || handle.isInPictureInPicture.value
        handle.isInBackground.value = continues
        // The system pauses players that show a picture.
        if (handle.leaveAction == LeaveAction.SOUND) handle.playerLayer.player = null
        if (!continues) cancelResume()
        if (!canPlay) handle.pause()
    }

    private fun onSmallWindow(isOpen: Boolean) {
        handle.isInPictureInPicture.value = isOpen
        if (isAppVisible) return
        leave()
        // It opens only for a playing video, but that can be after it was paused for leaving the app.
        if (isOpen) handle.play()
    }

    private fun keepLoading() {
        handle.isLoadingInBackground
            .onEach { isLoading ->
                endLoadingTask()
                if (isLoading) {
                    loadingTask = UIApplication.sharedApplication.beginBackgroundTaskWithExpirationHandler(::endLoadingTask)
                }
            }.launchIn(scope)
    }

    private fun endLoadingTask() {
        if (loadingTask == UIBackgroundTaskInvalid) return
        UIApplication.sharedApplication.endBackgroundTask(loadingTask)
        loadingTask = UIBackgroundTaskInvalid
    }

    private fun observe(
        name: String?,
        onNotification: (Map<Any?, *>) -> Unit,
    ) {
        observers += NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue) {
            onNotification(it?.userInfo.orEmpty())
        }
    }

    /** Paused for another reason, so it doesn't continue by itself when an interruption ends. */
    fun cancelResume() = interruptions.cancel()

    private fun onInterruption(info: Map<Any?, *>) {
        val type = (info[AVAudioSessionInterruptionTypeKey] as? NSNumber)?.unsignedLongValue ?: return
        val options = (info[AVAudioSessionInterruptionOptionKey] as? NSNumber)?.unsignedLongValue ?: 0uL
        when (interruptions.onInterruption(type, options, isPlaying)) {
            true -> if (canPlay) handle.play()
            false -> handle.pauseForInterruption()
            null -> Unit
        }
    }

    private fun addCommands() {
        // Another player can have been there before.
        commandCenter.changePlaybackRateCommand.enabled = handle.isBook
        addCommand(commandCenter.playCommand) { play() }
        addCommand(commandCenter.pauseCommand) { handle.pause() }
        addCommand(commandCenter.togglePlayPauseCommand) {
            if (isPlaying) handle.pause() else play()
        }
        // They would replace the buttons for the next and previous track.
        if (!handle.isMusic) {
            commandCenter.skipForwardCommand.preferredIntervals = listOf(SKIP_SECONDS)
            commandCenter.skipBackwardCommand.preferredIntervals = listOf(SKIP_SECONDS)
            addCommand(commandCenter.skipForwardCommand) { handle.skipForward() }
            addCommand(commandCenter.skipBackwardCommand) { handle.skipBackward() }
        } else if (handle.isBook) {
            commandCenter.skipForwardCommand.preferredIntervals = listOf(BOOK_SKIP_SECONDS)
            commandCenter.skipBackwardCommand.preferredIntervals = listOf(BOOK_SKIP_SECONDS)
            // The target can be in another file.
            addCommand(commandCenter.skipForwardCommand, { nowPlaying.value?.onNext }) { nowPlaying.value?.onNext?.invoke() }
            addCommand(commandCenter.skipBackwardCommand, { nowPlaying.value?.onPrevious }) { nowPlaying.value?.onPrevious?.invoke() }
            commandCenter.changePlaybackRateCommand.supportedPlaybackRates = PLAYBACK_SPEEDS.map { (speed) -> speed }
            addCommand(commandCenter.changePlaybackRateCommand, { nowPlaying.value?.onSpeed }) { event ->
                if (event is MPChangePlaybackRateCommandEvent) nowPlaying.value?.onSpeed?.invoke(event.playbackRate)
            }
        }
        addCommand(commandCenter.changePlaybackPositionCommand, { handle.durationFlow.value.takeIf { it > ZERO } }) { event ->
            if (event is MPChangePlaybackPositionCommandEvent) handle.seekByUser(event.positionTime.seconds)
        }
        addCommand(commandCenter.nextTrackCommand, { nowPlaying.value?.onNext }) { nowPlaying.value?.onNext?.invoke() }
        addCommand(commandCenter.previousTrackCommand, { nowPlaying.value?.onPrevious }) { nowPlaying.value?.onPrevious?.invoke() }
    }

    /** @param target what [onCommand] needs, null when there is nothing to do. */
    private fun addCommand(
        command: MPRemoteCommand,
        target: () -> Any? = { Unit },
        onCommand: (MPRemoteCommandEvent?) -> Unit,
    ) {
        commandTargets += command to command.addTargetWithHandler { event ->
            val status = findCommandStatus(
                canPlay = activeSystem === this && canPlay,
                hasMedia = handle.mediaLinkIdFlow.value != null,
                hasTarget = target() != null,
            )
            if (status == MPRemoteCommandHandlerStatusSuccess) {
                scope.launch { if (activeSystem === this@AvPlayerSystem && canPlay) onCommand(event) }
            }
            status
        }
    }

    private fun play() {
        if (handle.stateFlow.value == PlayerHandle.State.ENDED) {
            nowPlaying.value?.onPlayAtEnd?.let { return it() }
            handle.seekByUser(ZERO)
        }
        // There is nothing in the player that could start.
        if (handle.stateFlow.value == PlayerHandle.State.ERROR) return handle.retry()
        handle.play()
    }

    private fun showNowPlaying() {
        combine(
            nowPlaying,
            artwork,
            handle.durationFlow,
            handle.playWhenReadyFlow,
            handle.stateFlow,
        ) { _, _, _, _, _ -> updatePosition() }
            .launchIn(scope)
        nowPlaying
            .onEach {
                if (activeSystem !== this) return@onEach
                commandCenter.nextTrackCommand.enabled = it?.onNext != null
                commandCenter.previousTrackCommand.enabled = it?.onPrevious != null
            }.launchIn(scope)
        scope.launch {
            nowPlaying.map { it?.artworkUrl }.distinctUntilChanged().collectLatest { url ->
                artwork.value = null
                artwork.value = url?.let { loadArtwork(it, findImageHeaders(it)) }
            }
        }
    }

    /** Has to be called after every seek, the system counts on from there while it plays. */
    fun updatePosition() {
        if (activeSystem !== this) return
        val media = nowPlaying.value
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = media?.let {
            val isAdvancing = handle.playWhenReadyFlow.value && handle.stateFlow.value == PlayerHandle.State.READY
            val mediaType = if (handle.isMusic) MPNowPlayingInfoMediaTypeAudio else MPNowPlayingInfoMediaTypeVideo
            buildMap {
                put(MPNowPlayingInfoPropertyMediaType, mediaType)
                put(MPMediaItemPropertyTitle, media.title)
                put(MPNowPlayingInfoPropertyElapsedPlaybackTime, handle.progressFlow.value.toDouble(SECONDS))
                put(MPNowPlayingInfoPropertyPlaybackRate, if (isAdvancing) handle.speedFlow.value.toDouble() else 0.0)
                put(MPNowPlayingInfoPropertyDefaultPlaybackRate, handle.speedFlow.value.toDouble())
                val duration = handle.durationFlow.value
                if (duration > ZERO) put(MPMediaItemPropertyPlaybackDuration, duration.toDouble(SECONDS))
                media.subtitle?.let { put(MPMediaItemPropertyArtist, it) }
                media.album?.let { put(MPMediaItemPropertyAlbumTitle, it) }
                media.queueIndex?.let { put(MPNowPlayingInfoPropertyPlaybackQueueIndex, it) }
                media.queueSize?.let { put(MPNowPlayingInfoPropertyPlaybackQueueCount, it) }
                artwork.value?.let { put(MPMediaItemPropertyArtwork, it) }
            }
        }
    }

    fun setNowPlaying(nowPlaying: PlayerHandle.NowPlaying?) {
        this.nowPlaying.value = nowPlaying
    }

    /** Has to be called before the player starts, it pauses other apps. */
    fun activateAudio() {
        val session = AVAudioSession.sharedInstance()
        val mode = when {
            handle.isBook -> AVAudioSessionModeSpokenAudio
            handle.isMusic -> AVAudioSessionModeDefault
            else -> AVAudioSessionModeMoviePlayback
        }
        // Other devices then play it by themselves, while this one keeps its own sounds.
        val policy = if (handle.isMusic) AVAudioSessionRouteSharingPolicyLongFormAudio else AVAudioSessionRouteSharingPolicyLongFormVideo
        val hasCategory = session.setCategory(AVAudioSessionCategoryPlayback, mode, policy, 0uL, null) ||
            session.setCategory(AVAudioSessionCategoryPlayback, mode, 0uL, null)
        val isActive = hasCategory && session.setActive(true, null)
        // Such as during a call
        if (!isActive) println("[player] the sound can't be used")
    }

    fun release() {
        pictureInPicture?.stopPictureInPicture()
        endLoadingTask()
        observers.forEach(NSNotificationCenter.defaultCenter::removeObserver)
        commandTargets.forEach { (command, target) -> command.removeTarget(target) }
        if (activeSystem !== this) return
        activeSystem = null
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
        // Music that was playing before continues.
        AVAudioSession.sharedInstance().setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, null)
    }
}

/** The system can show that nothing happened. */
internal fun findCommandStatus(
    canPlay: Boolean,
    hasMedia: Boolean,
    hasTarget: Boolean,
): MPRemoteCommandHandlerStatus =
    when {
        !canPlay -> MPRemoteCommandHandlerStatusCommandFailed
        !hasMedia -> MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
        !hasTarget -> MPRemoteCommandHandlerStatusNoSuchContent
        else -> MPRemoteCommandHandlerStatusSuccess
    }

private class PictureInPictureDelegate(
    private val onChange: (isOpen: Boolean) -> Unit,
) : NSObject(),
    AVPictureInPictureControllerDelegateProtocol {
    override fun pictureInPictureControllerWillStartPictureInPicture(pictureInPictureController: AVPictureInPictureController) =
        onChange(true)

    @ObjCSignatureOverride
    override fun pictureInPictureController(
        pictureInPictureController: AVPictureInPictureController,
        failedToStartPictureInPictureWithError: NSError,
    ) {
        println("[player] the small window can't be opened: $failedToStartPictureInPictureWithError")
        onChange(false)
    }

    override fun pictureInPictureControllerDidStopPictureInPicture(pictureInPictureController: AVPictureInPictureController) =
        onChange(false)

    /** The player is still on the screen of the app. */
    @ObjCSignatureOverride
    override fun pictureInPictureController(
        pictureInPictureController: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler: (Boolean) -> Unit,
    ) = restoreUserInterfaceForPictureInPictureStopWithCompletionHandler(true)
}

/** The controls work without a picture. */
private suspend fun loadArtwork(
    url: String,
    headers: Map<String, String>,
): MPMediaItemArtwork? {
    val request = NSMutableURLRequest(NSURL.URLWithString(url) ?: return null)
    headers.forEach { (name, value) -> request.setValue(value, forHTTPHeaderField = name) }
    val image = suspendCancellableCoroutine<UIImage?> { continuation ->
        val task = NSURLSession.sharedSession.dataTaskWithRequest(request) { data, _, _ ->
            continuation.resume(data?.let { UIImage.imageWithData(it) })
        }
        continuation.invokeOnCancellation { task.cancel() }
        task.resume()
    } ?: return null
    return MPMediaItemArtwork(boundsSize = image.size) { image }
}
