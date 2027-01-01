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

import anystream.client.api.AnyStreamApiCore
import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.UserId
import anystream.models.api.DeviceEvent
import anystream.models.api.DeviceId
import anystream.models.api.DeviceRequest
import anystream.models.api.GroupInvitation
import anystream.models.api.OnlineUser
import anystream.models.api.OtherSession
import anystream.models.api.PlayerCommand
import anystream.models.api.RemoteDevice
import anystream.models.api.WatchGroup
import anystream.models.api.WatchGroupId
import io.ktor.client.plugins.websocket.wss
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** One player can replace another one. */
private val PLAYER_CHANGE_TIME = 1.seconds

/** For a new group, until its title is on the screen. */
private val PLAYER_OPEN_TIME = 30.seconds

private val FIRST_PINGS_INTERVAL = 200.milliseconds
private const val FIRST_PINGS = 5
private val PING_INTERVAL = 10.seconds
private val HEALTHY_TIME = 5.seconds
private val FIRST_RETRY = 1.seconds

/** Older servers don't know the address. */
private val MAX_RETRY = 60.seconds
private val FIND_USERS_INTERVAL = 5.seconds
private const val MAX_WAITING_REQUESTS = 64

/** Something that the user, another device of the user or the group wants to see here. Every request is a new object. */
class OpenRequest internal constructor(
    val mediaLinkId: MediaLinkId,
    /** Null to continue where the user has stopped. */
    val position: Duration?,
)

/**
 * Connects this app with the other apps of the user, and with those of other users to watch together.
 * The server only has to be told what happens here, the rest is done by [PlayerConnection].
 */
