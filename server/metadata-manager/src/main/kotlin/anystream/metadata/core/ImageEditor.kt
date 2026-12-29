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
import anystream.di.ServerScope
import anystream.metadata.core.MetadataImageStore.Companion.shown
import anystream.metadata.providers.wire.WireMappers
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.api.ChooseImageBody
import anystream.models.api.ImageOption
import anystream.models.api.ImageOptionsResponse
import anystream.models.api.ImageOrigin
import anystream.models.isSameLanguage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.seconds

private val SOURCE_TIMEOUT = 15.seconds
private val PICTURE_TIMEOUT = 30.seconds

/** Of each type. Popular titles have hundreds, nobody looks at all of them. */
private const val MAX_FOUND = 100

private const val TMDB_PICTURES = "https://image.tmdb.org/t/p/"

/** Lets users choose the pictures of a title. */
@SingleIn(ServerScope::class)
@Inject
class ImageEditor(
    private val store: MetadataImageStore,
    private val sources: Set<ArtworkSource>,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** What the title can have a picture for. */
    fun typesOf(title: Metadata): List<ImageType> =
        when (title.mediaType) {
            MediaType.MOVIE, MediaType.TV_SHOW -> listOf(ImageType.POSTER, ImageType.BACKDROP, ImageType.LOGO)

            MediaType.TV_SEASON, MediaType.TV_EPISODE,
            MediaType.MUSIC_ARTIST, MediaType.MUSIC_ALBUM,
            MediaType.AUDIOBOOK, MediaType.BOOK,
            -> listOf(ImageType.POSTER)

            // They are shown with the cover of their album.
            MediaType.MUSIC_TRACK -> emptyList()
        }

    /** @param languages of the user, the preferred one first. */
    suspend fun findOptions(
        title: Metadata,
        languages: List<String> = emptyList(),
    ): ImageOptionsResponse {
        val types = typesOf(title)
        val (found, isComplete) = findArtwork(title)
        val images = store.findAll(title.id).filter { it.type in types }
        val present = withContext(Dispatchers.IO) { images.filter { it.path.exists() } }
        val options = types.flatMap { type ->
            val stored = present.filter { it.type == type }
            // Artists without a picture that was found or chosen are shown with the cover of an album.
            val shown = present.shown(type)?.takeIf {
                it.isSelected || it.source.value == WireMappers.PROVIDER || title.mediaType != MediaType.MUSIC_ARTIST
            }
            val artwork = found
                .filter { it.image.imageType == type }
                .distinctBy { it.image.remoteUrl }
                .sortedFor(type, languages)
            // A picture keeps its place when it is chosen, so that the focus stays on it.
            val storedByArtwork = artwork.associateWith { option -> stored.filter { it.isSameAs(option) } }
            val listed = storedByArtwork.values.flatten().toSet()
            val others = stored.filter { it !in listed }.map { it.toOption(isShown = it === shown) }
            var added = 0
            others + storedByArtwork.flatMap { (option, copies) ->
                when {
                    copies.isNotEmpty() -> copies.map { it.toOption(isShown = it === shown, artwork = option) }
                    added++ < MAX_FOUND -> listOf(option.toOption())
                    else -> emptyList()
                }
            }
        }
        return ImageOptionsResponse(
            types = types,
            options = options.distinctBy { Triple(it.type, it.id, it.url) },
            chosenTypes = images.filter { it.isSelected }.map { it.type }.toSet(),
            isComplete = isComplete,
        )
    }

    /** False when the picture isn't one of [findOptions] or can't be loaded. */
    suspend fun choose(
        title: Metadata,
        type: ImageType,
        choice: ChooseImageBody,
    ): Boolean {
        choice.id?.let { return store.select(title.id, type, it) }
        val url = choice.url ?: return false
        // The server only opens what it found itself.
        val artwork = findArtwork(title).first.firstOrNull { it.image.imageType == type && it.image.remoteUrl == url } ?: return false
        val bytes = withTimeoutOrNull(PICTURE_TIMEOUT) { artwork.load() } ?: return false
        return save(title, type, bytes, url, artwork.image.credit)
    }

    /** False when [bytes] aren't a picture that can be used. */
    suspend fun upload(
        title: Metadata,
        type: ImageType,
        bytes: ByteArray,
    ): Boolean = save(title, type, bytes, sourceUrl = null, credit = null)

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
        credit: String?,
    ): Boolean {
        val picture = withContext(Dispatchers.IO) { readPicture(bytes) } ?: return false
        return store.save(title.id, type, picture, USER_IMAGE, sourceUrl, credit) is WorkerOutcome.Success &&
            store.select(title.id, type, MetadataImageStore.sha256Hex(bytes))
    }

    /** Asks all sources at once. False when one of them didn't answer. */
    private suspend fun findArtwork(title: Metadata): Pair<List<Artwork>, Boolean> {
        val answers = coroutineScope {
            sources.map { source -> async { withTimeoutOrNull(SOURCE_TIMEOUT) { ask(source, title) } } }.awaitAll()
        }
        // Those next to the files first.
        return answers.filterNotNull().flatten().sortedBy { it.localPath == null } to answers.none { it == null }
    }

    private suspend fun ask(
        source: ArtworkSource,
        title: Metadata,
    ): List<Artwork>? =
        try {
            source.find(title)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.debug("Couldn't find the artwork of {}", title.id, e)
            null
        }
}

private fun StoredImage.isSameAs(artwork: Artwork): Boolean =
    if (localPath != null && localPath == artwork.localPath) {
        true
    } else {
        sourceUrl != null && listOfNotNull(artwork.image.remoteUrl, artwork.image.thumbnailUrl).any { isSamePicture(it, sourceUrl) }
    }

/** TMDB has every picture in several sizes, all with the same name. */
private fun isSamePicture(
    url: String,
    other: String,
): Boolean {
    if (url == other) return true
    val areOfTmdb = url.startsWith(TMDB_PICTURES) && other.startsWith(TMDB_PICTURES)
    return areOfTmdb && url.substringAfterLast('/') == other.substringAfterLast('/')
}

private fun StoredImage.toOption(
    isShown: Boolean,
    artwork: Artwork? = null,
) = ImageOption(
    type = type,
    origin = when {
        isFromFiles -> ImageOrigin.LOCAL
        source == USER_IMAGE && sourceUrl == null -> ImageOrigin.UPLOAD
        else -> ImageOrigin.PROVIDER
    },
    id = hash,
    width = width,
    height = height,
    language = artwork?.image?.language,
    credit = credit,
    isShown = isShown,
)

private fun Artwork.toOption() =
    ImageOption(
        type = image.imageType,
        origin = if (localPath == null) ImageOrigin.PROVIDER else ImageOrigin.LOCAL,
        url = image.remoteUrl,
        thumbnailUrl = image.thumbnailUrl,
        width = image.width,
        height = image.height,
        language = image.language,
        credit = image.credit,
    )

/** Those of the files stay first. The order of the source only changes when it tells languages or ratings. */
private fun List<Artwork>.sortedFor(
    type: ImageType,
    languages: List<String>,
): List<Artwork> {
    // Text belongs on a poster, but not behind a page.
    val withoutText = if (type == ImageType.BACKDROP) -1 else languages.size
    return sortedWith(
        compareBy<Artwork>({ it.localPath == null }, { artwork ->
            val language = artwork.image.language
            if (language == null) {
                withoutText
            } else {
                languages.indexOfFirst { isSameLanguage(it, language) }.takeIf { it >= 0 } ?: (languages.size + 1)
            }
        }).thenByDescending { it.image.rating ?: 0.0 },
    )
}
