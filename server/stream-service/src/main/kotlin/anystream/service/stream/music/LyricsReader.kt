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
package anystream.service.stream.music

import anystream.models.Lyrics
import anystream.service.stream.subtitle.decodeSubtitle
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readBytes
import kotlin.io.path.useDirectoryEntries

/** Anything larger is something else. */
private const val MAX_FILE_SIZE = 1_000_000L

/** Finds the words of a track in its tags and in the files next to it that have the same name. */
class LyricsReader(
    private val ffmpeg: Path,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Prefers those whose lines have a time, then files. */
    suspend fun read(track: Path): Lyrics {
        val files = readFiles(track)
        files.firstOrNull { it.isSynchronized }?.let { return it }
        val tagged = readTags(track)
        return tagged.firstOrNull { it.isSynchronized }
            ?: (files + tagged).firstOrNull { it.lines.isNotEmpty() }
            ?: Lyrics()
    }

    private suspend fun readFiles(track: Path): List<Lyrics> =
        withContext(IO) {
            try {
                val files = track.toAbsolutePath().parent.useDirectoryEntries { entries ->
                    entries.filter { it.nameWithoutExtension.equals(track.nameWithoutExtension, ignoreCase = true) }.toList()
                }
                listOf("lrc", "txt")
                    .flatMap { extension -> files.filter { it.extension.equals(extension, ignoreCase = true) } }
                    .filter { it.isRegularFile() && it.fileSize() <= MAX_FILE_SIZE }
                    .map { parseLyrics(decodeSubtitle(it.readBytes())) }
            } catch (e: IOException) {
                logger.warn("Failed to read the lyrics next to {}", track, e)
                emptyList()
            } catch (e: DirectoryIteratorException) {
                logger.warn("Failed to list the files next to {}", track, e)
                emptyList()
            }
        }

    private suspend fun readTags(track: Path): List<Lyrics> =
        try {
            findTaggedLyrics(readAudioTags(ffmpeg, track))
        } catch (e: IOException) {
            logger.warn("Failed to read the tags of {}", track, e)
            emptyList()
        }
}

/** Those of MP3 files have their language in the name, like "lyrics-eng". */
internal fun findTaggedLyrics(tags: Map<String, String>): List<Lyrics> =
    tags
        .filterKeys { it == "lyrics" || it.startsWith("lyrics-") || it == "syncedlyrics" || it == "unsyncedlyrics" }
        .values
        .map(::parseLyrics)
