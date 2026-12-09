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
package anystream.audiobook

import anystream.db.AudiobookMark
import anystream.db.AudiobookTags
import anystream.di.ServerScope
import anystream.music.MAX_NAME_LENGTH
import anystream.music.TAG_NAMES
import anystream.music.duration
import anystream.music.readAudio
import anystream.music.readTags
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffprobe.FFprobe
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private const val MAX_DESCRIPTION_LENGTH = 10_000
private const val MAX_CHAPTERS = 5_000

@SingleIn(ServerScope::class)
@Inject
class AudiobookTagReader(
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
    ): AudiobookTags? {
        val result = ffprobe().readAudio(file, logger) ?: return null
        val isWholeBook = isWholeBook(file.extension)
        return completeBook(
            tags = result.readTags(TAG_NAMES + BOOK_TAG_NAMES) + result.readTags(DESCRIPTION_TAG_NAMES, MAX_DESCRIPTION_LENGTH),
            names = parseBookNames(folders, file.nameWithoutExtension, isWholeBook),
            isWholeBook = isWholeBook,
            duration = result.duration,
            chapters = result.chapters
                .orEmpty()
                .take(MAX_CHAPTERS)
                .mapNotNull { chapter ->
                    val start = chapter.startTime?.seconds?.takeIf { it < result.duration } ?: return@mapNotNull null
                    AudiobookMark(
                        start.coerceAtLeast(ZERO),
                        chapter
                            .getTag("title")
                            ?.trim()
                            ?.take(MAX_NAME_LENGTH)
                            ?.ifEmpty { null },
                    )
                }.sortedBy(AudiobookMark::start),
            hasPicture = result.streams.any { it.codecType == StreamType.VIDEO && it.disposition?.attachedPic == true },
        )
    }
}
