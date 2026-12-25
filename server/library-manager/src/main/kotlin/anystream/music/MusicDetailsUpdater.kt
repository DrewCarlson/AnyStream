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
package anystream.music

import anystream.commands.WorkerOutcome
import anystream.db.LOOK_UP_MUSIC_SETTING
import anystream.db.MusicDetails
import anystream.db.MusicDetailsDao
import anystream.db.MusicFileDao
import anystream.db.MusicTags
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.providers.wire.AlbumQuery
import anystream.metadata.providers.wire.FoundPicture
import anystream.metadata.providers.wire.MusicCatalog
import anystream.metadata.providers.wire.MusicNotReadyException
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

private val FOUND_AGAIN_AFTER = 180.days
private val MISSING_AGAIN_AFTER = 30.days
private val PICTURE_AGAIN_AFTER = 1.days
private val NOT_READY_AGAIN_AFTER = 10.minutes

/** Fills the gaps in what the files of albums and artists tell with what is known online. */
@SingleIn(ServerScope::class)
@Inject
class MusicDetailsUpdater(
    private val dao: MusicDetailsDao,
    private val files: MusicFileDao,
    private val settings: SettingsDao,
    private val catalog: MusicCatalog,
    private val library: MusicLibrary,
    private val images: MetadataImageStore,
    private val coverReader: MusicCoverReader,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Null when nothing had to be done, or why it has to be tried again. */
    suspend fun update(title: Metadata): WorkerOutcome.Failure? {
        if (!settings.getBoolean(LOOK_UP_MUSIC_SETTING, default = false)) return null
        return try {
            val nextLookup = when (title.mediaType) {
                MediaType.MUSIC_ALBUM -> updateAlbum(title)
                MediaType.MUSIC_ARTIST -> updateArtist(title)
                else -> return null
            }
            setNextLookup(title.id, nextLookup)
            null
        } catch (e: MusicNotReadyException) {
            setNextLookup(title.id, maxOf(e.retryAfter, NOT_READY_AGAIN_AFTER))
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Looking up {} failed", title.id, e)
            WorkerOutcome.Failure.ProviderFailure(providerId = WIRE.value, cause = e)
        }
    }

    private suspend fun setNextLookup(
        id: MetadataId,
        delay: Duration,
    ) = dao.setNextLookup(id, Clock.System.now() + delay)

    /** Returns when to look again. */
    private suspend fun updateAlbum(album: Metadata): Duration {
        val tags = files.findByAlbum(album.id).map { it.tags }
        val query = AlbumQuery(
            title = album.title.orEmpty(),
            artist = album.originalTitle.orEmpty(),
            year = tags.firstNotNullOfOrNull(MusicTags::year),
            trackCount = tags.countTracks(),
            releaseId = tags.firstNotNullOfOrNull(MusicTags::releaseId),
        )
        val hasName = query.title !in listOf("", UNKNOWN_ALBUM) && query.artist !in listOf("", UNKNOWN_ARTIST)
        if (!hasName && query.releaseId == null) return MISSING_AGAIN_AFTER
        val lookedUp = listOf(query.releaseId.orEmpty(), query.title, query.artist).joinToString("|")
        val known = dao.find(album.id)?.takeIf { it.lookedUp == lookedUp }
        val found = known?.foundId?.let { catalog.getAlbum(it) } ?: catalog.findAlbum(query)
        val cover = addMissingPicture(album.id, ImageType.POSTER, found?.cover)
        val details = MusicDetails(
            lookedUp = lookedUp,
            foundId = found?.id,
            artistId = found?.artistId,
            description = found?.description,
            year = found?.year,
            genres = found?.genres.orEmpty(),
            pictureCredit = if (cover == PictureResult.ADDED) found?.cover?.credit else known?.pictureCredit,
        )
        dao.save(album.id, details)
        library.fillDetails(album.id)
        return nextLookup(found != null, cover)
    }

    /** Returns when to look again. */
    private suspend fun updateArtist(artist: Metadata): Duration {
        val name = artist.title.orEmpty()
        if (name in listOf("", VARIOUS_ARTISTS, UNKNOWN_ARTIST)) return MISSING_AGAIN_AFTER
        val known = dao.find(artist.id)
        // Many artists share their name, but not their albums. Those can also be by somebody else, like a mix by a DJ.
        val found = (dao.findArtistId(artist.id) ?: known?.foundId)
            ?.let { catalog.getArtist(it) }
            ?.takeIf { it.names.any { other -> other.equals(name, ignoreCase = true) } }
            ?: catalog.findArtist(name)
        val picture = addMissingPicture(artist.id, ImageType.PROFILE, found?.picture)
        val details = MusicDetails(
            lookedUp = name,
            foundId = found?.id,
            description = found?.biography,
            genres = found?.genres.orEmpty(),
            pictureCredit = if (picture == PictureResult.ADDED) found?.picture?.credit else known?.pictureCredit,
        )
        dao.save(artist.id, details)
        dao.fillDescription(artist.id, details)
        return nextLookup(found != null, picture)
    }

    private fun nextLookup(
        isFound: Boolean,
        picture: PictureResult,
    ): Duration =
        when {
            !isFound -> MISSING_AGAIN_AFTER
            picture == PictureResult.FAILED -> PICTURE_AGAIN_AFTER
            else -> FOUND_AGAIN_AFTER
        }

    /** One from the files that is found later is newer, and shown instead. */
    private suspend fun addMissingPicture(
        id: MetadataId,
        type: ImageType,
        picture: FoundPicture?,
    ): PictureResult {
        if (picture == null || images.findWithImage(listOf(id), type).isNotEmpty()) return PictureResult.NOT_ADDED
        val bytes = catalog.loadPicture(picture) ?: return PictureResult.FAILED
        val image = coverReader.convert(bytes) ?: return PictureResult.NOT_ADDED
        images.save(id, type, ProviderImageBytes(image, "image/jpeg"), WIRE, picture.url)
        return PictureResult.ADDED
    }

    private enum class PictureResult {
        ADDED,

        /** There is one already, none is known or it can't be read. */
        NOT_ADDED,

        /** It couldn't be loaded, but maybe later. */
        FAILED,
    }

    private companion object {
        val WIRE = ProviderId("wire")
    }
}

/** Some of the tracks can be missing, the number of the last one tells how many there are. */
private fun List<MusicTags>.countTracks(): Int? =
    groupBy { it.disc ?: 1 }
        .values
        .sumOf { disc -> maxOf(disc.mapNotNull(MusicTags::number).maxOrNull() ?: 0, disc.distinctBy { it.title }.size) }
        .takeIf { it > 0 }
