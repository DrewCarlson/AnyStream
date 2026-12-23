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
package anystream.jobs

import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.metadata.core.pathBucketFor
import anystream.models.MediaLinkId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Keeps the pictures for seeking, and which version of a video they were made from. */
@SingleIn(ServerScope::class)
@Inject
class PreviewStore(
    @param:Named(DATA_PATH)
    private val dataPath: Path,
) {
    /** Those that were read from the files. */
    private val versions = ConcurrentHashMap<MediaLinkId, String>()

    private fun directory(id: MediaLinkId): Path =
        dataPath
            .resolve("previews")
            .resolve(pathBucketFor(id.value))
            .resolve(id.value)

    /** The BIF file, which doesn't have to exist. */
    fun file(id: MediaLinkId): Path = directory(id).resolve("index-sd.bif")

    private fun versionFile(id: MediaLinkId): Path = directory(id).resolve("version")

    /** Whether there are pictures of this [version] of the video. */
    fun hasPreviews(
        id: MediaLinkId,
        version: String,
    ): Boolean = isProcessed(id, version) && file(id).exists()

    /** Also true when creating pictures of this [version] failed. */
    fun isProcessed(
        id: MediaLinkId,
        version: String,
    ): Boolean = findVersion(id) == version

    private fun findVersion(id: MediaLinkId): String? =
        versions[id] ?: runCatching { versionFile(id).readText() }.getOrNull()?.also { versions[id] = it }

    /** Returns where to write the pictures, followed by [finish]. */
    fun prepare(id: MediaLinkId): Path {
        directory(id).createDirectories()
        return file(id)
    }

    fun finish(
        id: MediaLinkId,
        version: String,
        isSuccessful: Boolean,
    ) {
        if (!isSuccessful) file(id).deleteIfExists()
        versionFile(id).writeText(version)
        versions[id] = version
    }

    /** All videos that have a folder. */
    fun findIds(): List<MediaLinkId> {
        val buckets = dataPath
            .resolve("previews")
            .takeIf(Path::exists)
            ?.listDirectoryEntries()
            .orEmpty()
        return buckets
            .filter { it.isDirectory() }
            .flatMap { it.listDirectoryEntries() }
            .map { MediaLinkId(it.name) }
    }

    /** How large the pictures of each video are. */
    fun findSizes(): List<Long> = findIds().mapNotNull { id -> runCatching { file(id).fileSize() }.getOrNull() }

    /** Delete everything of [id], and nothing when that isn't a single folder in here. */
    fun delete(id: MediaLinkId) {
        val directory = directory(id).normalize()
        if (directory.parent?.parent != dataPath.resolve("previews").normalize()) return
        versions.remove(id)
        directory.deleteRecursively()
    }
}
