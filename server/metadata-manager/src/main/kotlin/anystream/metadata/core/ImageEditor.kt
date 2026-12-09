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
import anystream.metadata.core.MetadataImageStore.Companion.shown
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.RemoteId
import anystream.models.api.ChooseImageBody
import anystream.models.api.ImageOption
import anystream.models.api.ImageOptionsResponse
import anystream.models.api.ImageOrigin
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.seconds

private val PROVIDER_TIMEOUT = 15.seconds

/** Lets users choose the pictures of a title. */
@SingleIn(ServerScope::class)
@Inject
class ImageEditor(
    private val store: MetadataImageStore,
    private val chain: ProviderChain,
    private val metadataDao: MetadataDao,
) {
    /** What the title can have a picture for. */
    fun typesOf(title: Metadata): List<ImageType> =
        when (title.mediaType) {
            MediaType.MOVIE, MediaType.TV_SHOW -> listOf(ImageType.POSTER, ImageType.BACKDROP)

            MediaType.TV_SEASON, MediaType.TV_EPISODE -> listOf(ImageType.POSTER)

            // Their covers come from the files.
            MediaType.MUSIC_ARTIST, MediaType.MUSIC_ALBUM, MediaType.MUSIC_TRACK, MediaType.AUDIOBOOK, MediaType.BOOK -> emptyList()
        }

    suspend fun findOptions(title: Metadata): ImageOptionsResponse {
        val types = typesOf(title)
        val provided = findProvided(title)
        val images = store.findAll(title.id).filter { it.type in types }
        val present = withContext(Dispatchers.IO) { images.filter { it.path.exists() } }
        val options = types.flatMap { type ->
            val stored = present.filter { it.type == type }
            val shown = present.shown(type)
            val urls = provided
                ?.sources
                .orEmpty()
                .filter { it.imageType == type }
                .map { it.remoteUrl }
                .distinct()
            // A picture keeps its place when it is chosen, so that the focus stays on it.
            val (listed, others) = stored.partition { it.sourceUrl in urls }
            val listedByUrl = listed.groupBy { it.sourceUrl }

            fun StoredImage.toOption() =
                ImageOption(
                    type = type,
                    origin = when {
                        localPath != null -> ImageOrigin.LOCAL
                        source == USER_IMAGE && sourceUrl == null -> ImageOrigin.UPLOAD
                        else -> ImageOrigin.PROVIDER
                    },
                    id = hash,
                    width = width,
                    height = height,
                    isShown = this === shown,
                )
            others.map { it.toOption() } + urls.flatMap { url ->
                listedByUrl[url]?.map { it.toOption() } ?: listOf(ImageOption(type, ImageOrigin.PROVIDER, url = url))
            }
        }
        return ImageOptionsResponse(
            types = types,
            options = options,
            chosenTypes = images.filter { it.isSelected }.map { it.type }.toSet(),
            isComplete = provided != null,
        )
    }

    /** False when the picture isn't one of [findOptions] or can't be loaded. */
    suspend fun choose(
        title: Metadata,
        type: ImageType,
        choice: ChooseImageBody,
    ): Boolean {
        choice.id?.let { return store.select(title.id, type, it) }
        // The server only opens addresses that the provider gave it.
        val provided = findProvided(title) ?: return false
        val source = provided.sources.firstOrNull { it.imageType == type && it.remoteUrl == choice.url } ?: return false
        val bytes = withTimeoutOrNull(PROVIDER_TIMEOUT) { provided.provider?.fetchImageBytes(source)?.valueOrNull() } ?: return false
        return save(title, type, bytes.bytes, source.remoteUrl)
    }

    /** False when [bytes] aren't a picture that can be used. */
    suspend fun upload(
        title: Metadata,
        type: ImageType,
        bytes: ByteArray,
    ): Boolean = save(title, type, bytes, sourceUrl = null)

    /** Shows the picture again that the title has when nobody chooses one. */
    suspend fun reset(
        title: Metadata,
        type: ImageType,
    ) {
        store.select(title.id, type, hash = null)
    }

    private suspend fun save(
        title: Metadata,
        type: ImageType,
        bytes: ByteArray,
        sourceUrl: String?,
    ): Boolean {
        val picture = withContext(Dispatchers.IO) { readPicture(bytes) } ?: return false
        return store.save(title.id, type, picture, USER_IMAGE, sourceUrl) is WorkerOutcome.Success &&
            store.select(title.id, type, MetadataImageStore.sha256Hex(bytes))
    }

    private class Provided(
        val provider: MetadataProvider?,
        val sources: List<ProviderImageSource>,
    )

    /** Null when the provider doesn't answer. */
    private suspend fun findProvided(title: Metadata): Provided? {
        val root = title.rootId?.let { metadataDao.find(it) } ?: title
        val rootId = root.remoteId?.let(RemoteId::parse) ?: return Provided(null, emptyList())
        val provider = chain.resolve(rootId) ?: return Provided(null, emptyList())
        val record = withTimeoutOrNull(PROVIDER_TIMEOUT) { provider.fetch(rootId).valueOrNull() } ?: return null
        return Provided(provider, record.imagesOf(title.remoteId.orEmpty()))
    }

    private fun ProviderRecord.imagesOf(remoteId: String): List<ProviderImageSource> =
        when (this) {
            is ProviderRecord.Movie -> {
                images
            }

            is ProviderRecord.TvShow -> {
                if (this.remoteId.canonical ==
                    remoteId
                ) {
                    images
                } else {
                    seasons.firstNotNullOfOrNull { it.imagesOf(remoteId).ifEmpty { null } }.orEmpty()
                }
            }

            is ProviderRecord.TvSeason -> {
                if (this.remoteId.canonical ==
                    remoteId
                ) {
                    images
                } else {
                    episodes.firstNotNullOfOrNull { it.imagesOf(remoteId).ifEmpty { null } }.orEmpty()
                }
            }

            is ProviderRecord.TvEpisode -> {
                images.takeIf { this.remoteId.canonical == remoteId }.orEmpty()
            }
        }

    private fun <T> WorkerOutcome<T>.valueOrNull(): T? = (this as? WorkerOutcome.Success)?.value
}
