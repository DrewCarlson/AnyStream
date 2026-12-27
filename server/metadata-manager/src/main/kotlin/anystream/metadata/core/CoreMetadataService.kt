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
package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.commands.flatMap
import anystream.di.ServerScope
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderOrders
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.RemoteId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.slf4j.LoggerFactory

/**
 * Orchestrator only. Resolves a provider for a query / remote id, calls into
 * it for DTOs, then hands the resulting [anystream.metadata.core.api.ProviderRecord]
 * to [MetadataWriter]. Image downloads are deferred; the returned mutation
 * carries a list of [PendingImageDownload]s that Step 7 wiring will route to
 * a `FETCH_IMAGE` worker.
 *
 * See plan §2.6.
 */
@SingleIn(ServerScope::class)
@Inject
class CoreMetadataService(
    private val chain: ProviderChain,
    private val writer: MetadataWriter,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * Run the provider chain and return merged matches per [ProviderChain.mergePolicy].
     * Users who choose a title see the matches of all providers. The server itself only asks the
     * next one when the one before answered and knows nothing, so a match never depends on the network.
     */
    suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
        val providers = chain.walk(query.mediaKind, providerId = null)
        if (providers.isEmpty()) {
            return WorkerOutcome.Failure.UnsupportedMediaKind
        }
        val collected = ArrayList<List<ProviderMatch>>()
        var failure: WorkerOutcome.Failure? = null
        for (provider in providers) {
            val outcome = provider.search(query)
            if (outcome is WorkerOutcome.Success) {
                if (outcome.value.isNotEmpty()) {
                    collected.add(outcome.value)
                    if (query.firstResultOnly) {
                        when (chain.mergePolicy) {
                            MergePolicy.FirstResponderWins,
                            MergePolicy.LocalOverridesRemote,
                            -> return outcome
                        }
                    }
                }
            } else {
                failure = outcome as WorkerOutcome.Failure
                logger.debug("Provider {} search failed: {}", provider.id, outcome)
                if (query.firstResultOnly) return failure
            }
        }
        if (collected.isEmpty() && failure != null) return failure
        return WorkerOutcome.Success(collected.alternate())
    }

    /** The best of each list first, because only the start of the result is shown. */
    private fun <T> List<List<T>>.alternate(): List<T> =
        (0 until (maxOfOrNull { it.size } ?: 0)).flatMap { index -> mapNotNull { it.getOrNull(index) } }

    /**
     * Resolve the provider for [remoteId], fetch the full record, and persist
     * it via [MetadataWriter]. Image downloads are deferred via
     * [MetadataMutation.pendingImages]. A show is fetched in the order that it is meant to have.
     *
     * @param isCurrent whether the provider has to look for changes instead of using an older copy.
     */
    suspend fun import(
        remoteId: RemoteId,
        isCurrent: Boolean = false,
    ): WorkerOutcome<MetadataMutation> {
        val provider: MetadataProvider = chain.resolve(remoteId)
            ?: return WorkerOutcome.Failure.ProviderFailure(
                providerId = remoteId.provider,
                cause = NoSuchElementException("No provider configured for ${remoteId.provider}"),
            )
        while (true) {
            val order = writer.findOrder(remoteId)
            val fetched = when {
                order != null -> provider.fetchInOrder(remoteId, order, isCurrent)
                isCurrent -> provider.fetchCurrent(remoteId)
                else -> provider.fetch(remoteId)
            }
            val written = fetched.flatMap { record -> writer.write(record, provider.id) }
            // Whoever changed the order meanwhile relies on this import.
            if (written !is WorkerOutcome.Success || writer.findOrder(remoteId) == order) return written
        }
    }

    /** Only looks at a title, nothing is stored. */
    suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> =
        chain.resolve(remoteId)?.fetch(remoteId) ?: WorkerOutcome.Failure.UnsupportedMediaKind

    /** See [MetadataProvider.findOrders]. */
    suspend fun findOrders(showId: RemoteId): WorkerOutcome<ProviderOrders?> =
        chain.resolve(showId)?.findOrders(showId) ?: WorkerOutcome.Success(null)
}
