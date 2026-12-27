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

import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.ExtraType
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Clock

private const val ID_PREFIX = "preroll-"
private const val ID_LENGTH = 24
private val EXTENSIONS = setOf("mp4", "m4v", "mov", "mkv", "webm", "avi", "ts")

/**
 * The videos in the folder that administrators have chosen for the time before a movie. They are in no library, so they
 * only have a [MediaLink] while they are played. It is one of an extra, which leaves no traces.
 */
@SingleIn(ServerScope::class)
@Inject
class PreRollVideos(
    private val settingsDao: SettingsDao,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Any of them, null when there is none. */
    suspend fun findRandom(): MediaLinkId? = findFiles().randomOrNull()?.id

    /** Null for all other files. */
    suspend fun find(id: MediaLinkId): MediaLink? {
        if (!id.value.startsWith(ID_PREFIX)) return null
        val file = findFiles().find { it.id == id } ?: return null
        val now = Clock.System.now()
        return MediaLink(
            id = id,
            metadataId = null,
            rootMetadataId = MetadataId(ID_PREFIX),
            directoryId = DirectoryId(ID_PREFIX),
            filePath = file.toString(),
            descriptor = Descriptor.VIDEO,
            mediaKind = MediaKind.MOVIE,
            type = MediaLinkType.LOCAL,
            createdAt = now,
            updatedAt = now,
            extraType = ExtraType.OTHER.name,
        )
    }

    private suspend fun findFiles(): List<Path> {
        val folder = settingsDao.get(ServerSettings.PreRollFolder).ifBlank { return emptyList() }
        return withContext(IO) {
            try {
                fs
                    .getPath(folder)
                    .takeIf { it.isDirectory() }
                    ?.listDirectoryEntries()
                    .orEmpty()
                    .filter { it.extension.lowercase() in EXTENSIONS && !it.name.startsWith('.') && it.isRegularFile() }
            } catch (e: IOException) {
                logger.warn("The videos before a movie can't be read", e)
                emptyList()
            } catch (e: InvalidPathException) {
                logger.warn("The videos before a movie can't be read", e)
                emptyList()
            }
        }
    }

    private val Path.id: MediaLinkId
        get() {
            val hash = MessageDigest.getInstance("SHA-256").digest(name.encodeToByteArray()).toHexString()
            return MediaLinkId(ID_PREFIX + hash.take(ID_LENGTH))
        }
}
