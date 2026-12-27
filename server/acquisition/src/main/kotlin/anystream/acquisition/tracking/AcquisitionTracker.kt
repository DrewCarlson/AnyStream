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
package anystream.acquisition.tracking

import anystream.acquisition.AcquisitionChange
import anystream.acquisition.AcquisitionStates
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.importing.Importer
import anystream.db.AcquisitionDao
import anystream.di.ServerScope
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val ACTIVE_WAIT = 5.seconds

/** Until a client shows that a download loads which was just started. */
private val STARTING_WAIT = 1.seconds

/** While everything is only seeding, or nothing is there at all. */
private val IDLE_WAIT = 1.minutes

/**
 * Sends downloads to the clients and follows them until their data is there, then again from the end of the import until they
 * are removed.
 */
@SingleIn(ServerScope::class)
@Inject
class AcquisitionTracker(
    private val dao: AcquisitionDao,
    private val states: AcquisitionStates,
    private val clients: DownloadClients,
    private val downloads: TrackedDownloads,
    private val steps: DownloadSteps,
    private val importer: Importer,
    private val scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val isRunning = AtomicBoolean()
    private val calls = Channel<Unit>(Channel.CONFLATED)
    private val polling = Mutex()

    @Volatile
    private var isActive = false

    /** Goes on where it was before the server was stopped, and keeps running. Does nothing when it runs already. */
    fun start() {
        if (!isRunning.compareAndSet(false, true)) return
        scope.launch(Dispatchers.Default) {
            // An import has ended, whose download isn't needed anymore, or a person has said what the files are.
            launch { states.changes.collect { if (it.acquisition.clientRemoval != null || it.isAssigned || it.isImported) wake() } }
            launch { clients.changes.collect { wake() } }
            while (true) {
                try {
                    poll()
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    // Whatever it was, all downloads would stand still without the next round.
                    logger.error("The downloads can't be followed: {}", e::class.simpleName)
                }
                val wait = when {
                    steps.takeStarted() -> STARTING_WAIT
                    isActive -> ACTIVE_WAIT
                    else -> IDLE_WAIT
                }
                withTimeoutOrNull(wait) { calls.receive() }
            }
        }
    }

    /** Asks the clients right away instead of waiting for the next time. */
    fun wake() {
        calls.trySend(Unit)
    }

    /** One round. [start] repeats it, tests call it themselves. */
    internal suspend fun poll() =
        polling.withLock {
            val acquisitions = dao.findTracked()
            steps.keepOnly(acquisitions.map { it.id }.toSet())
            acquisitions.filter { it.state == AcquisitionState.IMPORTING }.forEach { importer.resume(it.id) }
            val groups = groupByConnection(acquisitions)
            coroutineScope {
                groups.forEach { (connection, group) ->
                    // One that doesn't answer doesn't stop the other.
                    launch {
                        if (connection == null) {
                            group.forEach { steps.followWithoutClient(it) }
                        } else {
                            steps.follow(downloads.ask(connection, group), group)
                        }
                    }
                }
            }
            isActive = dao.findTracked().any { it.state in CLIENT_STATES && !it.isSuperseded }
        }

    /** New downloads go to the client that is turned on now, all others stay where they are. */
    private suspend fun groupByConnection(acquisitions: List<AcquisitionRow>): Map<ConnectedDownloadClient?, List<AcquisitionRow>> {
        val byId = acquisitions.mapNotNull { it.clientId }.distinct().associateWith { clients.find(it) }
        val unsent = acquisitions.filter { it.state == AcquisitionState.SENDING }
        val enabled = unsent.map { it.protocol }.distinct().associateWith { clients.findEnabled(it) }
        return acquisitions.groupBy { acquisition ->
            val isUnsent = acquisition.state == AcquisitionState.SENDING
            val present = if (isUnsent && acquisition.sendCount == 0) null else acquisition.clientId?.let(byId::get)
            present ?: if (isUnsent) enabled[acquisition.protocol] else null
        }
    }
}

/** A torrent that isn't seeded can go now. */
private val AcquisitionChange.isImported: Boolean
    get() = previous == AcquisitionState.IMPORTING && acquisition.state == AcquisitionState.SEEDING

private val AcquisitionChange.isAssigned: Boolean
    get() = previous == AcquisitionState.NEEDS_ATTENTION && acquisition.state == AcquisitionState.CHECKING
