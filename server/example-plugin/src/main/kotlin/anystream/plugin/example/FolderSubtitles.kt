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
package anystream.plugin.example

import anystream.plugin.api.SubtitleMatch
import anystream.plugin.api.SubtitleProvider
import anystream.plugin.api.SubtitleQuery
import anystream.plugin.api.UserMessageException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readBytes

/** Finds `Movie.eng.srt` in the [folder] for the video `Movie.mkv`. */
internal class FolderSubtitles(
    private val folder: Path,
) : SubtitleProvider {
    override suspend fun search(query: SubtitleQuery): List<SubtitleMatch> =
        withContext(Dispatchers.IO) {
            if (!folder.isDirectory()) throw UserMessageException("The subtitle folder no longer exists.")
            val name = "${query.fileName.substringBeforeLast('.')}.${query.language}.srt"
            if (find(name) == null) return@withContext emptyList()
            listOf(
                SubtitleMatch(name).apply {
                    release = name
                    isExactMatch = true
                },
            )
        }

    override suspend fun download(id: String): ByteArray =
        withContext(Dispatchers.IO) { find(id)?.readBytes() } ?: throw UserMessageException("These subtitles no longer exist.")

    /** Ids come from the outside, so they must not lead out of the [folder]. */
    private fun find(name: String): Path? = folder.resolve(name).takeIf { it.normalize().parent == folder.normalize() && it.exists() }
}
