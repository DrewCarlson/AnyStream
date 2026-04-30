package anystream.metadata.core.api

import anystream.commands.WorkerOutcome
import anystream.models.MediaKind
import anystream.models.RemoteId

/**
 * The DTO-only provider contract.
 *
 * Providers never write to the database, never touch on-disk image stores,
 * and never throw. Persistence is the job of the metadata-manager core.
 *
 * See `docs/development/library-and-metadata-architecture-plan.md` §2.6.
 */
interface MetadataProvider {

    val id: ProviderId

    val mediaKinds: Set<MediaKind>

    suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>>

    suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord>

    suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes>
}
