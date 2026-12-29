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
package anystream.service.devices

import anystream.data.UserSession
import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.UserId
import anystream.models.api.DeviceEvent
import anystream.models.api.DeviceId
import anystream.models.api.DeviceRequest
import anystream.models.api.GroupInvitation
import anystream.models.api.OnlineUser
import anystream.models.api.OtherSession
import anystream.models.api.PlayerCommand
import anystream.models.api.RemoteDevice
import anystream.models.api.RemotePlayer
import anystream.models.api.SessionCommand
import anystream.models.api.WatchGroupId
import anystream.service.stream.StreamService
import anystream.service.stream.StreamServiceQueries
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.security.SecureRandom
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val UPDATE_INTERVAL = 1.seconds

/** In updates. The access of users changes rarely. */
private const val ACCESS_CHECK_INTERVAL = 10

/** In updates. */
private const val SESSION_CHECK_INTERVAL = 2

/** A device that doesn't take its messages for so long is as good as gone. */
private const val MAX_PENDING_EVENTS = 256
private const val GROUP_ID_BYTES = 12
private const val MAX_COMPANIONS = 20

private val POSITIONS = ZERO..1000.hours

private const val GROUP_GONE = "This group has ended, or its title isn't available to you"
private const val TITLE_REFUSED = "This title isn't available for watching together"
private const val TITLE_HIDDEN = "The group is now watching something that isn't available to you"

/** One open app, as long as it is connected. */
class ConnectedDevice internal constructor(
    internal val key: DeviceKey,
    internal val session: UserSession,
    internal val name: String,
    internal val client: String?,
) {
    private val _events = Channel<DeviceEvent>(MAX_PENDING_EVENTS)

    /** Closed when the device has to connect again. */
    val events: ReceiveChannel<DeviceEvent> get() = _events

    internal var player: RemotePlayer? = null
    internal var token: String? = null

    internal fun send(event: DeviceEvent) {
        if (_events.trySend(event).isFailure) close()
    }

    internal fun close() {
        _events.close()
    }
}

/** The device that plays a stream. */
class StreamPlayer(
    /** Null when it isn't known. */
    val isBuffering: Boolean?,
    /** Everyone who watches together, empty when it is only one. */
    val group: List<UserId>,
)

/** @param session also while the device isn't connected. */
private class Membership(
    val group: GroupTimeline,
    val session: UserSession,
)

/**
 * Knows the open apps of all users. They control each other for the same user, and watch together in groups.
 * Nothing of it is stored, so groups end with the server.
 */
