/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.client.together

import anystream.client.PlayerTracks
import anystream.models.MediaLinkId
import anystream.models.api.DeviceRequest
import anystream.models.api.PlayerCommand
import anystream.models.api.RemotePlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val UPDATE_INTERVAL = 250.milliseconds

/** What others show moves on by itself, this corrects it. */
private const val POSITION_INTERVAL_MS = 10_000L
private val POSITION_JUMP = 2.seconds
private const val VOLUME_STEP = 0.01f

/** Then the player is somewhere else than where another device wanted it. */
private val START_TOLERANCE = 1.seconds

/** A player that can be controlled by other devices, all functions are called in the context of [connectPlayer]. */
interface ConnectedPlayer {
    /** What the other values belong to. */
    val mediaLinkId: MediaLinkId?

    /** For the user, null until it is known. */
    val title: String?
    val subtitle: String?
    val tracks: PlayerTracks.State

    /** From 0 to 1, null when it can't be changed. */
    val volume: Float?

    /** What the user has chosen, 1 is normal. */
    val speed: Float

    /** Of the playback session, null until it has started. */
    val sessionToken: String?

    /** Every change of [PlayerReading.isPlaying]. */
    val playingChanges: Flow<Boolean>

    /** Where the user goes to, not for [seekTo]. */
    val userSeeks: Flow<Duration>

    fun read(): PlayerReading

    fun play()

    fun pause()

    fun stop()

    fun seekTo(position: Duration)

    /** Like the user would do it. */
    fun seekByUser(position: Duration)

    fun setSpeed(speed: Float)

    /** Changes the speed a little without telling the user, 1 ends it. */
    fun adjustSpeed(factor: Float)

    fun selectAudio(index: Int)

    fun selectSubtitles(id: String?)

    fun setVolume(volume: Float)
}

/**
 * Tells the other devices what [player] does, does what they want, and keeps it together with the group of the user.
 * Runs until it is cancelled, closing the player also leaves the group.
 */
suspend fun TogetherClient.connectPlayer(player: ConnectedPlayer) =
    attachPlayer {
        coroutineScope { PlayerConnection(this@connectPlayer, player).run(this) }
    }

