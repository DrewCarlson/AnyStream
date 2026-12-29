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
package anystream.models.api

import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.PlaybackSessionId
import anystream.models.SubtitleTrack
import anystream.models.UserId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline
import kotlin.time.Duration

/** An open app or page, which chooses it by itself and keeps it as long as it runs. */
@JvmInline
@Serializable
value class DeviceId(
    val value: String,
)

/** Everybody who knows it can join, if they can see the title. */
@JvmInline
@Serializable
value class WatchGroupId(
    val value: String,
)

/**
 * What an app sends to `/api/ws/devices` after its session token, starting with [Hello].
 * Both sides ignore messages that they don't know.
 */
@Serializable
sealed interface DeviceRequest {
    /** After a lost connection the same [id] continues with its group. */
    @Serializable
    @SerialName("hello")
    data class Hello(
        val id: DeviceId,
    ) : DeviceRequest

    /** @param time of the device, it is only sent back. */
    @Serializable
    @SerialName("ping")
    data class Ping(
        val time: Long,
    ) : DeviceRequest

    /** @param token of the playback session. */
    @Serializable
    @SerialName("player")
    data class UpdatePlayer(
        val player: RemotePlayer?,
        val token: String? = null,
    ) : DeviceRequest

    /** For another device of the same user. */
    @Serializable
    @SerialName("control")
    data class Control(
        val device: DeviceId,
        val command: PlayerCommand,
    ) : DeviceRequest

    /** @param position null to continue where the user has stopped. */
    @Serializable
    @SerialName("group.create")
    data class CreateGroup(
        val mediaLinkId: MediaLinkId,
        val position: Duration? = null,
        val isPlaying: Boolean = true,
    ) : DeviceRequest

    @Serializable
    @SerialName("group.join")
    data class JoinGroup(
        val id: WatchGroupId,
    ) : DeviceRequest

    @Serializable
    @SerialName("group.leave")
    data class LeaveGroup(
        val id: WatchGroupId,
    ) : DeviceRequest

    /** Answered with [DeviceEvent.UsersFound]. */
    @Serializable
    @SerialName("group.find_users")
    data object FindUsers : DeviceRequest

    @Serializable
    @SerialName("group.invite")
    data class Invite(
        val userId: UserId,
    ) : DeviceRequest

    /** Every member can do it. Only [PlayerCommand.Play], [PlayerCommand.Pause], [PlayerCommand.Seek] and [PlayerCommand.Open]. */
    @Serializable
    @SerialName("group.control")
    data class ControlGroup(
        val command: PlayerCommand,
    ) : DeviceRequest

    /** @param revision the [WatchGroup.revision] that the player is ready for. */
    @Serializable
    @SerialName("group.report")
    data class ReportReady(
        val revision: Int,
        val isReady: Boolean,
    ) : DeviceRequest
}

@Serializable
sealed interface DeviceEvent {
    /** @param serverTime in milliseconds since some moment, it never jumps. */
    @Serializable
    @SerialName("pong")
    data class Pong(
        val time: Long,
        val serverTime: Long,
    ) : DeviceEvent

    @Serializable
    @SerialName("devices")
    data class DevicesChanged(
        /** The others of the user. */
        val devices: List<RemoteDevice>,
        /** Players that can only be stopped, for example in older apps. */
        val sessions: List<OtherSession> = emptyList(),
    ) : DeviceEvent

    @Serializable
    @SerialName("command")
    data class Command(
        val command: PlayerCommand,
    ) : DeviceEvent

    /** @param group null when the device is in none, [message] tells why if that wasn't the user. */
    @Serializable
    @SerialName("group")
    data class GroupChanged(
        val group: WatchGroup?,
        val message: String? = null,
    ) : DeviceEvent

    /** What somebody did, for the user to read. */
    @Serializable
    @SerialName("group.notice")
    data class Notice(
        val text: String,
    ) : DeviceEvent

    @Serializable
    @SerialName("group.users")
    data class UsersFound(
        /** Those who watched together with the user before are first. */
        val users: List<OnlineUser>,
    ) : DeviceEvent

    @Serializable
    @SerialName("group.invited")
    data class Invited(
        val invitation: GroupInvitation,
    ) : DeviceEvent
}

@Serializable
sealed interface PlayerCommand {
    @Serializable
    @SerialName("play")
    data object Play : PlayerCommand

    @Serializable
    @SerialName("pause")
    data object Pause : PlayerCommand

    @Serializable
    @SerialName("stop")
    data object Stop : PlayerCommand

    @Serializable
    @SerialName("seek")
    data class Seek(
        val position: Duration,
    ) : PlayerCommand

    /** @param position null to continue where the user has stopped. */
    @Serializable
    @SerialName("open")
    data class Open(
        val mediaLinkId: MediaLinkId,
        val position: Duration? = null,
    ) : PlayerCommand

    @Serializable
    @SerialName("audio")
    data class SelectAudio(
        val index: Int,
    ) : PlayerCommand

    /** @param id null for none. */
    @Serializable
    @SerialName("subtitles")
    data class SelectSubtitles(
        val id: String?,
    ) : PlayerCommand

    /** @param volume from 0 to 1. */
    @Serializable
    @SerialName("volume")
    data class SetVolume(
        val volume: Float,
    ) : PlayerCommand
}

@Serializable
data class RemoteDevice(
    val id: DeviceId,
    val name: String,
    /** Like Android TV or Web. */
    val client: String? = null,
    /** Null when it plays nothing. */
    val player: RemotePlayer? = null,
)

@Serializable
data class RemotePlayer(
    val mediaLinkId: MediaLinkId,
    val title: String,
    val subtitle: String? = null,
    /** At the time when it was sent, it moves on while [isPlaying] unless [isBuffering]. */
    val position: Duration,
    /** Zero while it is unknown. */
    val duration: Duration,
    val isPlaying: Boolean,
    val isBuffering: Boolean = false,
    /** From 0 to 1, null when it can't be changed from here. */
    val volume: Float? = null,
    val audioTracks: List<AudioTrack> = emptyList(),
    val audioTrack: Int? = null,
    /** Only those that can be shown. */
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val subtitleTrack: String? = null,
)

@Serializable
data class OtherSession(
    val id: PlaybackSessionId,
    val title: String,
    val subtitle: String? = null,
)

@Serializable
data class OnlineUser(
    val id: UserId,
    val name: String,
)

@Serializable
data class GroupInvitation(
    val groupId: WatchGroupId,
    /** Null for a link, which doesn't tell more. */
    val from: String? = null,
    val title: String? = null,
    val subtitle: String? = null,
)