class TogetherClient internal constructor(
    private val core: AnyStreamApiCore,
) {
    data class Devices(
        val devices: List<RemoteDevice> = emptyList(),
        val sessions: List<OtherSession> = emptyList(),
        /** When it was received, the players have moved on since. */
        val receivedAt: TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow(),
    ) {
        val isPlaying: Boolean get() = sessions.isNotEmpty() || devices.any { it.player != null }
    }

    private val deviceId = DeviceId(Random.nextBytes(16).toHexString())
    private val start = TimeSource.Monotonic.markNow()
    private val scope: CoroutineScope get() = core.scope

    /** How many parts of the app need the connection. */
    private val users = MutableStateFlow(0)

    /** How many players there are, it can be two for a moment. */
    private val players = MutableStateFlow(0)
    private val hasStarted = MutableStateFlow(false)

    private val requests = MutableStateFlow<Channel<DeviceRequest>?>(null)
    private val clock = MutableStateFlow(ClockSync())

    private val _devices = MutableStateFlow(Devices())
    private val _group = MutableStateFlow<WatchGroup?>(null)
    private val _invitation = MutableStateFlow<GroupInvitation?>(null)
    private val _onlineUsers = MutableStateFlow<List<OnlineUser>?>(null)
    private val _openRequest = MutableStateFlow<OpenRequest?>(null)
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 16)
    private val playerCommands = MutableSharedFlow<PlayerCommand>(extraBufferCapacity = 16)

    /** False for older servers, too. */
    val isConnected: StateFlow<Boolean> = MutableStateFlow(false).also { state ->
        core.scope.launch { requests.collect { state.value = it != null } }
    }

    /** Without this one. */
    val devices: StateFlow<Devices> = _devices.asStateFlow()

    /** What this app watches with others. */
    val group: StateFlow<WatchGroup?> = _group.asStateFlow()
    val invitation: StateFlow<GroupInvitation?> = _invitation.asStateFlow()

    /** Who can be invited, null until [findUsers] was answered. For [toInvite]. */
    val onlineUsers: StateFlow<List<OnlineUser>?> = _onlineUsers.asStateFlow()

    /** The app has to open a player for it, and [finishOpening] then. */
    val openRequest: StateFlow<OpenRequest?> = _openRequest.asStateFlow()

    /** Short messages about the group and other devices. */
    val notices: SharedFlow<String> = _notices.asSharedFlow()
    val commands: SharedFlow<PlayerCommand> = playerCommands.asSharedFlow()

    /** Where the next player has to start. */
    internal val startRequest = MutableStateFlow<OpenRequest?>(null)

    internal fun now(): Long = start.elapsedNow().inWholeMilliseconds

    /** In milliseconds, null until it is known. */
    internal fun serverTime(): Long? = clock.value.offset?.let { now() + it }

    /** Keeps the connection until it is cancelled. Apps do it while they are visible, and for every player. */
    suspend fun stayConnected(): Nothing {
        users.update { it + 1 }
        startConnecting()
        try {
            awaitCancellation()
        } finally {
            users.update { it - 1 }
        }
    }

    private fun startConnecting() {
        if (!hasStarted.compareAndSet(expect = false, update = true)) return
        scope.launch {
            combine(core.sessionManager.tokenFlow.distinctUntilChanged(), users.map { it > 0 }.distinctUntilChanged()) { token, isNeeded ->
                token to isNeeded
            }.collectLatest { (token, isNeeded) ->
                if (token.isNullOrBlank()) forgetGroup()
                if (isNeeded && !token.isNullOrBlank()) connect(token)
            }
        }
        // Another profile of this device has no part in it.
        core.onUserChange(::forgetGroup)
        // Everybody has to see what the group sees, or nothing of it.
        scope.launch {
            combine(_group.map { it?.id }.distinctUntilChanged(), players) { id, players -> id to players }
                .collectLatest { (id, count) ->
                    if (id == null || count > 0) return@collectLatest
                    delay(if (hadPlayer == id) PLAYER_CHANGE_TIME else PLAYER_OPEN_TIME)
                    leaveGroup()
                }
        }
    }

    private fun forgetGroup() {
        _openRequest.value = null
        startRequest.value = null
        _group.value = null
    }

    /** The group that a player was opened for. */
    @Volatile
    private var hadPlayer: WatchGroupId? = null

    /** The server can still tell about it. */
    @Volatile
    private var leftGroup: WatchGroupId? = null

    private suspend fun connect(token: String) {
        var retry = FIRST_RETRY
        while (true) {
            val connectedAt = TimeSource.Monotonic.markNow()
            try {
                core.http.wss(path = "/api/ws/devices") {
                    send(Frame.Text(token))
                    send(Frame.Text(json.encodeToString<DeviceRequest>(DeviceRequest.Hello(deviceId))))
                    val outgoing = Channel<DeviceRequest>(MAX_WAITING_REQUESTS)
                    clock.value = ClockSync()
                    coroutineScope {
                        val sender = launch { for (request in outgoing) send(Frame.Text(json.encodeToString(request))) }
                        val pings = launch { keepClock(outgoing) }
                        for (frame in incoming) {
                            val event = (frame as? Frame.Text)?.toEvent() ?: continue
                            // The server answers a refused token by closing the connection.
                            requests.value = outgoing
                            onEvent(event)
                        }
                        sender.cancel()
                        pings.cancel()
                    }
                }
            } catch (_: Throwable) {
                // The server isn't reachable or is an older one. Browsers don't report it as an Exception,
                // and a lost connection can look like a cancellation.
                currentCoroutineContext().ensureActive()
            } finally {
                requests.value = null
                _devices.value = Devices()
                _onlineUsers.value = null
                // A link waits for the connection.
                _invitation.update { invitation -> invitation?.takeIf { it.from == null } }
            }
            retry = if (connectedAt.elapsedNow() > HEALTHY_TIME) FIRST_RETRY else (retry * 2).coerceAtMost(MAX_RETRY)
            delay(retry)
        }
    }

    /** Null for messages of newer servers. */
    private fun Frame.Text.toEvent(): DeviceEvent? =
        try {
            json.decodeFromString<DeviceEvent>(readText())
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    /** Of the last ping with an answer. */
    @Volatile
    private var answeredPing = 0L

    /** Only a group needs the time, and has to notice when the connection is lost without an error. */
    private suspend fun keepClock(outgoing: Channel<DeviceRequest>) {
        _group.map { it != null }.distinctUntilChanged().collectLatest { isInGroup ->
            if (!isInGroup) return@collectLatest
            repeat(FIRST_PINGS) {
                outgoing.trySend(DeviceRequest.Ping(now()))
                delay(FIRST_PINGS_INTERVAL)
            }
            while (true) {
                val sentAt = now()
                outgoing.trySend(DeviceRequest.Ping(sentAt))
                delay(PING_INTERVAL)
                check(answeredPing >= sentAt) { "The server isn't responding" }
            }
        }
    }

    private suspend fun onEvent(event: DeviceEvent) {
        when (event) {
            is DeviceEvent.Pong -> {
                answeredPing = event.time
                clock.value.add(sentAt = event.time, receivedAt = now(), serverTime = event.serverTime)
            }

            is DeviceEvent.DevicesChanged -> {
                _devices.value = Devices(event.devices, event.sessions)
            }

            is DeviceEvent.Command -> {
                onCommand(event.command)
            }

            is DeviceEvent.GroupChanged -> {
                onGroupChanged(event)
            }

            is DeviceEvent.Notice -> {
                _notices.emit(event.text)
            }

            is DeviceEvent.UsersFound -> {
                _onlineUsers.value = event.users
            }

            is DeviceEvent.Invited -> {
                _invitation.value = event.invitation.takeIf { it.groupId != _group.value?.id }
            }
        }
    }

    private suspend fun onCommand(command: PlayerCommand) {
        if (command is PlayerCommand.Open) open(command.mediaLinkId, command.position) else playerCommands.emit(command)
    }

    private suspend fun onGroupChanged(event: DeviceEvent.GroupChanged) {
        val previous = _group.value
        val group = event.group
        if (group == null) {
            _group.value = null
            _onlineUsers.value = null
            val message = event.message ?: "The group has ended".takeIf { previous != null }
            message?.let { _notices.emit(it) }
            return
        }
        // It was sent before the server knew, or the connection was lost then.
        if (group.id == leftGroup) {
            send(DeviceRequest.LeaveGroup(group.id))
            return
        }
        _group.value = group
        if (_invitation.value?.groupId == group.id) _invitation.value = null
        // It only opens what the group has moved on to, so that the user can go somewhere else before the group knows.
        if (previous?.id != group.id || previous.mediaLinkId != group.mediaLinkId) open(group.mediaLinkId, position = null)
    }

    private fun open(
        mediaLinkId: MediaLinkId,
        position: Duration?,
    ) {
        val request = OpenRequest(mediaLinkId, position)
        startRequest.value = request
        _openRequest.value = request
    }

    fun finishOpening(request: OpenRequest) {
        _openRequest.compareAndSet(request, null)
    }

    /** Returns whether it was sent, which it isn't without a connection. */
    internal fun send(request: DeviceRequest): Boolean = requests.value?.trySend(request)?.isSuccess == true

    /** Let another device of the user do something. */
    fun control(
        device: DeviceId,
        command: PlayerCommand,
    ): Boolean = send(DeviceRequest.Control(device, command))

    /** @param position null to continue where the user has stopped. */
    fun createGroup(
        mediaLinkId: MediaLinkId,
        position: Duration? = null,
        isPlaying: Boolean = true,
    ): Boolean = send(DeviceRequest.CreateGroup(mediaLinkId, position, isPlaying))

    fun joinGroup(id: WatchGroupId) {
        leftGroup = null
        // Without a connection the user can still accept it later.
        if (send(DeviceRequest.JoinGroup(id))) _invitation.value = null
    }

    /** For links, which anybody can write. The user decides about it once there is a connection. */
    fun askToJoin(id: WatchGroupId) {
        if (id != _group.value?.id) _invitation.value = GroupInvitation(id)
    }

    fun leaveGroup() {
        val group = _group.value ?: return
        leftGroup = group.id
        _group.value = null
        _onlineUsers.value = null
        send(DeviceRequest.LeaveGroup(group.id))
    }

    /** Keeps [onlineUsers] up to date until it is cancelled. */
    suspend fun findUsers(): Nothing {
        while (true) {
            send(DeviceRequest.FindUsers)
            delay(FIND_USERS_INTERVAL)
        }
    }

    fun invite(user: UserId) {
        send(DeviceRequest.Invite(user))
    }

    fun dismissInvitation() {
        _invitation.value = null
    }

    /** What others open to join, older apps show the title then. Null while it isn't known where the server is. */
    fun groupUrl(group: WatchGroup): String? = core.serverUrl?.let { "$it/media/${group.metadataId}?$GROUP_PARAMETER=${group.id.value}" }

    internal suspend fun attachPlayer(block: suspend () -> Unit) {
        players.update { it + 1 }
        try {
            coroutineScope {
                val connection = launch { stayConnected() }
                val groupIds = launch { _group.collect { group -> group?.let { hadPlayer = it.id } } }
                block()
                connection.cancel()
                groupIds.cancel()
            }
        } finally {
            players.update { it - 1 }
            if (players.value == 0) {
                send(DeviceRequest.UpdatePlayer(null))
                // Unless the next player is for it.
                if (_openRequest.value == null) startRequest.value = null
            }
        }
    }

    companion object {
        /** Of an address that leads to the title. */
        const val GROUP_PARAMETER = "group"
    }
}

/** The id is part of an address that anybody can write. */
fun parseGroupId(value: String?): WatchGroupId? =
    value?.takeIf { id -> id.length in 8..64 && id.all { it in 'a'..'z' || it in '0'..'9' } }?.let(::WatchGroupId)