private class PlayerConnection(
    private val client: TogetherClient,
    private val player: ConnectedPlayer,
) {
    private var sync = GroupSync()

    /** What [sync] belongs to. */
    private var synced: Pair<String, MediaLinkId>? = null
    private var isSpeedAdjusted = false

    private var sent: RemotePlayer? = null
    private var sentAt = 0L

    suspend fun run(scope: CoroutineScope) {
        scope.launch { client.commands.collect(::execute) }
        scope.launch { player.userSeeks.collect(::onUserSeek) }
        scope.launch { player.playingChanges.collect(::onPlayingChanged) }
        scope.launch {
            // The server doesn't know anything of what was sent before a new connection.
            client.isConnected.collect { if (!it) sent = null }
        }
        scope.launch { client.startRequest.filterNotNull().collectLatest(::applyStart) }
        var lastMediaLinkId = player.mediaLinkId
        while (true) {
            val mediaLinkId = player.mediaLinkId
            if (mediaLinkId != lastMediaLinkId) {
                lastMediaLinkId = mediaLinkId
                if (mediaLinkId != null) onOpened(mediaLinkId)
            }
            followGroup()
            publish()
            delay(UPDATE_INTERVAL)
        }
    }

    /** The user or the end of an episode has opened something else, unless it was the group. */
    private fun onOpened(mediaLinkId: MediaLinkId) {
        val group = client.group.value ?: return
        if (group.mediaLinkId == mediaLinkId) return
        // A new player is for something else, a player that has shown what the group sees takes it along.
        if (synced?.first == group.id.value) {
            client.send(DeviceRequest.ControlGroup(PlayerCommand.Open(mediaLinkId)))
        } else {
            client.leaveGroup()
        }
    }

    private suspend fun applyStart(request: OpenRequest) {
        while (player.mediaLinkId != request.mediaLinkId || !player.read().isReady) delay(UPDATE_INTERVAL)
        if (client.startRequest.compareAndSet(request, null) && client.group.value == null) {
            val position = request.position
            if (position != null && (player.read().position - position).absoluteValue > START_TOLERANCE) player.seekByUser(position)
            player.play()
        }
    }

    private fun execute(command: PlayerCommand) {
        when (command) {
            PlayerCommand.Play -> {
                if (player.read().hasEnded) player.seekByUser(ZERO)
                player.play()
            }

            PlayerCommand.Pause -> {
                player.pause()
            }

            PlayerCommand.Stop -> {
                player.stop()
            }

            is PlayerCommand.Seek -> {
                // Zero while it is unknown.
                val end = player.read().duration.takeIf { it > ZERO } ?: command.position
                player.seekByUser(command.position.coerceAtMost(end).coerceAtLeast(ZERO))
            }

            is PlayerCommand.SelectAudio -> {
                player.selectAudio(command.index)
            }

            is PlayerCommand.SelectSubtitles -> {
                player.selectSubtitles(command.id)
            }

            is PlayerCommand.SetVolume -> {
                if (player.volume != null) player.setVolume(command.volume.coerceIn(0f, 1f))
            }

            // Done by the app.
            is PlayerCommand.Open -> {}
        }
    }

    private fun findSync(): GroupSync? {
        val group = client.group.value ?: return null
        val mediaLinkId = player.mediaLinkId?.takeIf { it == group.mediaLinkId } ?: return null
        val key = group.id.value to mediaLinkId
        if (synced != key) {
            synced = key
            sync = GroupSync()
        }
        return sync
    }

    private fun onUserSeek(position: Duration) {
        val group = client.group.value ?: return
        findSync()?.onUserSeek(client.now(), position, group)?.let { client.send(DeviceRequest.ControlGroup(it)) }
    }

    private fun onPlayingChanged(isPlaying: Boolean) {
        val group = client.group.value ?: return
        findSync()?.onPlayingChanged(client.now(), isPlaying, group)?.let { client.send(DeviceRequest.ControlGroup(it)) }
    }

    private fun followGroup() {
        val group = client.group.value
        val sync = findSync()
        if (group == null || sync == null) {
            if (group == null) synced = null
            if (isSpeedAdjusted) adjustSpeed(1f)
            return
        }
        // It is the same for all.
        if (player.speed != 1f) player.setSpeed(1f)
        val serverTime = client.serverTime()?.takeIf { client.isConnected.value }
        if (serverTime == null) {
            // Without a connection it goes on by itself.
            if (isSpeedAdjusted) {
                sync.onDisconnected()
                adjustSpeed(1f)
            }
            return
        }
        sync.update(client.now(), serverTime, group, player.read()).forEach { action ->
            when (action) {
                SyncAction.Play -> player.play()
                SyncAction.Pause -> player.pause()
                is SyncAction.Seek -> player.seekTo(action.position)
                is SyncAction.AdjustSpeed -> adjustSpeed(action.factor)
                is SyncAction.Report -> client.send(DeviceRequest.ReportReady(action.revision, action.isReady))
            }
        }
    }

    private fun adjustSpeed(factor: Float) {
        isSpeedAdjusted = factor != 1f
        player.adjustSpeed(factor)
    }

    private fun publish() {
        if (!client.isConnected.value) return
        val reading = player.read()
        val mediaLinkId = player.mediaLinkId ?: return
        val tracks = player.tracks
        val current = RemotePlayer(
            mediaLinkId = mediaLinkId,
            title = player.title.orEmpty(),
            subtitle = player.subtitle,
            position = reading.position,
            duration = reading.duration,
            isPlaying = reading.isPlaying && !reading.hasEnded,
            isBuffering = !reading.isReady,
            volume = player.volume,
            audioTracks = tracks.audio,
            audioTrack = tracks.audioTrack,
            // Their addresses are only for this session.
            subtitleTracks = tracks.subtitles.filter(tracks::canShow).map { it.copy(url = null) },
            subtitleTrack = tracks.subtitleTrack,
        )
        val now = client.now()
        if (!current.isNews(now)) return
        if (client.send(DeviceRequest.UpdatePlayer(current, player.sessionToken))) {
            sent = current
            sentAt = now
        }
    }

    private fun RemotePlayer.isNews(now: Long): Boolean {
        val last = sent ?: return true
        val time = now - sentAt
        val moved = if (last.isPlaying && !last.isBuffering) time.milliseconds else ZERO
        if (time > POSITION_INTERVAL_MS && isPlaying) return true
        if ((position - last.position - moved).absoluteValue > POSITION_JUMP) return true
        val hasNewVolume = abs((volume ?: -1f) - (last.volume ?: -1f)) >= VOLUME_STEP
        return hasNewVolume || copy(position = last.position, volume = last.volume) != last
    }
}
