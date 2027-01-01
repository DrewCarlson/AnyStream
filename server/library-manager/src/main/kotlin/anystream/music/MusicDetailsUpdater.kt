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
import anystream.db.MusicDetails
import anystream.db.MusicDetailsDao
import anystream.db.MusicFileDao
import anystream.db.MusicTags
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.TitleLocks
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.providers.wire.AlbumQuery
import anystream.metadata.providers.wire.FoundAlbum
import anystream.metadata.providers.wire.FoundArtist
import anystream.metadata.providers.wire.FoundPicture
import anystream.metadata.providers.wire.MusicCatalog
import anystream.metadata.providers.wire.MusicNotReadyException
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.MusicMatch
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val FOUND_AGAIN_AFTER = 180.days

/** The first time something is missing, a source of the metadata service can have been busy. */
private val INCOMPLETE_AGAIN_AFTER = 1.days
private val STILL_INCOMPLETE_AGAIN_AFTER = 30.days
private val MISSING_AGAIN_AFTER = 30.days
private val PICTURE_AGAIN_AFTER = 1.days
private val NOT_READY_AGAIN_AFTER = 10.minutes
private val FAILED_AGAIN_AFTER = 30.minutes
private val MAX_ANSWER_WAIT = 15.seconds

/** What became of the match that a user has chosen. */
enum class MatchResult {
    DONE,

    /** It is used, but its details follow later because nobody could answer. */
    LATER,

