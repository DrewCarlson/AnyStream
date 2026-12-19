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
package anystream.service.subsonic

import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Genre
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.TrackLoudness
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.models.api.MusicTrack
import anystream.models.fileExtension
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.ContentType
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.DurationUnit.SECONDS

private val AUDIO_TYPES = mapOf(
    "mp3" to "audio/mpeg",
    "flac" to "audio/flac",
    "m4a" to "audio/mp4",
    "m4b" to "audio/mp4",
    "3gp" to "audio/3gpp",
    "aac" to "audio/aac",
    "ogg" to "audio/ogg",
    "oga" to "audio/ogg",
    "opus" to "audio/ogg",
    "wav" to "audio/wav",
    "aif" to "audio/aiff",
    "aiff" to "audio/aiff",
    "mka" to "audio/x-matroska",
    "wma" to "audio/x-ms-wma",
    "ape" to "audio/x-ape",
    "wv" to "audio/x-wavpack",
    "tta" to "audio/x-tta",
)

internal val MediaLink.audioSuffix: String? get() = fileExtension?.lowercase()

internal val MediaLink.audioType: ContentType
    get() = AUDIO_TYPES[audioSuffix]?.let { ContentType.parse(it) } ?: ContentType.Application.OctetStream

/** The bits per second of the whole file, null when they aren't known. */
internal fun MediaLink.findBitrate(duration: Duration): Int? {
    val seconds = duration.toDouble(SECONDS).takeIf { it > 0 } ?: return null
    return sizeBytes?.let { (it * 8 / seconds).toInt() }
}

/** Describes music like apps for Subsonic expect it. */
@SingleIn(ServerScope::class)
@Inject
class SubsonicTitles(
    private val musicDao: MusicDao,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
) {
    internal fun describeArtists(artists: List<MusicArtist>): List<JsonObject> = artists.map { describe(it) }

    internal fun describe(
        artist: MusicArtist,
        albums: List<JsonObject>? = null,
    ): JsonObject =
        subsonicObject(
            "id" to artist.id.value,
            "name" to artist.name,
            "coverArt" to artist.coverId?.value,
            "albumCount" to artist.albumCount,
            "album" to albums,
        )

    /** Without those that the user can't play. */
    internal suspend fun describeAlbums(
        albums: List<MusicAlbum>,
        access: ContentAccess,
    ): List<JsonObject> {
        if (albums.isEmpty()) return emptyList()
        val ids = albums.map(MusicAlbum::id)
        val tracks = musicDao.findTracksOfAlbums(ids, access).groupBy(MusicTrack::albumId)
        val addedAt = metadataDao.findAllByIdsAndType(ids, MediaType.MUSIC_ALBUM).associate { it.id to it.createdAt }
        return albums.mapNotNull { album ->
            val albumTracks = tracks[album.id] ?: return@mapNotNull null
            describe(album, albumTracks, addedAt[album.id]?.toString())
        }
    }

    /** With its [tracks] in this order. */
    internal suspend fun describeAlbum(
        album: MusicAlbum,
        tracks: List<MusicTrack>,
        genres: List<Genre>,
        access: ContentAccess,
    ): JsonObject {
        val addedAt = metadataDao.findAllByIdsAndType(listOf(album.id), MediaType.MUSIC_ALBUM).firstOrNull()?.createdAt
        val content = subsonicObject(
            "genre" to genres.firstOrNull()?.name,
            "genres" to genres.map { subsonicObject("name" to it.name) },
            "song" to describeTracks(tracks, access),
        )
        return JsonObject(describe(album, tracks, addedAt?.toString()) + content)
    }

    private fun describe(
        album: MusicAlbum,
        tracks: List<MusicTrack>,
        addedAt: String?,
    ): JsonObject =
        subsonicObject(
            "id" to album.id.value,
            "name" to album.title,
            "artist" to album.artist,
            "artistId" to album.artistId.value,
            "coverArt" to album.coverId?.value,
            "songCount" to tracks.size,
            "duration" to tracks.totalSeconds(),
            "created" to addedAt,
            "year" to album.year,
        )

    internal suspend fun describeTracks(
        tracks: List<MusicTrack>,
        access: ContentAccess,
    ): List<JsonObject> {
        val files = mediaLinkDao.findByIds(tracks.map(MusicTrack::mediaLinkId), access).associateBy(MediaLink::id)
        val albums = musicDao.findAlbumsById(tracks.map(MusicTrack::albumId).distinct()).associateBy(MusicAlbum::id)
        return tracks.map { describe(it, albums[it.albumId], files[it.mediaLinkId]) }
    }

    private fun describe(
        track: MusicTrack,
        album: MusicAlbum?,
        file: MediaLink?,
    ): JsonObject =
        subsonicObject(
            "id" to track.id.value,
            "parent" to track.albumId.value,
            "isDir" to false,
            "title" to track.title,
            "album" to track.album,
            "artist" to track.artist,
            "track" to track.number,
            "discNumber" to track.disc,
            "year" to album?.year,
            "coverArt" to track.coverId?.value,
            "size" to file?.sizeBytes,
            "contentType" to file?.audioType?.toString(),
            "suffix" to file?.audioSuffix,
            "duration" to track.duration.inWholeSeconds,
            "bitRate" to file?.findBitrate(track.duration)?.let { it / 1000 },
            "isVideo" to false,
            "created" to file?.createdAt?.toString(),
            "albumId" to track.albumId.value,
            "artistId" to album?.artistId?.value,
            "type" to "music",
            "mediaType" to "song",
            "displayAlbumArtist" to album?.artist,
            "replayGain" to track.loudness?.let { describe(it) },
        )

    private fun describe(loudness: TrackLoudness): JsonObject =
        subsonicObject(
            "trackGain" to loudness.trackGain,
            "trackPeak" to loudness.trackPeak,
            "albumGain" to loudness.albumGain,
            "albumPeak" to loudness.albumPeak,
        )
}

internal fun List<MusicTrack>.totalSeconds(): Long = fold(ZERO) { total, track -> total + track.duration }.inWholeSeconds
