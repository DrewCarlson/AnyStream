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
package anystream.metadata.providers.wire

import anystream.commands.WorkerOutcome
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.fetchImage
import anystream.metadata.core.readPicture
import anystream.models.ImageType
import anystream.models.api.MusicMatch
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.plugins.UserAgent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import wire.client.WireApiClient
import wire.models.WIRE_CERTAIN_SCORE
import wire.models.WireAlbum
import wire.models.WireArtistCredit
import wire.models.WirePicture
import wire.models.WirePictureType
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val MAX_GENRES = 5
private const val YEAR_LENGTH = 4
private val ORIGINAL_TIMEOUT = 15.seconds

/** MusicBrainz has an artist for albums of many. */
private const val VARIOUS_ARTISTS_ID = "89ad4ac3-39f7-470e-963a-56509c546377"

/** The tags of files can contain anything. */
private val MUSICBRAINZ_ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", RegexOption.IGNORE_CASE)
private val WORD_START = Regex("(?<![\\p{L}\\p{N}'’])\\p{Ll}")

/** What the files tell about an album. */
data class AlbumQuery(
    val title: String,
    val artist: String,
    val year: Int? = null,
    val trackCount: Int? = null,
    /** Of the release at MusicBrainz. */
    val releaseId: String? = null,
)

data class FoundAlbum(
    /** Of the release group at MusicBrainz. */
    val id: String,
    /** Null when it has several or various ones. */
    val artistId: String?,
    val description: String?,
    val year: Int?,
    val genres: List<String>,
    val cover: FoundPicture?,
    val title: String? = null,
    val artist: String? = null,
)

data class FoundArtist(
    /** At MusicBrainz. */
    val id: String,
    /** The usual one first. */
    val names: List<String>,
    val biography: String?,
    val genres: List<String>,
    val picture: FoundPicture?,
)

data class FoundPicture(
    val url: String,
    /** Has to be shown with the picture, null when nobody has to be named. */
    val credit: String?,
)

/** Wire is still loading the answer, or can't be reached for a while. */
class MusicNotReadyException(
    val retryAfter: Duration,
    cause: Throwable,
) : Exception(cause)

