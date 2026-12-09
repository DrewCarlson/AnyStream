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
import anystream.di.ServerScope
import com.github.kokorin.jaffree.LogLevel
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffprobe.FFprobe
import com.github.kokorin.jaffree.ffprobe.FFprobeResult
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The names in ID3, Vorbis comments and MP4 files that ffprobe doesn't make the same. */
internal val TAG_NAMES = listOf(
    "title",
    "artist",
    "album",
    "album_artist",
    "albumartist",
    "album artist",
    "musicbrainz_albumid",
    "musicbrainz album id",
    "disc",
    "discnumber",
    "track",
    "tracknumber",
    "originaldate",
    "originalyear",
    "tdor",
    "date",
    "year",
    "genre",
    "compilation",
    "itunescompilation",
    "tcmp",
)

/** Much more than any name has, so that a broken file can't slow down the server. */
internal const val MAX_NAME_LENGTH = 1_000

private val YEAR = Regex("(?<!\\d)(1[89]\\d{2}|20\\d{2})(?!\\d)")
private val GENRE_SEPARATORS = Regex("[;/\u0000]")

@SingleIn(ServerScope::class)
@Inject
class MusicTagReader(
    private val ffprobe: () -> FFprobe,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * Null when the file can't be read or has no sound.
     *
     * @param folders from the root of the library to the file.
     */
    suspend fun read(
        file: Path,
        folders: List<String>,
    ): MusicTags? {
        val result = ffprobe().readAudio(file, logger) ?: return null
        return complete(
            read = createTags(result.readTags(TAG_NAMES)),
            names = parseNames(folders, file.nameWithoutExtension),
            hasPicture = result.streams.any { it.codecType == StreamType.VIDEO && it.disposition?.attachedPic == true },
            duration = result.duration,
        )
    }
}

/** Null when [file] can't be read or has no sound. */
internal suspend fun FFprobe.readAudio(
    file: Path,
    logger: Logger,
): FFprobeResult? {
    val result = try {
        runInterruptible(IO) {
            setLogLevel(LogLevel.QUIET)
                .setInput(file)
                .setShowFormat(true)
                .setShowStreams(true)
                .setShowChapters(true)
                .execute()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // ffprobe also fails when the caller was cancelled.
        currentCoroutineContext().ensureActive()
        logger.warn("Failed to read the tags of {}", file, e)
        return null
    }
    return result.takeIf { it.streams.orEmpty().any { stream -> stream.codecType == StreamType.AUDIO } }
}

internal val FFprobeResult.duration: Duration
    get() = format
        ?.duration
        ?.toDouble()
        ?.seconds ?: Duration.ZERO

/** The tags with these [names] in lower case. Ogg files have them in the stream, all others for the whole file. */
internal fun FFprobeResult.readTags(
    names: List<String>,
    maxLength: Int = MAX_NAME_LENGTH,
): Map<String, String> {
    val audio = streams.first { it.codecType == StreamType.AUDIO }
    return names
        .mapNotNull { name ->
            val spellings = listOf(name, name.uppercase()) + listOfNotNull("MusicBrainz Album Id".takeIf { it.lowercase() == name })
            val value = spellings.firstNotNullOfOrNull { format?.getTag(it) ?: audio.getTag(it) }
            value
                ?.trim()
                ?.take(maxLength)
                ?.ifEmpty { null }
                ?.let { name to it }
        }.toMap()
}

/** @param tags by their names in lower case. */
internal fun createTags(tags: Map<String, String>): ReadTags {
    fun text(vararg names: String) = names.firstNotNullOfOrNull { tags[it] }

    // Such as 3/12.
    fun number(vararg names: String) =
        text(*names)
            ?.substringBefore('/')
            ?.trim()
            ?.toIntOrNull()
            ?.takeIf { it in 1..9999 }
    return ReadTags(
        title = text("title"),
        artist = text("artist"),
        album = text("album"),
        albumArtist = text("album_artist", "albumartist", "album artist"),
        releaseId = text("musicbrainz_albumid", "musicbrainz album id"),
        disc = number("disc", "discnumber"),
        number = number("track", "tracknumber"),
        year = listOf("originaldate", "originalyear", "tdor", "date", "year").firstNotNullOfOrNull { name ->
            tags[name]?.let(YEAR::find)?.run { value.toInt() }
        },
        genres = text("genre")
            ?.split(GENRE_SEPARATORS)
            .orEmpty()
            .map(String::trim)
            .filter(String::isNotEmpty),
        isCompilation = text("compilation", "itunescompilation", "tcmp") == "1",
    )
}
