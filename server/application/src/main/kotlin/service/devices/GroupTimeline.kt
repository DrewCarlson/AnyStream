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

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.DeviceId
import anystream.models.api.GroupMember
import anystream.models.api.WatchGroup
import anystream.models.api.WatchGroupId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Then the others go on, a player that is ready again catches up. */
internal val MAX_WAIT = 30.seconds

/** In this time a lost connection can come back. */
internal val MAX_DISCONNECTED = 30.seconds

/** Other users can choose the same id. */
internal data class DeviceKey(
    val userId: UserId,
    val id: DeviceId,
)

internal class GroupTitle(
    val metadataId: MetadataId,
    val title: String,
    val subtitle: String?,
)

/**
 * Decides which moment of the title a group sees. It has no clock, every time is in milliseconds of the same one.
 *
 * It waits for members whose player was ready before: while they buffer, and all of them after seeking.
 */
internal class GroupTimeline(
    val id: WatchGroupId,
    title: GroupTitle,
    position: Duration,
    isPlaying: Boolean,
    now: Long,
) {
    internal class Member(
        val name: String,
        val device: String?,
        var mediaLinkId: MediaLinkId,
    ) {
        var isReady = false
            internal set

        /** Whether the player was ready before, and wasn't given up since. */
        internal var isExpected = false

        /** The last time that it became unready. */
        internal var unreadySince = 0L

        /** Null while it is connected. */
        internal var disconnectedAt: Long? = null

        val isWaitedFor: Boolean get() = !isReady && isExpected && disconnectedAt == null
    }

    private val members = LinkedHashMap<DeviceKey, Member>()

    var title = title
        private set
    var isPlaying = isPlaying
        private set
    var revision = 1
        private set
    private var position = position
    private var time = now

    val keys: Set<DeviceKey> get() = members.keys.toSet()

    val isEmpty: Boolean get() = members.isEmpty()

    /** Before the first player is ready there is nothing to follow. */
    val isMoving: Boolean
        get() = isPlaying && members.values.any { it.isReady && it.disconnectedAt == null } && members.values.none { it.isWaitedFor }

    operator fun get(key: DeviceKey): Member? = members[key]

    fun positionAt(now: Long): Duration = if (isMoving) position + (now - time).coerceAtLeast(0).milliseconds else position

    /** The position goes on from where it is, whatever [change] does to its movement. */
    private inline fun <T> change(
        now: Long,
        change: () -> T,
    ): T {
        position = positionAt(now)
        time = now
        return change()
    }

    fun join(
        key: DeviceKey,
        member: Member,
        now: Long,
    ) = change(now) { members[key] = member }

    /** Returns null when it wasn't a member. */
    fun leave(
        key: DeviceKey,
        now: Long,
    ): Member? = change(now) { members.remove(key) }

    fun disconnect(
        key: DeviceKey,
        now: Long,
    ) = change(now) {
        members[key]?.run {
            disconnectedAt = now
            // The player tells again after it has come back, until then the others go on.
            isReady = false
            isExpected = false
        }
    }

    fun reconnect(
        key: DeviceKey,
        now: Long,
    ) = change(now) { members[key]?.disconnectedAt = null }

    /** Returns whether it changed something. Reports about an older [revision] are too late. */
    fun report(
        key: DeviceKey,
        revision: Int,
        isReady: Boolean,
        now: Long,
    ): Boolean {
        val member = members[key] ?: return false
        if (revision != this.revision || member.isReady == isReady) return false
        change(now) {
            member.isReady = isReady
            if (isReady) member.isExpected = true else member.unreadySince = now
        }
        return true
    }

    /** Returns whether it changed something. Asking for it again means not to wait for the others anymore. */
    fun play(
        key: DeviceKey,
        now: Long,
    ): Boolean {
        val isWaiting = isPlaying && members.values.any { it.isWaitedFor }
        if (isPlaying && (!isWaiting || members[key]?.isReady != true)) return false
        change(now) {
            if (isWaiting) members.values.forEach { if (it.isWaitedFor) it.isExpected = false }
            isPlaying = true
            // Nobody is given up for the time in which the group was paused.
            members.values.forEach { if (it.isWaitedFor) it.unreadySince = now }
        }
        return true
    }

    /** Returns whether it changed something. */
    fun pause(now: Long): Boolean {
        if (!isPlaying) return false
        change(now) { isPlaying = false }
        return true
    }

    fun seek(
        position: Duration,
        now: Long,
    ) {
        this.position = position
        time = now
        startRevision(now)
    }

    /** @param files for each member, those without one leave. Returns their keys. */
    fun open(
        title: GroupTitle,
        files: Map<DeviceKey, MediaLinkId>,
        now: Long,
    ): Set<DeviceKey> {
        val removed = members.keys - files.keys
        members.keys.removeAll(removed)
        members.forEach { (key, member) -> member.mediaLinkId = files.getValue(key) }
        this.title = title
        isPlaying = true
        seek(Duration.ZERO, now)
        return removed
    }

    private fun startRevision(now: Long) {
        revision++
        members.values.forEach {
            it.isReady = false
            it.unreadySince = now
        }
    }

    /** Has to be called regularly. Returns null when nothing has changed, otherwise the members that are gone. */
    fun update(now: Long): Map<DeviceKey, Member>? {
        val gone = members.filterValues { member -> member.disconnectedAt?.let { now - it > MAX_DISCONNECTED.inWholeMilliseconds } == true }
        val late = members.values.filter { isPlaying && it.isWaitedFor && now - it.unreadySince > MAX_WAIT.inWholeMilliseconds }
        if (gone.isEmpty() && late.isEmpty()) return null
        change(now) {
            members.keys.removeAll(gone.keys)
            late.forEach { it.isExpected = false }
        }
        return gone
    }

    fun toWatchGroup(
        key: DeviceKey,
        now: Long,
    ) = WatchGroup(
        id = id,
        metadataId = title.metadataId,
        mediaLinkId = members.getValue(key).mediaLinkId,
        title = title.title,
        subtitle = title.subtitle,
        revision = revision,
        position = positionAt(now),
        time = now,
        isPlaying = isPlaying,
        isMoving = isMoving,
        members = members.map { (memberKey, member) ->
            GroupMember(
                name = member.name,
                device = member.device.takeIf { memberKey.userId == key.userId },
                isYou = memberKey == key,
                isConnected = member.disconnectedAt == null,
                isReady = member.isReady,
                isWaitedFor = member.isWaitedFor,
            )
        },
    )
}
