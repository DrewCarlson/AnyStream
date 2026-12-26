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
import anystream.db.MetadataDao
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderImageSource
import anystream.models.Metadata
import anystream.models.RemoteId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/** A picture that a title could have, which is only loaded when somebody chooses it. */
class Artwork(
    val image: ProviderImageSource,
    /** Of a picture next to the files. */
    val localPath: String? = null,
    /** Null when it can't be loaded. */
    val load: suspend () -> ByteArray?,
)

/** Knows pictures to choose from, like a metadata provider or the folders of the files. */
interface ArtworkSource {
    /** Empty for titles it knows nothing about, null when it doesn't answer. It can also throw any exception then. */
    suspend fun find(title: Metadata): List<Artwork>?
}

/** The pictures that the metadata provider has for movies, shows, seasons and episodes. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<ArtworkSource>())
@Inject
class ProviderArtwork(
    private val chain: ProviderChain,
    private val metadataDao: MetadataDao,
) : ArtworkSource {
    override suspend fun find(title: Metadata): List<Artwork>? {
        val root = title.rootId?.let { metadataDao.find(it) } ?: title
        val rootId = root.remoteId?.let(RemoteId::parse) ?: return emptyList()
        val remoteId = title.remoteId?.let(RemoteId::parse) ?: return emptyList()
        val provider = chain.resolve(rootId) ?: return emptyList()
        val found = provider.findImages(remoteId, rootId) as? WorkerOutcome.Success ?: return null
        return found.value.map { image ->
            Artwork(image) { (provider.fetchImageBytes(image) as? WorkerOutcome.Success)?.value?.bytes }
        }
    }
}
