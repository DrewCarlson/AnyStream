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
package anystream.client.downloads

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.api.AudiobookProgress
import anystream.models.api.DownloadCheck
import anystream.models.api.PlaybackProgress
import kotlinx.serialization.Serializable
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val COMPLETE_PERCENT = .9

/** Like on the server, where the same history entry continues after a break. */
private val MAX_BREAK = 30.minutes

/** Longer pauses between two positions were none of playing. */
private val MAX_UPDATE_INTERVAL = 15.seconds

internal val PlaybackProgress.isComplete: Boolean get() = runtime.isPositive() && position / runtime >= COMPLETE_PERCENT

/** What a user played on this device, and what the server said about the same files. */
@Serializable
internal data class OfflineProgress(
    val entries: List<Entry> = emptyList(),
    /** Of the server when it was asked last. */
    val positions: Map<MediaLinkId, Position> = emptyMap(),
    /** In the books on this device. */
    val books: Map<MetadataId, AudiobookProgress> = emptyMap(),
) {
    /** @param isSent it is kept for a while as it can continue. */
    @Serializable
    data class Entry(
        val progress: PlaybackProgress,
        val isSent: Boolean = false,
    )

    @Serializable
    data class Position(
        val position: Duration,
        val updatedAt: Instant,
    )

    val unsent: List<PlaybackProgress> get() = entries.filterNot(Entry::isSent).map(Entry::progress)

    fun onlyUnsent() = OfflineProgress(entries.filterNot(Entry::isSent))

    fun positionOf(mediaLinkId: MediaLinkId): Duration? = findLatest(mediaLinkId)?.position

    /** Null when it was never played or was watched to the end. */
    fun findLatest(mediaLinkId: MediaLinkId): Position? {
        val own = unsent.filter { it.mediaLinkId == mediaLinkId }.maxByOrNull(PlaybackProgress::updatedAt)
        return if (own == null) positions[mediaLinkId] else Position(own.position, own.updatedAt).takeUnless { own.isComplete }
    }

    fun findContinuable(
        mediaLinkId: MediaLinkId,
        now: Instant,
    ): PlaybackProgress? =
        entries
            .map(Entry::progress)
            .filter { it.mediaLinkId == mediaLinkId && !it.isComplete && (now - it.updatedAt).absoluteValue <= MAX_BREAK }
            .maxByOrNull(PlaybackProgress::updatedAt)

    fun with(progress: PlaybackProgress) = copy(entries = entries.filterNot { it.progress.isSameAs(progress) } + Entry(progress))

    /** What was added or has grown since then still has to be sent. */
    fun markSent(
        sent: Collection<PlaybackProgress>,
        now: Instant,
    ): OfflineProgress {
        val received = sent.toSet()
        val latest = received.sortedBy { it.updatedAt }.associateBy { it.mediaLinkId }
        return copy(
            entries = entries
                .map { if (it.progress in received) it.copy(isSent = true) else it }
                .filterNot { it.isSent && (now - it.progress.updatedAt).absoluteValue > MAX_BREAK },
            positions = positions - latest.keys +
                latest.filterValues { !it.isComplete }.mapValues { (_, last) -> Position(last.position, last.updatedAt) },
        )
    }

    fun with(checks: List<DownloadCheck>): OfflineProgress {
        val known = checks.mapNotNull { check -> check.playbackState?.let { check.mediaLinkId to it.toPosition() } }
        return copy(positions = positions - checks.map { it.mediaLinkId }.toSet() + known)
    }

    private fun PlaybackState.toPosition() = Position(position, updatedAt)

    private fun PlaybackProgress.isSameAs(other: PlaybackProgress) = mediaLinkId == other.mediaLinkId && startedAt == other.startedAt
}

/** Turns the positions of a player into entries. */
internal class OfflineRecorder(
    private val mediaLinkId: MediaLinkId,
    private val runtime: Duration,
    private var position: Duration,
    /** To continue, null for a new entry. */
    private var current: PlaybackProgress?,
    private val clock: Clock,
    private val timeSource: TimeSource,
) {
    private var updated: TimeMark = timeSource.markNow()
    private var hasPlayedEnd = false
    private var hasMoved = false

    /** @return what to store, null while the position is where it was at the start. */
    fun update(newPosition: Duration): PlaybackProgress? {
        if (newPosition == position) return current.takeIf { hasMoved }
        hasMoved = true
        // The position moves faster than the time after seeking or at a higher speed, and slower after a pause.
        val elapsed = updated.elapsedNow().coerceIn(ZERO, MAX_UPDATE_INTERVAL)
        val watched = (newPosition - position).coerceIn(ZERO, elapsed)
        val previous = current
        val wasComplete = previous?.isComplete == true
        val isAtEnd = newPosition / runtime >= COMPLETE_PERCENT
        val now = clock.now()
        // The credits after a pause still belong to what was finished before it.
        val hadBreak = previous != null && now - previous.updatedAt > MAX_BREAK && !(wasComplete && isAtEnd)
        val isRestarted = hadBreak || (wasComplete && hasPlayedEnd && !isAtEnd)
        updated = timeSource.markNow()
        position = newPosition

        val entry = previous?.takeUnless { isRestarted }
            ?: PlaybackProgress(mediaLinkId, now - watched, now, newPosition, runtime, watched = ZERO)
        if (isRestarted) hasPlayedEnd = false
        return entry
            .copy(
                position = newPosition,
                watched = entry.watched + watched,
                // The clock can have been changed, and the server ignores what isn't newer.
                updatedAt = maxOf(now, entry.updatedAt),
            ).also {
                if (wasComplete && it.isComplete && watched > ZERO) hasPlayedEnd = true
                current = it
            }
    }
}
