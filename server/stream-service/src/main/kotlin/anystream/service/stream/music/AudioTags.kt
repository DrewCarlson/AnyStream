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

import anystream.json
import anystream.service.stream.runInBackground
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.nio.file.Path

@Serializable
private data class ProbeOutput(
    val streams: List<Tags> = emptyList(),
    val format: Tags = Tags(),
) {
    @Serializable
    data class Tags(
        val tags: Map<String, String> = emptyMap(),
    )
}

/**
 * All tags of an audio file by their name in lower case, none when it can't be read.
 *
 * @throws IOException when ffprobe can't be started.
 */
internal suspend fun readAudioTags(
    ffmpeg: Path,
    file: Path,
): Map<String, String> {
    val command = listOf(
        ffmpeg.resolveSibling("ffprobe").toString(),
        "-v",
        "error",
        "-select_streams",
        "a:0",
        "-show_entries",
        "format_tags:stream_tags",
        "-of",
        "json",
        file.toString(),
    )
    val (_, output) = runInBackground(command) { it.readAllBytes().decodeToString() }
    return parseAudioTags(output)
}

internal fun parseAudioTags(output: String): Map<String, String> {
    val probe = try {
        json.decodeFromString<ProbeOutput>(output)
    } catch (_: SerializationException) {
        return emptyMap()
    }
    // Ogg files have them in the stream.
    return (probe.streams + probe.format).flatMap { it.tags.entries }.associate { it.key.lowercase() to it.value }
}
