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

import anystream.acquisition.download.ClientDownload
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.download.DownloadClients
import anystream.db.AcquisitionDao
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.DownloadClientId
import anystream.models.DownloadProtocol
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val TAG = "anystream-"
private val NOT_IN_CLIENT = setOf(AcquisitionReason.REMOVED_IN_CLIENT, AcquisitionReason.CLIENT_DELETED)

/** Pages ask every few seconds. */
private val FRESH = 5.seconds

/** An unreachable client can take long to notice. */
private val FRESH_PROBLEM = 30.seconds

/** Without the client, nothing happens to these. */
private val RARELY_SEARCHED_STATES = setOf(AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION)
private val SEARCH_WAIT = 1.minutes

/** Finds a download in its client, also when a person changed its category. */
internal fun tagOf(id: AcquisitionId): String = TAG + id.value

internal class ClientAnswer(
    val connection: ConnectedDownloadClient,
    val askedAt: Instant,
    /** Those of the server that the client has. */
    val downloads: Map<AcquisitionId, ClientDownload>,
    /** Why the client couldn't be asked. */
    val problem: DownloadClientProblem? = null,
)

/** What the clients say about the downloads of the server. The tracker and pages share the answers. */
@SingleIn(ServerScope::class)
@Inject
class TrackedDownloads(
    private val clients: DownloadClients,
    private val dao: AcquisitionDao,
    private val clock: Clock,
) {
    private val answers = ConcurrentHashMap<DownloadClientId, ClientAnswer>()
    private val locks = ConcurrentHashMap<DownloadClientId, Mutex>()

    /** When downloads were looked for that nothing depends on, and weren't there. */
    private val searches = ConcurrentHashMap<AcquisitionId, Instant>()

    /** Always asks the client. */
    internal suspend fun ask(
        connection: ConnectedDownloadClient,
        acquisitions: List<AcquisitionRow>,
    ): ClientAnswer {
        val answer = try {
            ClientAnswer(connection, clock.now(), find(connection, acquisitions))
        } catch (e: DownloadClientException) {
            ClientAnswer(connection, clock.now(), emptyMap(), e.problem)
        }
        answers[connection.settings.id] = answer
        return answer
    }

    /** Of all clients that are turned on, asked only when the last answer is too old. */
    internal suspend fun findRecent(): List<ClientAnswer> {
        val connections = clients.findEnabled()
        val acquisitions = dao.findTracked().groupBy { it.clientId }
        return coroutineScope {
            connections.map { async { findRecent(it, acquisitions[it.settings.id].orEmpty()) } }.awaitAll()
        }
    }

    private suspend fun findRecent(
        connection: ConnectedDownloadClient,
        acquisitions: List<AcquisitionRow>,
    ): ClientAnswer =
        locks.getOrPut(connection.settings.id) { Mutex() }.withLock {
            answers[connection.settings.id]?.takeIf { it.connection === connection && it.isFresh() } ?: ask(connection, acquisitions)
        }

    private fun ClientAnswer.isFresh(): Boolean = (clock.now() - askedAt).absoluteValue < if (problem == null) FRESH else FRESH_PROBLEM

    /** Without asking. */
    internal fun findLast(acquisition: AcquisitionRow): ClientDownload? =
        acquisition.clientId
            ?.let { answers[it] }
            ?.downloads
            ?.get(acquisition.id)

    private suspend fun find(
        connection: ConnectedDownloadClient,
        acquisitions: List<AcquisitionRow>,
    ): Map<AcquisitionId, ClientDownload> {
        val found = HashMap<AcquisitionId, ClientDownload>()

        fun match(downloads: List<ClientDownload>) =
            acquisitions.filter { it.id !in found }.forEach { acquisition ->
                downloads.findFor(acquisition)?.let { found[acquisition.id] = it }
            }
        match(connection.ask { list(onlyOwn = true) })

        // Borrowed ones, and those that were moved to another category.
        searches.keys.retainAll { id -> id !in found }
        val others = acquisitions.filter { it.id !in found && it.canBeInClient && !it.wasJustSearched() }
        val keys = others.mapNotNull { it.clientKey }.toSet()
        val hashes = others.filter { it.clientKey != null }.mapNotNull { it.infoHash }.toSet()
        if (keys.isNotEmpty()) match(connection.ask { find(ids = keys, infoHashes = hashes) })
        for (acquisition in others) {
            if (acquisition.id !in found && !acquisition.isBorrowed) match(connection.ask { find(tag = tagOf(acquisition.id)) })
        }
        others.filter { it.id !in found && it.state in RARELY_SEARCHED_STATES }.forEach { searches[it.id] = clock.now() }
        return found
    }

    private fun AcquisitionRow.wasJustSearched(): Boolean {
        if (state !in RARELY_SEARCHED_STATES) return false
        val last = searches[id] ?: return false
        return (clock.now() - last).absoluteValue < SEARCH_WAIT
    }
}

private val AcquisitionRow.canBeInClient: Boolean
    get() = when (state) {
        AcquisitionState.SENDING -> sendCount > 0
        AcquisitionState.NEEDS_ATTENTION -> clientKey != null && reason !in NOT_IN_CLIENT
        else -> clientKey != null || sendCount > 0
    }

/**
 * By the tag first, as the hash of a torrent can change when its metadata arrives. As long as the client hasn't confirmed it, one
 * with the same hash belongs to somebody else.
 */
private fun List<ClientDownload>.findFor(acquisition: AcquisitionRow): ClientDownload? {
    val tag = tagOf(acquisition.id)
    val tagged = filter { tag in it.tags }
    val key = acquisition.clientKey
    tagged.firstOrNull { it.id == key }?.let { return it }
    tagged.firstOrNull { it.hasHashOf(acquisition) }?.let { return it }
    // Only Usenet has several of its own, when one was sent twice.
    val isUsenet = acquisition.protocol == DownloadProtocol.USENET
    tagged.singleOrNull { isUsenet || it.canBe(acquisition) }?.let { return it }
    if (isUsenet && tagged.isNotEmpty()) return tagged.first()
    if (key == null) return null
    return firstOrNull { it.id == key } ?: firstOrNull { it.hasHashOf(acquisition) }
}

/**
 * Whether a torrent with the tag is the one of [acquisition], as a person can give the tag to another one. The hash only changes
 * as long as the files of a magnet link aren't known.
 */
internal fun ClientDownload.canBe(acquisition: AcquisitionRow): Boolean {
    val isHashFinal = acquisition.clientKey != null && (acquisition.sizeBytes ?: 0) > 0
    return !isHashFinal || id == acquisition.clientKey || hasHashOf(acquisition)
}

private fun ClientDownload.hasHashOf(acquisition: AcquisitionRow): Boolean =
    acquisition.clientKey in infoHashes || acquisition.infoHash in infoHashes
