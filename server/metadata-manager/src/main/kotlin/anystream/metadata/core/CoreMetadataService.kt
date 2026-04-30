package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.commands.flatMap
import anystream.di.ServerScope
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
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
     * Today both policies behave identically since the chain has a single entry.
     */
    suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
        val providers = chain.walk(query.mediaKind, providerId = null)
        if (providers.isEmpty()) {
            return WorkerOutcome.Failure.UnsupportedMediaKind
        }
        val collected = ArrayList<ProviderMatch>()
        for (provider in providers) {
            val outcome = provider.search(query)
            if (outcome is WorkerOutcome.Success) {
                if (outcome.value.isNotEmpty()) {
                    collected += outcome.value
                    when (chain.mergePolicy) {
                        MergePolicy.FirstResponderWins,
                        MergePolicy.LocalOverridesRemote,
                        -> return WorkerOutcome.Success(collected)
                    }
                }
            } else {
                logger.debug("Provider {} search failed: {}", provider.id, outcome)
            }
        }
        return WorkerOutcome.Success(collected)
    }

    /**
     * Resolve the provider for [remoteId], fetch the full record, and persist
     * it via [MetadataWriter]. Image downloads are deferred via
     * [MetadataMutation.pendingImages].
     */
    suspend fun import(remoteId: RemoteId): WorkerOutcome<MetadataMutation> {
        val provider: MetadataProvider = chain.resolve(remoteId)
            ?: return WorkerOutcome.Failure.ProviderFailure(
                providerId = remoteId.provider,
                cause = NoSuchElementException("No provider configured for ${remoteId.provider}"),
            )
        return provider.fetch(remoteId).flatMap { record ->
            writer.write(record, provider.id)
        }
    }
}