/** Albums and artists from Wire. All functions throw a [MusicNotReadyException] while there is no answer yet. */
@SingleIn(ServerScope::class)
@Inject
class MusicCatalog(
    private val wire: WireApiClient,
    httpClient: HttpClient,
) {
    private val http = httpClient.config { install(UserAgent) { agent = "AnyStream" } }

    /** Null when no album certainly is the same one. */
    suspend fun findAlbum(query: AlbumQuery): FoundAlbum? =
        ask {
            val release = query.releaseId?.takeIf(MUSICBRAINZ_ID::matches)?.let { wire.getAlbumRelease(it) }
            val albumId = release?.album?.musicBrainzId ?: wire
                .searchAlbums(query.title, query.artist, query.year, query.trackCount)
                .results
                .firstOrNull()
                ?.takeIf { it.score >= WIRE_CERTAIN_SCORE }
                ?.album
                ?.musicBrainzId
            albumId?.let { wire.getAlbum(it) }?.toFoundAlbum()
        }

    /** What a user could mean, the best one first. The [artist] can be empty. */
    suspend fun searchAlbums(
        title: String,
        artist: String,
    ): List<MusicMatch> =
        ask {
            wire.searchAlbums(title, artist.ifBlank { null }).results.map { result ->
                MusicMatch(
                    id = result.album.musicBrainzId,
                    title = result.album.title,
                    artist = result.album.artists.toName(),
                    year = result.album.year,
                    pictureUrl = result.pictureUrl,
                )
            }
        }

    /** Like [searchAlbums]. */
    suspend fun searchArtists(name: String): List<MusicMatch> =
        ask {
            wire.searchArtists(name).results.map { result ->
                MusicMatch(
                    id = result.musicBrainzId,
                    title = result.name,
                    // Tells artists of the same name apart.
                    description = listOfNotNull(result.disambiguation, result.country).joinToString().ifEmpty { null },
                    year = result.beginDate?.take(YEAR_LENGTH)?.toIntOrNull(),
                )
            }
        }

    suspend fun getAlbum(id: String): FoundAlbum? = ask { wire.getAlbum(id)?.toFoundAlbum() }

    /** The covers of all editions of an album, that of the album first. */
    suspend fun findCovers(albumId: String): List<ProviderImageSource> =
        ask {
            val album = wire.getAlbum(albumId) ?: return@ask emptyList()
            val covers = album.pictures.filter { it.type == WirePictureType.Cover }
            // The one of the album is that of one of its editions.
            val others = album.releases.filterNot { release -> covers.any { "/release/${release.musicBrainzId}/" in it.url } }
            (covers + others.flatMap { release -> release.pictures.filter { it.type == WirePictureType.Cover } })
                .map { it.toSource() }
                .distinctBy(ProviderImageSource::remoteUrl)
        }

    /** The pictures of an artist who is called [name], null for any name. */
    suspend fun findArtistPictures(
        artistId: String,
        name: String?,
    ): List<ProviderImageSource> =
        ask {
            val artist = wire.getArtist(artistId) ?: return@ask emptyList()
            // An album can also be by somebody else, like a mix by a DJ.
            if (name != null && (listOf(artist.name) + artist.aliases).none { it.equals(name, ignoreCase = true) }) return@ask emptyList()
            artist.pictures.filter { it.type == WirePictureType.Photo }.map { it.toSource() }
        }

    /** Null when no artist certainly is the same one, many share their name. */
    suspend fun findArtist(name: String): FoundArtist? {
        val match = ask { wire.searchArtists(name) }.results.firstOrNull()?.takeIf { it.score >= WIRE_CERTAIN_SCORE }
        return match?.let { getArtist(it.musicBrainzId) }
    }

    suspend fun getArtist(id: String): FoundArtist? =
        ask {
            wire.getArtist(id)?.let { artist ->
                FoundArtist(
                    id = artist.musicBrainzId,
                    names = listOf(artist.name) + artist.aliases,
                    biography = artist.biographies.toPlainText(),
                    genres = artist.genres.toGenreNames(),
                    picture = artist.pictures.find(WirePictureType.Photo),
                )
            }
        }

    /** Null when it can't be loaded. */
    suspend fun loadPicture(picture: FoundPicture): ByteArray? = load(ProviderImageSource(picture.url, ImageType.POSTER))

    /** One of [findCovers] or [findArtistPictures]. Null when it can't be loaded. */
    suspend fun loadArtwork(source: ProviderImageSource): ByteArray? {
        val original = withTimeoutOrNull(ORIGINAL_TIMEOUT) { load(source) }
        // Scans can be too large, and their archive is often slow.
        return original?.takeIf { readPicture(it) != null } ?: source.thumbnailUrl?.let { load(source.copy(remoteUrl = it)) }
    }

    private suspend fun load(source: ProviderImageSource): ByteArray? =
        (http.fetchImage(source) as? WorkerOutcome.Success)?.value?.bytes?.takeIf(ByteArray::isNotEmpty)

    private suspend fun <T> ask(question: suspend () -> T): T =
        try {
            question()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw e.lookUpAgainAfter()?.let { MusicNotReadyException(it, e) } ?: e
        }
}

private fun WireAlbum.toFoundAlbum() =
    FoundAlbum(
        id = musicBrainzId,
        artistId = artists
            .singleOrNull()
            ?.artist
            ?.musicBrainzId
            ?.takeIf { it != VARIOUS_ARTISTS_ID },
        description = descriptions.toPlainText(),
        year = year,
        genres = genres.toGenreNames(),
        cover = pictures.find(WirePictureType.Cover),
        title = title,
        artist = artists.toName(),
    )

private fun List<WireArtistCredit>.toName(): String? = joinToString("") { it.name + it.joinPhrase.orEmpty() }.trim().ifEmpty { null }

private fun List<WirePicture>.find(type: WirePictureType): FoundPicture? =
    firstOrNull { it.type == type }?.let { FoundPicture(it.thumbnailUrl ?: it.url, it.source.toCredit()) }

private fun WirePicture.toSource() =
    ProviderImageSource(
        remoteUrl = url,
        imageType = ImageType.POSTER,
        thumbnailUrl = thumbnailUrl,
        width = width,
        height = height,
        credit = source.toCredit(),
    )

/** MusicBrainz writes them like `hip hop`. */
private fun List<String>.toGenreNames(): List<String> = take(MAX_GENRES).map { name -> name.replace(WORD_START) { it.value.uppercase() } }
