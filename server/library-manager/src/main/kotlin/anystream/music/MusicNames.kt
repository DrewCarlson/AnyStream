/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.db.MusicTags
import java.text.Normalizer
import kotlin.time.Duration

internal const val VARIOUS_ARTISTS = "Various Artists"
internal const val UNKNOWN_ARTIST = "Unknown Artist"
internal const val UNKNOWN_ALBUM = "Unknown Album"

private val WHITESPACE = Regex("\\s+")
private val DISC_FOLDER = Regex("(?:cd|dis[ck])[ ._-]*(\\d{1,2})(?:\\D.*)?", RegexOption.IGNORE_CASE)
private val FEATURING = Regex("\\s+[(\\[]?(?:feat|ft|featuring)(?:\\.|\\s).*", RegexOption.IGNORE_CASE)
private val BRACKETS = Regex("\\s*(?:\\[[^]]*]|\\{[^}]*})\\s*")
private val YEAR_AT_END = Regex("(.+?)\\s*\\((\\d{4})\\)")
private val YEAR_AT_START = Regex("(?:\\((\\d{4})\\)|(\\d{4})(?=\\s+-))\\s*(?:-\\s*)?(.+)")
private val NUMBERED_WITH_DISC = Regex("(\\d{1,2})[-.](\\d{1,3})(?:\\s*[-._]\\s*|\\s+)(\\D.*|.*\\D.*)")
private val NUMBERED = Regex("(?:(\\d{1,3})(?:\\s*[-_]\\s*|\\.\\s*)|(\\d{2,3})\\s+)(.*\\D.*)")
private const val SEPARATOR = " - "

/** What the tags of a file say, all of it can be missing. */
data class ReadTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val releaseId: String? = null,
    val disc: Int? = null,
    val number: Int? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val isCompilation: Boolean = false,
)

/** Tags are written differently, even in the files of one album. */
internal fun normalize(name: String): String =
    Normalizer
        .normalize(name, Normalizer.Form.NFKC)
        .trim()
        .lowercase()
        .replace('\u2019', '\'')
        .replace(WHITESPACE, " ")

/** Without the guests on a track, which are not on the others of the album. */
internal fun mainArtist(artist: String): String =
    artist
        .replace(FEATURING, "")
        .substringBefore(';')
        .trim()
        .ifEmpty { artist }

/** The number of a folder like `CD 1`, null for all others. */
internal fun discOf(folder: String): Int? = DISC_FOLDER.matchEntire(folder.trim())?.run { groupValues[1].toInt() }

/** What is known about a file without tags, from [folders] below the root of the library like `Artist/Album (1999)/CD 1`. */
internal fun parseNames(
    folders: List<String>,
    fileName: String,
): ReadTags {
    val disc = folders.lastOrNull()?.let(::discOf)
    val albumFolders = if (disc == null) folders else folders.dropLast(1)
    val folder = albumFolders.lastOrNull()?.let { it.replace(BRACKETS, " ").trim().ifEmpty { it } }
    val (folderName, year) = folder?.let(::splitYear) ?: (null to null)
    val parent = albumFolders.dropLast(1).lastOrNull()
    val (folderArtist, album) = when {
        folderName == null -> null to null
        parent != null -> parent to folderName.removePrefix("$parent$SEPARATOR")
        SEPARATOR in folderName -> folderName.substringBefore(SEPARATOR) to folderName.substringAfter(SEPARATOR)
        else -> null to folderName
    }
    // An album like `Artist - 1999 - Title`.
    val (title, titleYear) = album?.let(::splitYear) ?: (null to null)
    val track = parseFileName(fileName)
    val artist = folderArtist ?: track.artist
    return track.copy(
        title = if (artist != null && track.artist != null && normalize(artist) != normalize(track.artist)) {
            // Both can be the artist of the track in a folder with different ones.
            if (folderArtist == null) track.title else "${track.artist}$SEPARATOR${track.title}"
        } else {
            track.title
        },
        artist = artist?.trim(),
        album = title?.trim(),
        disc = disc ?: track.disc,
        year = year ?: titleYear,
    )
}

/** The title and the year of a folder like `Title (1999)` or `1999 - Title`. */
internal fun splitYear(name: String): Pair<String, Int?> {
    YEAR_AT_END.matchEntire(name)?.let { return it.groupValues[1] to it.groupValues[2].toInt() }
    YEAR_AT_START.matchEntire(name)?.let { match ->
        val (inBrackets, plain, rest) = match.destructured
        return rest to inBrackets.ifEmpty { plain }.toInt()
    }
    return name to null
}

/** Names like `01 - Title`, `1-01 Title` and `01 - Artist - Title`. */
private fun parseFileName(fileName: String): ReadTags {
    val name = fileName.replace('_', ' ').trim()
    val withDisc = NUMBERED_WITH_DISC.matchEntire(name)
    val numbered = NUMBERED.matchEntire(name)
    val rest = (withDisc ?: numbered)?.groupValues?.get(3) ?: name
    return ReadTags(
        title = rest.substringAfter(SEPARATOR).trim().ifEmpty { rest },
        artist = rest.substringBefore(SEPARATOR, "").trim().ifEmpty { null },
        disc = withDisc?.run { groupValues[1].toInt() },
        number = withDisc?.run { groupValues[2].toInt() } ?: numbered?.run { groupValues[1].ifEmpty { groupValues[2] }.toInt() },
    )
}

/** Fill the gaps of [read] with what the names tell. */
internal fun complete(
    read: ReadTags,
    names: ReadTags,
    hasPicture: Boolean = false,
    duration: Duration = Duration.ZERO,
): MusicTags {
    val artist = read.artist ?: read.albumArtist ?: names.artist ?: UNKNOWN_ARTIST
    return MusicTags(
        title = read.title ?: names.title.orEmpty(),
        artist = artist,
        album = read.album ?: names.album ?: UNKNOWN_ALBUM,
        albumArtist = read.albumArtist ?: VARIOUS_ARTISTS.takeIf { read.isCompilation },
        releaseId = read.releaseId,
        disc = read.disc ?: names.disc,
        number = read.number ?: names.number,
        // Folders are only named like the album that is in them.
        year = read.year ?: names.year.takeIf { read.album == null || normalize(read.album) == names.album?.let(::normalize) },
        genres = read.genres,
        duration = duration,
        hasPicture = hasPicture,
    )
}
