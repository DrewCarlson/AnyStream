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
package anystream.service.stream

import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.Permission
import anystream.models.UserId
import anystream.service.stream.markers.createMarkers
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileSystem
import java.util.Collections

private const val MAX_REMEMBERED_FILES = 500

/** The chapters of videos that aren't playing. */
@SingleIn(ServerScope::class)
@Inject
class ChapterProvider(
    private val queries: StreamServiceQueries,
    private val mediaFileProbe: MediaFileProbe,
    private val fs: FileSystem,
) {
    /** By file and version, so that opening a page again doesn't have to wake up a disk. */
    private val chapters = Collections.synchronizedMap(
        object : LinkedHashMap<Pair<MediaLinkId, String>, List<MediaMarker>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<MediaLinkId, String>, List<MediaMarker>>): Boolean =
                size > MAX_REMEMBERED_FILES
        },
    )

    /**
     * Null when the user can't see the file.
     *
     * @param isWanted whether to read this version of the file.
     */
    suspend fun findChapters(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
        isWanted: (version: String) -> Boolean,
    ): List<MediaMarker>? {
        val mediaLink = queries.fetchMediaLink(mediaLinkId, queries.fetchAccess(userId, permissions)) ?: return null
        val file = mediaLink.filePath?.run(fs::getPath) ?: return emptyList()
        val version = withContext(IO) {
            try {
                file.fileVersion().takeIf(isWanted)
            } catch (_: IOException) {
                null
            }
        } ?: return emptyList()
        val key = mediaLinkId to version
        chapters[key]?.let { return it }
        val info = mediaFileProbe.probeOrNull(file) ?: return emptyList()
        return createMarkers(info.chapters, info.runtime)
            .filter { it.type == MediaMarkerType.CHAPTER }
            .distinctBy { it.start }
            .also { chapters[key] = it }
    }
}