    /** It doesn't exist anymore. */
    GONE,
}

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

    /** What is found online must not replace a match that a user chooses meanwhile. */
    private val locks = TitleLocks()

    /**
     * Null when nothing had to be done, or why it has to be tried again.
     *
     * @param isRequested by a user, who can also do this when music isn't looked up on its own.
     */
    suspend fun update(
        title: Metadata,
        isRequested: Boolean = false,
    ): WorkerOutcome.Failure? {
        // It could not be answered when the user asked for it.
        val isWaiting = isRequested || dao.isLookupRequested(title.id)
        if (!isWaiting && !settings.get(ServerSettings.LookUpMusic)) return null
        return locks.withLock(title.id.value) { lookUp(title.id, isWaiting) }
    }

    private suspend fun lookUp(
        id: MetadataId,
        isRequested: Boolean,
    ): WorkerOutcome.Failure? {
        val title = dao.findTitle(id) ?: return null
        return try {
            val nextLookup = when (title.mediaType) {
                MediaType.MUSIC_ALBUM -> updateAlbum(title)
                MediaType.MUSIC_ARTIST -> updateArtist(title)
                else -> return null
            }
            setNextLookup(title.id, nextLookup, isRequested && nextLookup <= INCOMPLETE_AGAIN_AFTER)
            null
        } catch (e: MusicNotReadyException) {
            setNextLookup(title.id, maxOf(e.retryAfter, NOT_READY_AGAIN_AFTER), isRequested)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Looking up {} failed", title.id, e)
            if (isRequested) setNextLookup(title.id, FAILED_AGAIN_AFTER, isRequested = true)
            WorkerOutcome.Failure.ProviderFailure(providerId = WIRE.value, cause = e)
        }
    }

    /** What the album or artist could be. The [artist] of an album can be empty. */
    suspend fun findMatches(
        type: MediaType,
        name: String,
        artist: String,
    ): List<MusicMatch> =
        awaitAnswer {
            if (type == MediaType.MUSIC_ARTIST) catalog.searchArtists(name) else catalog.searchAlbums(name, artist)
        }

    /** Somebody waits for it, and what was never asked before is usually there after a few seconds. */
    private suspend fun <T> awaitAnswer(question: suspend () -> T): T {
        // Each answer can take half a minute itself.
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            try {
                return question()
            } catch (e: MusicNotReadyException) {
                if (start.elapsedNow() + e.retryAfter > MAX_ANSWER_WAIT) throw e
                delay(e.retryAfter)
            }
        }
    }

    /** Takes everything about the album or artist from [matchId] until another one is chosen, or finds it again without help. */
    suspend fun choose(
        title: Metadata,
        matchId: String?,
    ): MatchResult = locks.withLock(title.id.value) { use(title, matchId) }

    private suspend fun use(
        title: Metadata,
        matchId: String?,
    ): MatchResult {
        if (matchId == null) {
            save(title, MusicDetails(lookedUp = ""))
            images.remove(title.id, ImageType.POSTER, WIRE)
            // It is reset already, so it is only tried again later when nobody answers.
            lookUp(title.id, isRequested = true)
            val isAnswered = !dao.isLookupRequested(title.id) || dao.find(title.id)?.foundId != null
            return if (isAnswered) MatchResult.DONE else MatchResult.LATER
        }
        val picture: FoundPicture?
        val details = try {
            if (title.mediaType == MediaType.MUSIC_ALBUM) {
                val album = awaitAnswer { catalog.getAlbum(matchId) } ?: return MatchResult.GONE
                picture = album.cover
                album.toDetails(lookedUp = "").copy(isChosen = true, title = album.title, artist = album.artist)
            } else {
                val artist = awaitAnswer { catalog.getArtist(matchId) } ?: return MatchResult.GONE
                picture = artist.picture
                artist.toDetails(lookedUp = "").copy(isChosen = true)
            }
        } catch (e: MusicNotReadyException) {
            // The rest follows with the next lookup, the user doesn't have to come back for it.
            save(title, MusicDetails(lookedUp = "", foundId = matchId, isChosen = true))
            images.remove(title.id, ImageType.POSTER, WIRE)
            setNextLookup(title.id, maxOf(e.retryAfter, NOT_READY_AGAIN_AFTER), isRequested = true)
            return MatchResult.LATER
        }
        save(title, details)
        images.remove(title.id, ImageType.POSTER, WIRE)
        val result = addMissingPicture(title.id, ImageType.POSTER, picture)
        if (result == PictureResult.ADDED) dao.save(title.id, details.copy(pictureCredit = picture?.credit))
        val nextLookup = nextLookup(details, known = null, result)
        setNextLookup(title.id, nextLookup, isRequested = nextLookup <= INCOMPLETE_AGAIN_AFTER)
        return MatchResult.DONE
    }

    /** Also replaces what was found before. */
    private suspend fun save(
        title: Metadata,
        details: MusicDetails,
    ) {
        dao.save(title.id, details)
        if (title.mediaType == MediaType.MUSIC_ALBUM) {
            library.fillDetails(title.id, replaces = true)
        } else {
            dao.fillArtist(title.id, details, replaces = true)
        }
    }

    private suspend fun setNextLookup(
        id: MetadataId,
        delay: Duration,
        isRequested: Boolean = false,
    ) = dao.setNextLookup(id, Clock.System.now() + delay, isRequested)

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
        val stored = dao.find(album.id)
        val chosen = stored?.takeIf(MusicDetails::isChosen)
        if (!hasName && query.releaseId == null && chosen == null) return MISSING_AGAIN_AFTER
        val lookedUp = listOf(query.releaseId.orEmpty(), query.title, query.artist).joinToString("|")
        val known = chosen ?: stored?.takeIf { it.lookedUp == lookedUp }
        val knownAlbum = known?.foundId?.let { catalog.getAlbum(it) }
        // Another one would replace what the user has chosen.
        if (chosen != null && knownAlbum == null) return MISSING_AGAIN_AFTER
        val found = knownAlbum ?: catalog.findAlbum(query)
        val cover = addMissingPicture(album.id, ImageType.POSTER, found?.cover)
        val details = (found?.toDetails(lookedUp) ?: MusicDetails(lookedUp)).copy(
            pictureCredit = if (cover == PictureResult.ADDED) found?.cover?.credit else known?.pictureCredit,
            isChosen = chosen != null,
            // The names of a chosen one can be missing when nobody answered then.
            title = chosen?.let { it.title ?: found?.title },
            artist = chosen?.let { it.artist ?: found?.artist },
        )
        dao.save(album.id, details)
        library.fillDetails(album.id)
        album.parentId?.let { correctArtist(it, details.artistId ?: return@let) }
        return nextLookup(details, stored, cover)
    }

    /** The artist can have been looked up before the album, when only the name was known. */
    private suspend fun correctArtist(
        id: MetadataId,
        foundId: String,
    ) {
        val known = dao.find(id) ?: return
        if (!known.isChosen && known.foundId != foundId) setNextLookup(id, Duration.ZERO, dao.isLookupRequested(id))
    }

    /** Returns when to look again. */
    private suspend fun updateArtist(artist: Metadata): Duration {
        val name = artist.title.orEmpty()
        val known = dao.find(artist.id)
        val isChosen = known?.isChosen == true
        if (name in listOf("", VARIOUS_ARTISTS, UNKNOWN_ARTIST) && !isChosen) return MISSING_AGAIN_AFTER
        // Many artists share their name, but not their albums. Those can also be by somebody else, like a mix by a DJ.
        val albumArtistId = dao.findArtistId(artist.id)
        val found = if (isChosen) {
            // Another one would replace what the user has chosen.
            known.foundId?.let { catalog.getArtist(it) } ?: return MISSING_AGAIN_AFTER
        } else {
            (albumArtistId ?: known?.foundId)
                ?.let { catalog.getArtist(it) }
                ?.takeIf { it.names.any { other -> other.equals(name, ignoreCase = true) } }
                ?: catalog.findArtist(name)
        }
        // It can have been somebody else with this name before.
        val isOther = known?.foundId != null && found != null && known.foundId != found.id
        if (isOther) images.remove(artist.id, ImageType.POSTER, WIRE)
        val picture = addMissingPicture(artist.id, ImageType.POSTER, found?.picture)
        val details = (found?.toDetails(name) ?: MusicDetails(name)).copy(
            isChosen = isChosen,
            pictureCredit = if (picture == PictureResult.ADDED) found?.picture?.credit else known?.pictureCredit.takeUnless { isOther },
        )
        dao.save(artist.id, details)
        dao.fillArtist(artist.id, details, replaces = isOther)
        // An album was found in the meantime and tells who it is.
        if (!isChosen && dao.findArtistId(artist.id) != albumArtistId) return NOT_READY_AGAIN_AFTER
        return nextLookup(details, known, picture)
    }

    /** @param known what was found before the [details]. */
    private fun nextLookup(
        details: MusicDetails,
        known: MusicDetails?,
        picture: PictureResult,
    ): Duration {
        val isKnown = details.foundId == known?.foundId && details.lookedUp == known?.lookedUp
        return when {
            details.foundId == null -> MISSING_AGAIN_AFTER

            picture == PictureResult.FAILED -> PICTURE_AGAIN_AFTER

            // Many never get a text.
            picture != PictureResult.NONE && details.genres.isNotEmpty() && (details.description != null || isKnown) -> FOUND_AGAIN_AFTER

            isKnown -> STILL_INCOMPLETE_AGAIN_AFTER

            else -> INCOMPLETE_AGAIN_AFTER
        }
    }

    /** One from the files that is found later is newer, and shown instead. */
    private suspend fun addMissingPicture(
        id: MetadataId,
        type: ImageType,
        picture: FoundPicture?,
    ): PictureResult {
        if (images.findWithImage(listOf(id), type).isNotEmpty()) return PictureResult.NOT_ADDED
        if (picture == null) return PictureResult.NONE
        val bytes = catalog.loadPicture(picture) ?: return PictureResult.FAILED
        val image = coverReader.convert(bytes) ?: return PictureResult.NOT_ADDED
        val saved = images.save(id, type, ProviderImageBytes(image, "image/jpeg"), WIRE, picture.url)
        return if (saved is WorkerOutcome.Success) PictureResult.ADDED else PictureResult.FAILED
    }

    private enum class PictureResult {
        ADDED,

        /** There is one already, or it can't be read. */
        NOT_ADDED,

        /** The title has none, and none is known. */
        NONE,

        /** It couldn't be loaded or stored, but maybe later. */
        FAILED,
    }

    private companion object {
        val WIRE = ProviderId("wire")
    }
}

private fun FoundAlbum.toDetails(lookedUp: String) =
    MusicDetails(
        lookedUp = lookedUp,
        foundId = id,
        artistId = artistId,
        description = description,
        year = year,
        genres = genres,
    )

private fun FoundArtist.toDetails(lookedUp: String) =
    MusicDetails(
        lookedUp = lookedUp,
        foundId = id,
        description = biography,
        genres = genres,
    )

/** Some of the tracks can be missing, the number of the last one tells how many there are. */
private fun List<MusicTags>.countTracks(): Int? =
    groupBy { it.disc ?: 1 }
        .values
        .sumOf { disc -> maxOf(disc.mapNotNull(MusicTags::number).maxOrNull() ?: 0, disc.distinctBy { it.title }.size) }
        .takeIf { it > 0 }
