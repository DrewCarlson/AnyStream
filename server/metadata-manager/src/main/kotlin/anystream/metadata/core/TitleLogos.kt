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
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.di.ServerScope
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.isSameLanguage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import kotlin.math.sqrt

/** How many logos of a title are loaded at most to find one that can be used. */
private const val MAX_TRIES = 3

/** There is no setting for the language of titles, the provider has them in this one. */
private const val PREFERRED_LANGUAGE = "en"

/** Java can't read the first one, and can't tell whether there is anything to see on a dark background for the other. */
private val SKIPPED_EXTENSIONS = setOf("svg", "webp")

/** From 0 for black to 1 for white, on average. All apps are dark, where nobody could read a darker logo. */
private const val MIN_LIGHTNESS = 0.25

/** With less it is a box with a background of its own. */
private const val MIN_TRANSPARENT = 0.05

/** Less opaque pixels are only the edges of letters and shadows. */
private const val MIN_ALPHA = 128

/** The longest side of what is decoded to look at the colors. */
private const val DECODED_SIDE = 256

/** The logos worth trying, the best one first. */
internal fun pickLogos(
    images: List<ProviderImageSource>,
    originalLanguage: String?,
): List<ProviderImageSource> {
    val logos = images.filter { it.imageType == ImageType.LOGO && it.extension !in SKIPPED_EXTENSIONS }
    val byLanguage = listOf<(String?) -> Boolean>(
        { isSameLanguage(it, PREFERRED_LANGUAGE) },
        { isSameLanguage(it, originalLanguage) },
        { it == null },
    )
    // The provider has the best ones first.
    return byLanguage.flatMap { isLanguage -> logos.filter { isLanguage(it.language) } }.distinctBy { it.remoteUrl }.take(MAX_TRIES)
}

private val ProviderImageSource.extension: String
    get() = remoteUrl
        .substringBefore('?')
        .substringAfterLast('/')
        .substringAfterLast('.', "")
        .lowercase()

/** Null unless [bytes] are a logo without a background of its own that can be read on a dark page. */
internal fun readLogo(bytes: ByteArray): ProviderImageBytes? {
    val picture = readPicture(bytes)?.takeIf { it.mimeType == "image/png" } ?: return null
    return picture.takeIf { decodeSmall(bytes)?.isLogo() == true }
}

private fun decodeSmall(bytes: ByteArray): BufferedImage? {
    val reader = ImageIO.getImageReadersByFormatName("png").next()
    return try {
        reader.setInput(MemoryCacheImageInputStream(ByteArrayInputStream(bytes)), true, true)
        val step = (maxOf(reader.getWidth(0), reader.getHeight(0)) / DECODED_SIDE).coerceAtLeast(1)
        reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) })
    } catch (_: Exception) {
        // The readers fail in many ways with broken files.
        null
    } finally {
        reader.dispose()
    }
}

private fun BufferedImage.isLogo(): Boolean {
    var visible = 0
    var lightness = 0.0
    for (y in 0 until height) {
        for (x in 0 until width) {
            val color = getRGB(x, y)
            if (color ushr 24 < MIN_ALPHA) continue
            visible++
            lightness += lightnessOf(color)
        }
    }
    val hasBackground = visible > width * height * (1 - MIN_TRANSPARENT)
    return visible > 0 && !hasBackground && lightness / visible >= MIN_LIGHTNESS
}

/** How bright a color seems to be. Plain red is much brighter than its share of the light. */
private fun lightnessOf(color: Int): Double {
    fun square(shift: Int): Double = ((color shr shift and 0xFF) / 255.0).let { it * it }
    return sqrt(0.299 * square(16) + 0.587 * square(8) + 0.114 * square(0))
}

enum class LogoResult {
    SAVED,

    /** There is none that can be used, or the title has one. */
    NONE,

    /** The provider can have one, but can't be reached now. */
    NO_ANSWER,
}

