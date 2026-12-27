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
package anystream.db.statistics

import anystream.db.changedHistoryTitles
import anystream.models.UserId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Names, genres and what is done outside of the history are read again after this time. */
private val MAX_AGE = 10.minutes

/** Of all histories that are kept, about 100 MB. */
private const val MAX_ROWS = 2_000_000
private const val MAX_HISTORIES = 50

/** Keeps the histories that were read last, as people look at many views after each other. */
internal class PlayStore(
    private val db: DSLContext,
    private val timeSource: TimeSource,
) {
    private class Entry {
        /** The same history is only read once at a time. */
        val mutex = Mutex()
        var plays: Plays? = null
        var version: HistoryVersion? = null
        var loadedAt: TimeMark? = null
    }

    /** The one that was used last is the last. */
    private val entries = LinkedHashMap<UserId?, Entry>()

    /** All that [userId] played, or the videos of all users if it is null. It is never older than the call. */
    suspend fun find(userId: UserId?): Plays {
        val entry = synchronized(entries) {
            (entries.remove(userId) ?: Entry()).also { entries[userId] = it }
        }
        val plays = entry.mutex.withLock { entry.update(userId) }
        synchronized(entries) { removeOldest() }
        return plays
    }

    private suspend fun Entry.update(userId: UserId?): Plays =
        withContext(Dispatchers.IO) {
            db.connectionResult { connection ->
                val loader = PlayLoader(connection, userId)
                val current = loader.readVersion(changedHistoryTitles.get())
                val updated = findKnown(current)?.let { loader.update(it, current.countNew(version!!)) }
                if (updated == null) loadedAt = timeSource.markNow()
                (updated ?: PlayLoader(connection, userId).load()).also {
                    plays = it
                    version = current
                }
            }
        }

    /** What can still be used of it. */
    private fun Entry.findKnown(current: HistoryVersion): Plays? {
        val isOld = (loadedAt?.elapsedNow() ?: MAX_AGE) >= MAX_AGE
        val added = version?.let(current::countNew)
        return if (isOld || added == null || added < 0) null else plays
    }

    /** Null when it has to be read again. */
    private fun PlayLoader.update(
        known: Plays,
        added: Long?,
    ): Plays? {
        val newer = loadAfter(known)
        val updated = known.with(readChanges(known))
        // Otherwise something was also removed, or it can be the same as something that was imported.
        if (newer.size.toLong() != added || known.hasImportedNear(newer)) return null
        return updated + newer
    }

    private fun Plays.hasImportedNear(newer: Plays): Boolean {
        if (newer.size == 0) return false
        val since = newer.start.first() - SAME_PLAY.inWholeMilliseconds
        for (row in size - 1 downTo 0) if (isFrom(row, PlaySource.IMPORTED) && endOf(row) >= since) return true
        return false
    }

    private fun removeOldest() {
        var rows = entries.values.sumOf { it.plays?.size ?: 0 }
        for ((userId, entry) in entries.entries.map { it.key to it.value }.dropLast(1)) {
            if (rows <= MAX_ROWS && entries.size <= MAX_HISTORIES) return
            rows -= entry.plays?.size ?: 0
            entries.remove(userId)
        }
    }
}
