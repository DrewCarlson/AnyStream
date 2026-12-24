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
package anystream.service.podcast

import anystream.db.PodcastDao
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.metadata.core.MetadataImageStore
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.util.PublicHttp
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import io.ktor.http.contentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.seconds

private const val MAX_BYTES = 15L * 1024 * 1024
private val TIMEOUT = 20.seconds
private val MIME_TYPES = setOf("image/jpeg", "image/png", "image/webp")

/** The pictures of podcasts, loaded when somebody sees them for the first time. */
@SingleIn(ServerScope::class)
@Inject
class PodcastCovers(
    @Named(DATA_PATH) dataPath: Path,
    private val dao: PodcastDao,
    private val http: PublicHttp,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val root = dataPath.resolve("podcasts")
    private val locks = Array(16) { Mutex() }

    /** Null when there is none, or when nobody of [accesses] may see it. */
    suspend fun get(
        podcastId: MetadataId,
        accesses: List<ContentAccess>,
    ): Path? {
        // Also makes sure that the id can be the name of a folder.
        val url = dao.findImageUrl(podcastId, accesses) ?: return null
        return locks[podcastId.hashCode().mod(locks.size)].withLock {
            val folder = root.resolve(podcastId.value)
            val name = MetadataImageStore.sha256Hex(url.encodeToByteArray())
            withContext(Dispatchers.IO) { find(folder, name) } ?: load(url, folder, name)
        }
    }

    /** Smaller versions are next to them with a longer name. */
    private fun find(
        folder: Path,
        name: String,
    ): Path? = MIME_TYPES.map { folder.resolve("$name.${MetadataImageStore.extensionFor(it)}") }.firstOrNull(Path::exists)

    private suspend fun load(
        url: String,
        folder: Path,
        name: String,
    ): Path? {
        val (bytes, type) = try {
            withTimeout(TIMEOUT) { http.get(url) { it.readBytes(MAX_BYTES) to it.contentType() } }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.debug("Couldn't load a cover", e)
            return null
        }
        val mimeType = type?.run { "$contentType/$contentSubtype".lowercase() }.let { if (it == "image/jpg") "image/jpeg" else it }
        if (mimeType !in MIME_TYPES || bytes.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            // Only the newest is needed.
            folder.deleteRecursively()
            folder.createDirectories()
            val file = folder.resolve("$name.${MetadataImageStore.extensionFor(mimeType!!)}")
            val temporary = Files.createTempFile(folder, name, ".tmp")
            try {
                temporary.writeBytes(bytes)
                Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                temporary.deleteIfExists()
            }
        }
    }

    /** Deletes those of other podcasts. */
    suspend fun keepOnly(ids: List<MetadataId>) =
        withContext(Dispatchers.IO) {
            val names = ids.map { it.value }.toSet()
            if (root.exists()) root.listDirectoryEntries().filter { it.name !in names }.forEach { it.deleteRecursively() }
        }
}
