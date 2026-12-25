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
package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.db.tables.references.METADATA_CREDIT
import anystream.db.tables.references.TAG
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderImageSource
import anystream.models.ImageType
import anystream.models.TagId
import anystream.models.TagType
import anystream.util.RemovedFiles
import anystream.util.StoredFiles
import anystream.util.removeUnusedFiles
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.*
import kotlin.time.Instant

@SingleIn(ServerScope::class)
@Inject
class PersonImageStore(
    @param:Named(DATA_PATH) private val dataPath: Path,
    private val db: DSLContext,
    private val httpClient: HttpClient,
) {
    private data class PictureKey(
        val personId: String,
        val hash: String,
    )

    private val locks = Array(32) { Mutex() }

    private fun lockFor(personId: TagId): Mutex = locks[(personId.hashCode() ushr 1) % locks.size]

    suspend fun get(personId: TagId): Path? =
        lockFor(personId).withLock {
            val url = db
                .select(TAG.PROFILE_IMAGE_URL)
                .from(TAG)
                .where(TAG.ID.eq(personId))
                .and(TAG.TYPE.eq(TagType.PERSON))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1() ?: return@withLock null
            val directory = dataPath.resolve("people").resolve(pathBucketFor(personId.value)).resolve(personId.value)
            val hash = MetadataImageStore.sha256Hex(url.toByteArray())
            val cached = withContext(Dispatchers.IO) {
                if (directory.exists()) directory.listDirectoryEntries("$hash.*").firstOrNull { it.extension != "tmp" } else null
            }
            if (cached != null) return@withLock cached
            val fetched = httpClient.fetchImage(ProviderImageSource(url, ImageType.PROFILE))
            val image = (fetched as? WorkerOutcome.Success)?.value ?: return@withLock null
            val mime = image.mimeType.substringBefore(';').trim()
            if (mime !in setOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/avif")) return@withLock null
            if (image.bytes.isEmpty()) return@withLock null
            withContext(Dispatchers.IO) {
                directory.createDirectories()
                val path = directory.resolve("$hash.${MetadataImageStore.extensionFor(mime)}")
                val temporary = Files.createTempFile(directory, hash, ".tmp")
                try {
                    temporary.writeBytes(image.bytes)
                    Files.move(temporary, path, ATOMIC_MOVE, REPLACE_EXISTING)
                    directory.listDirectoryEntries().filter { it != path }.forEach { it.deleteIfExists() }
                    path
                } finally {
                    temporary.deleteIfExists()
                }
            }
        }

    /**
     * Deletes the pictures of people that no title has, and of old addresses. They are loaded again when somebody
     * wants to see them.
     *
     * @see removeUnusedFiles
     */
    suspend fun removeUnused(
        olderThan: Instant,
        allowsMany: Boolean,
    ): RemovedFiles =
        removeUnusedFiles(findStoredFiles(), olderThan, allowsMany, mutex = { lockFor(TagId(it.personId)) }) { keys ->
            db
                .select(TAG.ID, TAG.PROFILE_IMAGE_URL)
                .from(TAG)
                .where(
                    TAG.ID.`in`(keys.map { TagId(it.personId) }.distinct()),
                    TAG.TYPE.eq(TagType.PERSON),
                    TAG.PROFILE_IMAGE_URL.isNotNull,
                    DSL.exists(DSL.selectOne().from(METADATA_CREDIT).where(METADATA_CREDIT.PERSON_ID.eq(TAG.ID))),
                ).fetchAsync()
                .await()
                .map { PictureKey(it.value1()!!.value, MetadataImageStore.sha256Hex(it.value2()!!.toByteArray())) }
                .toSet()
        }

    private fun findStoredFiles(): Sequence<StoredFiles<PictureKey>> =
        dataPath.resolve("people").findBucketedFolders().flatMap { folder ->
            folder.findPicturesByHash().map { (hash, files) -> StoredFiles(PictureKey(folder.name, hash), folder, files) }
        }
}
