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

import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import platform.Foundation.*
import platform.MediaPlayer.*
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIImage
import platform.darwin.NSObjectProtocol
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Like the buttons of the player. */
private const val SKIP_SECONDS = 10

/** The system controls exist once, and two players can exist for a moment. */
private var activeSystem: AvPlayerSystem? = null

/** Connects the player with the sound of other apps, headphones, the lock screen and the Control Center. */
internal class AvPlayerSystem(
    private val handle: AvPlayerHandle,
    private val scope: CoroutineScope,
) {
    private val interruptions = InterruptionHandler()
    private val nowPlaying = MutableStateFlow<PlayerHandle.NowPlaying?>(null)
    private val artwork = MutableStateFlow<MPMediaItemArtwork?>(null)

    private val commandCenter = MPRemoteCommandCenter.sharedCommandCenter()
    private val commandTargets = mutableListOf<Pair<MPRemoteCommand, Any?>>()
    private val observers = mutableListOf<NSObjectProtocol>()

    // AirPlay continues on the other device.
    private val canPlay: Boolean
        get() = handle.player.externalPlaybackActive ||
            UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateBackground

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
        observe(UIApplicationDidEnterBackgroundNotification) {
            interruptions.cancel()
            if (!canPlay) handle.pause()
        }
        addCommands()
        showNowPlaying()
    }

    private fun observe(
        name: String?,
        onNotification: (Map<Any?, *>) -> Unit,
    ) {
        observers += NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue) {
            onNotification(it?.userInfo.orEmpty())
        }
    }

    private fun onInterruption(info: Map<Any?, *>) {
        val type = (info[AVAudioSessionInterruptionTypeKey] as? NSNumber)?.unsignedLongValue ?: return
        val options = (info[AVAudioSessionInterruptionOptionKey] as? NSNumber)?.unsignedLongValue ?: 0uL
        when (interruptions.onInterruption(type, options, isPlaying)) {
            true -> if (canPlay) handle.play()
            false -> handle.pause()
            null -> Unit
        }
    }

    private fun addCommands() {
        addCommand(commandCenter.playCommand) { play() }
        addCommand(commandCenter.pauseCommand) { handle.pause() }
        addCommand(commandCenter.togglePlayPauseCommand) {
            if (isPlaying) handle.pause() else play()
        }
        commandCenter.skipForwardCommand.preferredIntervals = listOf(SKIP_SECONDS)
        commandCenter.skipBackwardCommand.preferredIntervals = listOf(SKIP_SECONDS)
        addCommand(commandCenter.skipForwardCommand) { handle.skipForward() }
        addCommand(commandCenter.skipBackwardCommand) { handle.skipBackward() }
        addCommand(commandCenter.changePlaybackPositionCommand) { event ->
            if (event is MPChangePlaybackPositionCommandEvent) handle.seekByUser(event.positionTime.seconds)
        }
        addCommand(commandCenter.nextTrackCommand) { nowPlaying.value?.onNext?.invoke() }
        addCommand(commandCenter.previousTrackCommand) { nowPlaying.value?.onPrevious?.invoke() }
    }

    private fun addCommand(
        command: MPRemoteCommand,
        onCommand: (MPRemoteCommandEvent?) -> Unit,
    ) {
        val target = command.addTargetWithHandler { event ->
            scope.launch { if (activeSystem === this@AvPlayerSystem && canPlay) onCommand(event) }
            MPRemoteCommandHandlerStatusSuccess
        }
        commandTargets += command to target
    }

    private fun play() {
        if (handle.stateFlow.value == PlayerHandle.State.ENDED) handle.seekByUser(ZERO)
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
                artwork.value = url?.let { loadArtwork(it) }
            }
        }
    }

    /** Has to be called after every seek, the system counts on from there while it plays. */
    fun updatePosition() {
        if (activeSystem !== this) return
        val media = nowPlaying.value
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = media?.let {
            val isAdvancing = handle.playWhenReadyFlow.value && handle.stateFlow.value == PlayerHandle.State.READY
            buildMap {
                put(MPNowPlayingInfoPropertyMediaType, MPNowPlayingInfoMediaTypeVideo)
                put(MPMediaItemPropertyTitle, media.title)
                put(MPNowPlayingInfoPropertyElapsedPlaybackTime, handle.progressFlow.value.toDouble(SECONDS))
                put(MPNowPlayingInfoPropertyPlaybackRate, if (isAdvancing) 1.0 else 0.0)
                val duration = handle.durationFlow.value
                if (duration > ZERO) put(MPMediaItemPropertyPlaybackDuration, duration.toDouble(SECONDS))
                media.subtitle?.let { put(MPMediaItemPropertyArtist, it) }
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
        val isActive = session.setCategory(AVAudioSessionCategoryPlayback, AVAudioSessionModeMoviePlayback, 0uL, null) &&
            session.setActive(true, null)
        // Such as during a call
        if (!isActive) println("[player] the sound can't be used")
    }

    fun release() {
        observers.forEach(NSNotificationCenter.defaultCenter::removeObserver)
        commandTargets.forEach { (command, target) -> command.removeTarget(target) }
        if (activeSystem !== this) return
        activeSystem = null
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
        // Music that was playing before continues.
        AVAudioSession.sharedInstance().setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, null)
    }
}

/** The controls work without a picture. */
private suspend fun loadArtwork(url: String): MPMediaItemArtwork? {
    val address = NSURL.URLWithString(url) ?: return null
    val image = suspendCancellableCoroutine<UIImage?> { continuation ->
        val task = NSURLSession.sharedSession.dataTaskWithURL(address) { data, _, _ ->
            continuation.resume(data?.let { UIImage.imageWithData(it) })
        }
        continuation.invokeOnCancellation { task.cancel() }
        task.resume()
    } ?: return null
    return MPMediaItemArtwork(boundsSize = image.size) { image }
}