/** Gives movies and shows the logo with their name. Providers only have it among all of their pictures, not in the details. */
@SingleIn(ServerScope::class)
@Inject
class TitleLogos(
    private val db: DSLContext,
    private val metadataDao: MetadataDao,
    private val chain: ProviderChain,
    private val store: MetadataImageStore,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val requests = LinkedHashMap<MetadataId, Boolean>()
    private val requested = Channel<Unit>(Channel.CONFLATED)

    /** Whether there is something for [nextRequest]. */
    val hasRequest: Boolean get() = synchronized(requests) { requests.isNotEmpty() }

    /** Remembers to look for the logo of a title that was just loaded, without waiting for it. */
    fun request(
        id: MetadataId,
        replaces: Boolean = false,
    ) {
        synchronized(requests) { requests[id] = replaces || requests[id] == true }
        requested.trySend(Unit)
    }

    /** The title that waits the longest, and whether it gets a logo again. */
    fun nextRequest(): Pair<MetadataId, Boolean>? =
        synchronized(requests) {
            requests.entries
                .firstOrNull()
                ?.toPair()
                ?.also { requests.remove(it.first) }
        }

    suspend fun awaitRequest() {
        while (!hasRequest) requested.receive()
    }

    /**
     * Finds and saves the logo of a title. One that somebody chose or that is next to the files is still the one that is shown.
     *
     * @param replaces Whether the provider is also asked for a title that has a logo.
     * @param awaitTurn Called before each request.
     */
    suspend fun update(
        id: MetadataId,
        replaces: Boolean = false,
        awaitTurn: suspend () -> Unit = {},
    ): LogoResult {
        val title = metadataDao.find(id)?.takeIf { it.mediaType in LOGO_TYPES } ?: return LogoResult.NONE
        if (!replaces && store.get(id, ImageType.LOGO) != null) return LogoResult.NONE
        val remoteId = title.remoteId?.let(RemoteId::parse) ?: return LogoResult.NONE
        val provider = chain.resolve(remoteId) ?: return LogoResult.NONE
        awaitTurn()
        val images = when (val found = provider.findImages(remoteId)) {
            is WorkerOutcome.Success -> found.value
            is WorkerOutcome.Failure.ParserFailure -> return LogoResult.NONE
            is WorkerOutcome.Failure -> return noAnswer(id, found)
        }
        for (logo in pickLogos(images, findOriginalLanguage(id))) {
            awaitTurn()
            val bytes = when (val loaded = provider.fetchImageBytes(logo)) {
                is WorkerOutcome.Success -> loaded.value.bytes
                is WorkerOutcome.Failure.ParserFailure -> continue
                is WorkerOutcome.Failure -> return noAnswer(id, loaded)
            }
            val picture = withContext(Dispatchers.IO) { readLogo(bytes) } ?: continue
            return save(id, provider, logo, picture)
        }
        return LogoResult.NONE
    }

    private suspend fun save(
        id: MetadataId,
        provider: MetadataProvider,
        logo: ProviderImageSource,
        picture: ProviderImageBytes,
    ): LogoResult {
        val saved = store.save(id, ImageType.LOGO, picture, provider.id, logo.remoteUrl, logo.credit)
        return if (saved is WorkerOutcome.Success) LogoResult.SAVED else LogoResult.NO_ANSWER
    }

    private fun noAnswer(
        id: MetadataId,
        failure: WorkerOutcome.Failure,
    ): LogoResult {
        logger.debug("Couldn't look for the logo of {}: {}", id, failure)
        return LogoResult.NO_ANSWER
    }

    private suspend fun findOriginalLanguage(id: MetadataId): String? =
        db
            .select(TITLE_SEARCH_INFO.ORIGINAL_LANGUAGE)
            .from(TITLE_SEARCH_INFO)
            .where(TITLE_SEARCH_INFO.METADATA_ID.eq(id))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    companion object {
        /** Seasons and episodes have the one of their show. */
        val LOGO_TYPES = setOf(MediaType.MOVIE, MediaType.TV_SHOW)
    }
}
