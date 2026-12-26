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

    /** Like [fetch], for a provider that would otherwise answer with an older copy. */
    suspend fun fetchCurrent(remoteId: RemoteId): WorkerOutcome<ProviderRecord> = fetch(remoteId)

    suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes>
}