@SingleIn(ServerScope::class)
@Inject
class DeviceHub(
    private val queries: StreamServiceQueries,
    private val mediaLinkDao: MediaLinkDao,
    private val streamService: StreamService,
    private val scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val random = SecureRandom()
    private val start = TimeSource.Monotonic.markNow()

    /** In milliseconds. */
    val time: Long get() = start.elapsedNow().inWholeMilliseconds

    /** Guards everything below, nothing waits for the database while it is locked. */
    private val lock = Mutex()
    private val devices = LinkedHashMap<DeviceKey, ConnectedDevice>()
    private val groups = LinkedHashMap<WatchGroupId, GroupTimeline>()
    private val memberships = HashMap<DeviceKey, Membership>()

    /** Who each user was in a group with, the last one is the most recent. */
    private val companions = HashMap<UserId, LinkedHashSet<UserId>>()

    /** Players that none of the connected devices has reported. */
    private var otherSessions = emptyMap<UserId, List<OtherSession>>()

    /** Two changes of the title must not overtake each other. */
    private val titleLock = Mutex()

    init {
        scope.launch {
            var updates = 0
            while (true) {
                delay(UPDATE_INTERVAL)
                updates++
                try {
                    updateGroups()
                    if (updates % SESSION_CHECK_INTERVAL == 0) updateOtherSessions()
                    if (updates % ACCESS_CHECK_INTERVAL == 0) removeForbiddenMembers()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Could not update the devices", e)
                }
            }
        }
    }

    suspend fun connect(
        session: UserSession,
        id: DeviceId,
        name: String,
        client: String?,
    ): ConnectedDevice {
        val device = ConnectedDevice(DeviceKey(session.userId, id), session, name, client)
        lock.withLock {
            // The server can notice much later that the connection before was lost.
            devices.put(device.key, device)?.close()
            val group = groupOf(device.key)
            if (group == null) {
                device.send(DeviceEvent.GroupChanged(null))
            } else {
                // The user may have signed in again since.
                memberships[device.key] = Membership(group, session)
                group.reconnect(device.key, time)
                sendGroup(group)
            }
            sendDevices(session.userId)
        }
        return device
    }

    suspend fun disconnect(device: ConnectedDevice) {
        lock.withLock {
            device.close()
            if (!devices.remove(device.key, device)) return
            groupOf(device.key)?.let { group ->
                group.disconnect(device.key, time)
                sendGroup(group)
            }
            sendDevices(device.key.userId)
        }
    }

    suspend fun handle(
        device: ConnectedDevice,
        request: DeviceRequest,
    ) {
        when (request) {
            is DeviceRequest.Hello -> Unit
            is DeviceRequest.Ping -> device.send(DeviceEvent.Pong(request.time, time))
            is DeviceRequest.UpdatePlayer -> updatePlayer(device, request)
            is DeviceRequest.Control -> control(device, request)
            is DeviceRequest.CreateGroup -> createGroup(device, request)
            is DeviceRequest.JoinGroup -> joinGroup(device, request.id)
            is DeviceRequest.LeaveGroup -> lock.withLock { if (groupOf(device.key)?.id == request.id) leaveGroup(device.key) }
            DeviceRequest.FindUsers -> device.send(DeviceEvent.UsersFound(findUsers(device)))
            is DeviceRequest.Invite -> invite(device, request.userId)
            is DeviceRequest.ControlGroup -> controlGroup(device, request.command)
            is DeviceRequest.ReportReady -> reportReady(device, request)
        }
    }

    // Remote control

    private suspend fun updatePlayer(
        device: ConnectedDevice,
        request: DeviceRequest.UpdatePlayer,
    ): Unit =
        lock.withLock {
            if (devices[device.key] !== device) return
            device.player = request.player
            device.token = request.token
            sendDevices(device.key.userId, except = device)
        }

    private suspend fun control(
        device: ConnectedDevice,
        request: DeviceRequest.Control,
    ) {
        if ((request.command as? PlayerCommand.Seek)?.position?.isValid() == false) return
        lock.withLock {
            // Only looks among the devices of the same user.
            val target = devices[DeviceKey(device.key.userId, request.device)]
            if (target == null) {
                device.send(DeviceEvent.Notice("This device is no longer connected"))
            } else {
                target.send(DeviceEvent.Command(request.command))
            }
        }
    }

    /** What the devices with the streams of these [tokens] tell about them. */
    suspend fun findPlayers(tokens: Set<String>): Map<String, StreamPlayer> =
        lock.withLock {
            devices.values
                .filter { it.token in tokens }
                .associate { device ->
                    val group = groupOf(device.key)?.keys.orEmpty()
                    device.token!! to StreamPlayer(device.player?.isBuffering, group.map { it.userId }.distinct())
                }
        }

    /** What an administrator does with the player of a stream. Returns false when its device isn't connected. */
    suspend fun control(
        token: String,
        command: SessionCommand,
    ): Boolean =
        lock.withLock {
            val device = devices.values.find { it.token == token } ?: return false
            val group = groupOf(device.key)
            when (command) {
                is SessionCommand.Message -> {
                    device.send(DeviceEvent.Notice(command.text.trim()))
                }

                SessionCommand.Pause, SessionCommand.Resume -> {
                    val pauses = command == SessionCommand.Pause
                    if (group == null) {
                        device.send(DeviceEvent.Command(if (pauses) PlayerCommand.Pause else PlayerCommand.Play))
                    } else {
                        // One of them alone would only get back in step with the others.
                        val hasChanged = if (pauses) group.pause(time) else group.play(device.key, time)
                        sendGroup(group)
                        val text = if (pauses) "An administrator paused" else "An administrator pressed play"
                        if (hasChanged) group.keys.forEach { devices[it]?.send(DeviceEvent.Notice(text)) }
                    }
                }
            }
            true
        }

    private fun sendDevices(
        userId: UserId,
        except: ConnectedDevice? = null,
    ) {
        val own = devices.values.filter { it.key.userId == userId }
        val sessions = otherSessions[userId].orEmpty()
        own.filter { it !== except }.forEach { device ->
            val others = own.filter { it !== device }.map { RemoteDevice(it.key.id, it.name, it.client, it.player) }
            device.send(DeviceEvent.DevicesChanged(others, sessions))
        }
    }

    private var unclaimed = emptySet<PlaybackSessionId>()

    private suspend fun updateOtherSessions() {
        val (users, tokens) = lock.withLock { devices.keys.map { it.userId }.toSet() to devices.values.mapNotNull { it.token }.toSet() }
        val sessions = users.flatMap(streamService::findSessions).filter { it.token !in tokens }
        // A device needs a moment to tell about its new session.
        val lasting = sessions.filter { it.id in unclaimed }
        unclaimed = sessions.map { it.id }.toSet()
        val known = otherSessions.values.flatten().associateBy(OtherSession::id)
        val found = lasting.groupBy({ it.state.userId }) { session ->
            known[session.id] ?: run {
                val title = findTitle(session.state.metadataId)
                OtherSession(session.id, title?.title ?: "Unknown title", title?.subtitle)
            }
        }
        lock.withLock {
            val previous = otherSessions
            otherSessions = found
            users.filter { previous[it] != found[it] }.forEach { sendDevices(it) }
        }
    }

    // Groups

    private fun groupOf(key: DeviceKey): GroupTimeline? = memberships[key]?.group

    private fun sendGroup(group: GroupTimeline) {
        val now = time
        group.keys.forEach { key -> devices[key]?.send(DeviceEvent.GroupChanged(group.toWatchGroup(key, now))) }
    }

    private fun notifyOthers(
        group: GroupTimeline,
        key: DeviceKey,
        text: String,
    ) = (group.keys - key).forEach { devices[it]?.send(DeviceEvent.Notice(text)) }

    private suspend fun createGroup(
        device: ConnectedDevice,
        request: DeviceRequest.CreateGroup,
    ) {
        val link = findVideo(device.session, request.mediaLinkId)
        val title = link?.metadataId?.let { findTitle(it) }
            ?: return lock.withLock { refuse(device, TITLE_REFUSED) }
        val position = request.position
            ?: queries.fetchPlaybackState(link.id, device.key.userId)?.position
            ?: ZERO
        val name = findUserName(device.key.userId)
        lock.withLock {
            if (devices[device.key] !== device) return
            removeFromGroup(device.key)
            val id = WatchGroupId(ByteArray(GROUP_ID_BYTES).also(random::nextBytes).toHexString())
            val group = GroupTimeline(id, title, position.takeIf { it.isValid() } ?: ZERO, request.isPlaying, time)
            group.join(device.key, GroupTimeline.Member(name, device.name, link.id), time)
            groups[id] = group
            memberships[device.key] = Membership(group, device.session)
            sendGroup(group)
        }
    }

    private suspend fun joinGroup(
        device: ConnectedDevice,
        id: WatchGroupId,
    ): Unit =
        titleLock.withLock {
            val (metadataId, preferred) = lock.withLock {
                groups[id]?.run { title.metadataId to keys.firstNotNullOfOrNull { get(it)?.mediaLinkId } }
            } ?: return lock.withLock { refuse(device, GROUP_GONE) }
            val file = findFile(device.session, metadataId, preferred)
            val name = findUserName(device.key.userId)
            lock.withLock {
                if (devices[device.key] !== device) return
                val group = groups[id]
                if (group == null || file == null) return refuse(device, GROUP_GONE)
                if (group[device.key] != null) return sendGroup(group)
                removeFromGroup(device.key)
                group.keys
                    .map { it.userId }
                    .distinct()
                    .forEach { rememberCompanions(it, device.key.userId) }
                group.join(device.key, GroupTimeline.Member(name, device.name, file), time)
                memberships[device.key] = Membership(group, device.session)
                sendGroup(group)
                notifyOthers(group, device.key, "$name joined")
            }
        }

    private fun rememberCompanions(
        one: UserId,
        other: UserId,
    ) {
        if (one == other) return
        listOf(one to other, other to one).forEach { (user, companion) ->
            companions.getOrPut(user, ::LinkedHashSet).run {
                remove(companion)
                add(companion)
                if (size > MAX_COMPANIONS) remove(first())
            }
        }
    }

    /** The group that the device already has goes on. */
    private fun refuse(
        device: ConnectedDevice,
        message: String,
    ) = device.send(if (groupOf(device.key) == null) DeviceEvent.GroupChanged(null, message) else DeviceEvent.Notice(message))

    /** @param message tells why, null when it was up to the user. */
    private fun leaveGroup(
        key: DeviceKey,
        message: String? = null,
    ) {
        if (removeFromGroup(key)) devices[key]?.send(DeviceEvent.GroupChanged(null, message))
    }

    /** Doesn't tell the device, which can have another group at once. Returns whether it was in one. */
    private fun removeFromGroup(key: DeviceKey): Boolean {
        val group = groupOf(key) ?: return false
        val member = group.leave(key, time)
        memberships -= key
        afterLeaving(group, listOfNotNull(member))
        return true
    }

    /** All members have the same rights, so the group goes on until the last one leaves. */
    private fun afterLeaving(
        group: GroupTimeline,
        gone: Collection<GroupTimeline.Member>,
    ) {
        if (group.isEmpty) {
            groups -= group.id
            return
        }
        sendGroup(group)
        gone.forEach { member -> group.keys.forEach { devices[it]?.send(DeviceEvent.Notice("${member.name} left")) } }
    }

    /** Those who are online and can see the title, first who watched together with the user before. */
    private suspend fun findUsers(device: ConnectedDevice): List<OnlineUser> {
        val (metadataId, sessions, recent) = lock.withLock {
            val group = groupOf(device.key) ?: return emptyList()
            val members = group.keys.map { it.userId }
            val others = devices.values
                .map { it.session }
                .distinctBy { it.userId }
                .filter { it.userId !in members }
            Triple(group.title.metadataId, others, companions[device.key.userId]?.toList().orEmpty())
        }
        val users = sessions.filter { findFile(it, metadataId) != null }.map { it.userId }
        return queries
            .fetchUsersByIds(users)
            .map { OnlineUser(it.id, it.displayName) }
            .sortedWith(compareByDescending<OnlineUser> { recent.indexOf(it.id) }.thenBy { it.name.lowercase() })
    }

    private suspend fun invite(
        device: ConnectedDevice,
        userId: UserId,
    ) {
        val (group, session) = lock.withLock { groupOf(device.key) to devices.values.find { it.key.userId == userId }?.session }
        val title = group?.title ?: return
        val isReachable = session != null && findFile(session, title.metadataId) != null
        val name = findUserName(device.key.userId)
        lock.withLock {
            if (group[device.key] == null) return
            val invited = devices.values.filter { it.key.userId == userId && it.key !in group.keys }
            if (!isReachable || invited.isEmpty()) return device.send(DeviceEvent.Notice("This user is no longer online"))
            val invitation = GroupInvitation(group.id, name, title.title, title.subtitle)
            invited.forEach { it.send(DeviceEvent.Invited(invitation)) }
        }
    }

    private suspend fun controlGroup(
        device: ConnectedDevice,
        command: PlayerCommand,
    ) {
        if (command is PlayerCommand.Open) return openInGroup(device, command.mediaLinkId)
        lock.withLock {
            val group = groupOf(device.key) ?: return
            val name = group[device.key]?.name ?: return
            val text = when (command) {
                PlayerCommand.Play -> {
                    "$name pressed play".takeIf { group.play(device.key, time) }
                }

                PlayerCommand.Pause -> {
                    "$name paused".takeIf { group.pause(time) }
                }

                is PlayerCommand.Seek -> {
                    if (!command.position.isValid()) return
                    group.seek(command.position, time)
                    "$name skipped to ${command.position.inWholeSeconds.seconds.toClock()}"
                }

                else -> {
                    null
                }
            }
            // The sender has to know, too, when nothing has changed.
            sendGroup(group)
            if (text != null) notifyOthers(group, device.key, text)
        }
    }

    /** The others go along, unless they can't see it. */
    private suspend fun openInGroup(
        device: ConnectedDevice,
        mediaLinkId: MediaLinkId,
    ): Unit =
        titleLock.withLock {
            val link = findVideo(device.session, mediaLinkId)
            val title = link?.metadataId?.let { findTitle(it) }
                // The player already shows it, so it doesn't follow the group anymore.
                ?: return lock.withLock { leaveGroup(device.key, TITLE_REFUSED) }
            val (group, sessions) = lock.withLock {
                val group = groupOf(device.key) ?: return
                if (group.title.metadataId == title.metadataId) {
                    // Everybody starts the next episode by themselves, and another version is only for this user.
                    group[device.key]?.mediaLinkId = link.id
                    return sendGroup(group)
                }
                group to group.keys.associateWith { memberships.getValue(it).session }
            }
            val files = sessions
                .mapNotNull { (key, session) -> findFile(session, title.metadataId, link.id)?.let { key to it } }
                .toMap()
            lock.withLock {
                val name = group[device.key]?.name ?: return
                // Joining waits for the title, so nobody is missing.
                val removed = group.keys - files.keys
                removed.forEach { key ->
                    memberships -= key
                    devices[key]?.send(DeviceEvent.GroupChanged(null, TITLE_HIDDEN))
                }
                group.open(title, files, time)
                sendGroup(group)
                notifyOthers(group, device.key, "$name chose ${title.title}")
            }
        }

    private suspend fun reportReady(
        device: ConnectedDevice,
        request: DeviceRequest.ReportReady,
    ): Unit =
        lock.withLock {
            val group = groupOf(device.key) ?: return
            if (group.report(device.key, request.revision, request.isReady, time)) sendGroup(group)
        }

    private suspend fun updateGroups() =
        lock.withLock {
            groups.values.toList().forEach { group ->
                val gone = group.update(time) ?: return@forEach
                memberships -= gone.keys
                afterLeaving(group, gone.values)
            }
        }

    /** Their playback ends by itself after a change of the access, but they must not see what the group does. */
    private suspend fun removeForbiddenMembers() {
        val members = lock.withLock {
            memberships.map { (key, membership) -> Triple(key, membership.session, membership.group.title.metadataId) }
        }
        members.forEach { (key, session, metadataId) ->
            if (findFile(session, metadataId) == null) {
                lock.withLock {
                    if (groupOf(key)?.title?.metadataId == metadataId) leaveGroup(key, "This title is no longer available to you")
                }
            }
        }
    }

    private suspend fun findVideo(
        session: UserSession,
        mediaLinkId: MediaLinkId,
    ): MediaLink? = queries.fetchMediaLink(mediaLinkId, queries.fetchAccess(session.userId, session.permissions))?.takeIf { it.isPlayable }

    /** The [preferred] file, or the version that the user would play. Null when the user can't see any. */
    private suspend fun findFile(
        session: UserSession,
        metadataId: MetadataId,
        preferred: MediaLinkId? = null,
    ): MediaLinkId? {
        val access = queries.fetchAccess(session.userId, session.permissions)
        val files = mediaLinkDao.findFilesToPlay(listOf(metadataId), access, session.userId).filter { it.isPlayable }
        return (files.find { it.id == preferred } ?: files.firstOrNull())?.id
    }

    private val MediaLink.isPlayable: Boolean get() = descriptor == Descriptor.VIDEO && filePath != null && extraType == null

    private suspend fun findTitle(metadataId: MetadataId): GroupTitle? =
        queries.fetchMovieById(metadataId)?.let { GroupTitle(metadataId, it.title, null) }
            ?: queries.fetchEpisodeById(metadataId)?.let { (episode, show) ->
                GroupTitle(metadataId, show.name, "S${episode.seasonNumber} E${episode.number} · ${episode.name}")
            }
            // Extras only belong to the show.
            ?: queries.fetchShowById(metadataId)?.let { GroupTitle(metadataId, it.name, null) }

    private suspend fun findUserName(userId: UserId): String =
        queries
            .fetchUsersByIds(listOf(userId))
            .firstOrNull()
            ?.displayName ?: "Someone"
}

private fun Duration.isValid(): Boolean = this in POSITIONS

private fun Duration.toClock(): String =
    toComponents { hours, minutes, seconds, _ ->
        val rest = listOf(minutes, seconds).map { it.toString().padStart(2, '0') }
        (if (hours > 0) listOf(hours.toString()) + rest else listOf(minutes.toString(), rest.last())).joinToString(":")
    }
